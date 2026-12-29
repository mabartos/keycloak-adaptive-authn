package io.github.mabartos.engine.core;

import io.github.mabartos.engine.FederatedStorageUserModelDelegate;
import io.github.mabartos.spi.context.UserContext;
import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.engine.RiskScoreAlgorithm;
import io.github.mabartos.spi.engine.StoredRiskProvider;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import io.github.mabartos.spi.evaluator.RiskEvaluatorFactory;
import io.github.mabartos.spi.level.ResultRisk;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.tracing.TracingProvider;
import org.keycloak.tracing.TracingProviderUtil;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static io.github.mabartos.spi.engine.RiskEngineFactory.DEFAULT_EVALUATOR_RETRIES;
import static io.github.mabartos.spi.engine.RiskEngineFactory.DEFAULT_EVALUATOR_TIMEOUT;
import static io.github.mabartos.spi.engine.RiskEngineFactory.EVALUATOR_RETRIES_CONFIG;
import static io.github.mabartos.spi.engine.RiskEngineFactory.EVALUATOR_TIMEOUT_CONFIG;
import static io.github.mabartos.ui.RiskBasedPoliciesUiTab.RISK_BASED_AUTHN_ENABLED_CONFIG;
import static io.github.mabartos.ui.RiskBasedPoliciesUiTab.RISK_SCORE_ALGORITHM_CONFIG;

public final class DefaultRiskEngine implements RiskEngine {
    private static final Logger logger = Logger.getLogger(DefaultRiskEngine.class);
    // TODO have it configurable
    private static final double RISK_THRESHOLD_LOG_OUT_USER = 0.8;

    private final KeycloakSession session;
    private final TracingProvider tracingProvider;
    private final RiskScoreAlgorithm defaultRiskScoreAlgorithm;
    private final Map<RiskEvaluator.EvaluationPhase, List<RegisteredEvaluator>> riskEvaluators;
    private final Set<UserContext> userContexts;
    private final StoredRiskProvider storedRiskProvider;
    private final RiskEvaluationAuditPublisher auditPublisher;

    public DefaultRiskEngine(KeycloakSession session) {
        this.session = session;
        this.tracingProvider = TracingProviderUtil.getTracingProvider(session);
        this.defaultRiskScoreAlgorithm = session.getProvider(RiskScoreAlgorithm.class);
        this.userContexts = session.getAllProviders(UserContext.class);
        this.storedRiskProvider = session.getProvider(StoredRiskProvider.class);
        this.auditPublisher = RiskEvaluationAuditPublisher.forSession(session);
        this.riskEvaluators = initializeRiskEvaluators(session);
    }

    /**
     * Persists phase and overall risk in the auth session, and emits optional user audit events (login flow).
     */
    private void storePhaseRiskAndAudit(
            @Nonnull RiskEvaluator.EvaluationPhase phase,
            @Nonnull RealmModel realm,
            @Nullable UserModel knownUser,
            @Nonnull ResultRisk phaseRisk,
            @Nullable ResultRisk overallRisk,
            @Nonnull RiskScoreAlgorithm algorithm,
            @Nonnull List<EvaluatorResult> results
    ) {
        if (phaseRisk.isValid()) {
            storedRiskProvider.storeRisk(phaseRisk, phase);
        }
        if (overallRisk != null && overallRisk.isValid()) {
            storedRiskProvider.storeOverallRisk(overallRisk);
        }
        if (phase == RiskEvaluator.EvaluationPhase.BEFORE_AUTHN) {
            auditPublisher.stageBeforeAuthnEvaluators(results);
        } else if (phase == RiskEvaluator.EvaluationPhase.USER_KNOWN && knownUser != null) {
            auditPublisher.recordLoginEvaluation(realm, knownUser, phaseRisk, overallRisk, algorithm, results);
            auditPublisher.flushNow();
        }
    }

    private void auditContinuousRemediation(
            @Nonnull RealmModel realm,
            @Nonnull UserModel knownUser,
            @Nonnull ResultRisk continuousRisk,
            @Nonnull RiskScoreAlgorithm algorithm,
            @Nonnull List<EvaluatorResult> results
    ) {
        auditPublisher.recordContinuousSessionRevocation(realm, knownUser, continuousRisk, algorithm, results);
        auditPublisher.flushNow();
    }

    @Override
    public ResultRisk evaluateRisk(@Nonnull RiskEvaluator.EvaluationPhase phase, @Nonnull RealmModel realm, @Nullable UserModel knownUser) {
        if (!isRiskBasedAuthnEnabled(realm)) {
            return ResultRisk.invalid("Risk-based authentication is disabled. Skipping risk evaluation.");
        }

        if (phase.requiresKnownUser && knownUser == null) {
            return ResultRisk.invalid("Cannot execute risk score evaluation, because the user needs to be known");
        }

        // Route attribute reads/writes to federated storage for non-imported users (e.g. READ_ONLY LDAP)
        var user = FederatedStorageUserModelDelegate.wrapIfNeeded(knownUser, session, realm);
        return tracingProvider.trace(DefaultRiskEngine.class, "evaluateAll", span -> {
            span.setAttribute("keycloak.risk.engine.provider", DefaultRiskEngine.class.getSimpleName());
            span.setAttribute("keycloak.risk.engine.phase", phase.name());
            var continuous = phase == RiskEvaluator.EvaluationPhase.CONTINUOUS;
            if (!continuous) {
                userContexts.stream()
                        .filter(context -> context.requiresUser() == phase.requiresKnownUser)
                        .filter(context -> !context.isInitialized() && !context.isRemote())
                        .forEach(context -> context.initData(realm, user));
            }

            var results = evaluateAll(phase, realm, user);
            var algorithm = getRiskScoreAlgorithm(realm);
            var risk = algorithm.evaluateRisk(results, phase, realm, user);
            if (risk.isValid()) {
                span.setAttribute("keycloak.risk.engine.phase.score", risk.getScore());
            }

            if (continuous) {
                if (risk.isValid() && risk.getScore() >= RISK_THRESHOLD_LOG_OUT_USER) {
                    session.sessions().removeUserSessions(realm, user);
                    logger.warnf("User '%s' logged out due to continuous risk score %f", user.getId(), risk.getScore());
                    auditContinuousRemediation(realm, user, risk, algorithm, results);
                }
            } else {
                var overall = phase == RiskEvaluator.EvaluationPhase.USER_KNOWN ? algorithm.getOverallRisk() : null;
                if (overall != null && overall.isValid()) {
                    span.setAttribute("keycloak.risk.engine.overall", overall.getScore());
                }
                storePhaseRiskAndAudit(phase, realm, user, risk, overall, algorithm, results);
            }
            return risk;
        });
    }

    private List<EvaluatorResult> evaluateAll(RiskEvaluator.EvaluationPhase phase, RealmModel realm, @Nullable UserModel user) {
        var evaluators = enabledEvaluators(phase, realm);
        var results = new ArrayList<EvaluatorResult>(evaluators.size());
        var budget = evaluationBudget(phase, realm);
        for (var registration : evaluators) {
            if (budget.expired()) {
                logger.warnf("Evaluation timeout in %s after %d of %d evaluators", phase, results.size(), evaluators.size());
                break;
            }
            var result = tracingProvider.trace(registration.evaluator().getClass(), "evaluate", span -> {
                var evaluation = executeEvaluator(registration, realm, user, budget);
                var risk = evaluation.risk();
                if (span.isRecording() && risk.isValid()) {
                    span.setAttribute("keycloak.risk.engine.evaluator.id", evaluation.evaluatorId());
                    span.setAttribute("keycloak.risk.engine.evaluator.score", risk.getScore().name());
                    risk.getReason().ifPresent(reason -> span.setAttribute("keycloak.risk.engine.evaluator.reason", reason));
                    span.setAttribute("keycloak.risk.engine.evaluator.trust", evaluation.trust());
                }
                return evaluation;
            });
            results.add(result);
        }
        if (logger.isDebugEnabled()) {
            results.forEach(result -> logger.debugf("Evaluator: %s - Risk score: '%s' (trust '%.2f') - %d ms%s",
                    result.evaluatorId(), result.risk().getScore(), result.trust(), result.duration().toMillis(),
                    result.risk().getReason().map(reason -> " - Reason: " + reason).orElse("")));
        }
        return List.copyOf(results);
    }

    private EvaluationBudget evaluationBudget(RiskEvaluator.EvaluationPhase phase, RealmModel realm) {
        if (phase == RiskEvaluator.EvaluationPhase.CONTINUOUS) {
            return new EvaluationBudget(1, 0, Duration.ZERO);
        }
        var attempts = getNumberRealmAttribute(realm, EVALUATOR_RETRIES_CONFIG, Integer::parseInt)
                .map(value -> Math.max(1, value)).orElse(DEFAULT_EVALUATOR_RETRIES);
        var timeout = getNumberRealmAttribute(realm, EVALUATOR_TIMEOUT_CONFIG, Long::parseLong)
                .filter(value -> value > 0).map(Duration::ofMillis).orElse(DEFAULT_EVALUATOR_TIMEOUT);
        return new EvaluationBudget(attempts, System.nanoTime(), timeout);
    }

    private record EvaluationBudget(int attempts, long start, Duration timeout) {
        boolean expired() {
            return !timeout.isZero() && Duration.ofNanos(System.nanoTime() - start).compareTo(timeout) >= 0;
        }
    }

    @Override
    public RiskScoreAlgorithm getRiskScoreAlgorithm(@Nonnull RealmModel realm) {
        var realmAlgorithm = realm.getAttribute(RISK_SCORE_ALGORITHM_CONFIG);
        if (realmAlgorithm != null) {
            var provider = session.getProvider(RiskScoreAlgorithm.class, realmAlgorithm);
            if (provider != null) {
                return provider;
            }
        }
        return defaultRiskScoreAlgorithm;
    }

    @Override
    public boolean isRiskBasedAuthnEnabled(@Nonnull RealmModel realm) {
        return Optional.ofNullable(realm.getAttribute(RISK_BASED_AUTHN_ENABLED_CONFIG))
                .map(Boolean::parseBoolean)
                .orElse(true);
    }

    @Override
    public ResultRisk getOverallRisk() {
        return storedRiskProvider.getStoredOverallRisk();
    }

    @Override
    public ResultRisk getRisk(RiskEvaluator.EvaluationPhase phase) {
        if (phase == null) {
            return ResultRisk.invalid("Invalid evaluation phase");
        }
        return storedRiskProvider.getStoredRisk(phase);
    }

    @Override
    public Set<RiskEvaluator> getRiskEvaluators(@Nonnull RiskEvaluator.EvaluationPhase evaluationPhase, @Nonnull RealmModel realm) {
        return enabledEvaluators(evaluationPhase, realm).stream()
                .map(RegisteredEvaluator::evaluator)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private record RegisteredEvaluator(String id, RiskEvaluator evaluator) {
    }

    private List<RegisteredEvaluator> enabledEvaluators(RiskEvaluator.EvaluationPhase phase, RealmModel realm) {
        return riskEvaluators.get(phase).stream()
                .filter(registration -> registration.evaluator().isEnabled(realm))
                .toList();
    }

    private static Map<RiskEvaluator.EvaluationPhase, List<RegisteredEvaluator>> initializeRiskEvaluators(KeycloakSession session) {
        Map<RiskEvaluator.EvaluationPhase, List<RegisteredEvaluator>> riskEvaluators = new EnumMap<>(RiskEvaluator.EvaluationPhase.class);
        for (RiskEvaluator.EvaluationPhase phase : RiskEvaluator.EvaluationPhase.values()) {
            riskEvaluators.put(phase, new ArrayList<>());
        }

        session.getKeycloakSessionFactory()
                .getProviderFactoriesStream(RiskEvaluator.class)
                .map(RiskEvaluatorFactory.class::cast)
                .forEach(factory -> {
                    var evaluator = session.getProvider(RiskEvaluator.class, factory.getId());
                    if (evaluator != null) {
                        riskEvaluators.get(factory.evaluationPhase()).add(new RegisteredEvaluator(factory.getId(), evaluator));
                    }
                });

        return riskEvaluators;
    }

    private <T extends Number> Optional<T> getNumberRealmAttribute(RealmModel realm, String attribute, Function<String, T> func) {
        try {
            return Optional.ofNullable(realm.getAttribute(attribute)).map(func);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * Executes an evaluator with timing and collects the result
     *
     * @param registration the evaluator and its provider ID
     * @param realm the realm
     * @param knownUser the user (can be null)
     * @param budget attempt limit and time budget shared by the phase
     */
    private EvaluatorResult executeEvaluator(@Nonnull RegisteredEvaluator registration, @Nonnull RealmModel realm,
                                             @Nullable UserModel knownUser, EvaluationBudget budget) {
        var evaluator = registration.evaluator();
        var startTime = System.nanoTime();
        var limit = evaluator.allowRetries() ? budget.attempts() : 1;
        for (int attempt = 0; attempt < limit; attempt++) {
            try {
                evaluator.evaluateRisk(realm, knownUser);
                if (evaluator.getRisk().isValid()) {
                    break;
                }
            } catch (Exception e) {
                logger.warnf(e, "Evaluator %s failed on attempt %d", registration.id(), attempt + 1);
            }
            if (budget.expired()) {
                break;
            }
        }
        return new EvaluatorResult(registration.id(), evaluator.getRisk(),
                evaluator.getTrust(realm), Duration.ofNanos(System.nanoTime() - startTime));
    }
}
