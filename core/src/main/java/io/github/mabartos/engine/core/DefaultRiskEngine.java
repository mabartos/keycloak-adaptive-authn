package io.github.mabartos.engine.core;

import io.github.mabartos.engine.FederatedStorageUserModelDelegate;
import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.engine.RiskScoreAlgorithm;
import io.github.mabartos.spi.engine.StoredRiskProvider;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import io.github.mabartos.spi.evaluator.RiskEvaluatorFactory;
import io.github.mabartos.spi.level.ResultRisk;
import io.opentelemetry.api.trace.Span;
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
    private final StoredRiskProvider storedRiskProvider;
    private final RiskEvaluationAuditPublisher auditPublisher;

    public DefaultRiskEngine(KeycloakSession session) {
        this.session = session;
        this.tracingProvider = TracingProviderUtil.getTracingProvider(session);
        this.defaultRiskScoreAlgorithm = session.getProvider(RiskScoreAlgorithm.class);
        this.storedRiskProvider = session.getProvider(StoredRiskProvider.class);
        this.auditPublisher = RiskEvaluationAuditPublisher.forSession(session);
        this.riskEvaluators = initializeRiskEvaluators(session);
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
            var results = evaluateAll(phase, realm, user);
            return scorePhase(phase, realm, user, results, span);
        });
    }

    @Override
    public List<EvaluatorResult> evaluateBeforeAuthn(RealmModel realm) {
        return evaluateAll(RiskEvaluator.EvaluationPhase.BEFORE_AUTHN, realm, null);
    }

    @Override
    public boolean finishBeforeAuthn(RealmModel realm, List<EvaluatorResult> results) {
        return tracingProvider.trace(DefaultRiskEngine.class, "finishBeforeAuthn", span -> {
            return scorePhase(RiskEvaluator.EvaluationPhase.BEFORE_AUTHN, realm, null, results, span).isValid();
        });
    }

    /**
     * Persists phase and overall risk in the auth session, and emits optional user audit events (login flow).
     */
    private ResultRisk scorePhase(RiskEvaluator.EvaluationPhase phase, RealmModel realm, @Nullable UserModel user,
                                  List<EvaluatorResult> results, Span span) {
        var algorithm = getRiskScoreAlgorithm(realm);
        var risk = algorithm.evaluateRisk(results, phase, realm, user);
        if (risk.isValid()) {
            storedRiskProvider.storeRisk(risk, phase);
            span.setAttribute("keycloak.risk.engine.phase.score", risk.getScore());
            logger.debugf("Phase %s risk score %f (algorithm %s)", phase, risk.getScore(), algorithm.getClass().getSimpleName());
        }

        switch (phase) {
            case BEFORE_AUTHN -> auditPublisher.stageBeforeAuthnEvaluators(results);
            case USER_KNOWN -> {
                var overall = algorithm.getOverallRisk();
                if (overall != null && overall.isValid()) {
                    storedRiskProvider.storeOverallRisk(overall);
                    span.setAttribute("keycloak.risk.engine.overall", overall.getScore());
                    logger.debugf("Overall risk score %f (algorithm %s)", overall.getScore(), algorithm.getClass().getSimpleName());
                }
                auditPublisher.recordLoginEvaluation(realm, user, risk, overall, algorithm, results);
                auditPublisher.flushNow();
            }
            case CONTINUOUS -> {
                if (risk.isValid() && risk.getScore() >= RISK_THRESHOLD_LOG_OUT_USER) {
                    session.sessions().removeUserSessions(realm, user);
                    logger.warnf("User '%s' logged out due to continuous risk score %f", user.getId(), risk.getScore());
                    auditPublisher.recordContinuousSessionRevocation(realm, user, risk, algorithm, results);
                    auditPublisher.flushNow();
                }
            }
        }
        return risk;
    }

    private List<EvaluatorResult> evaluateAll(RiskEvaluator.EvaluationPhase phase, RealmModel realm, @Nullable UserModel user) {
        long start = System.nanoTime();
        var evaluators = enabledEvaluators(phase, realm);
        logger.debugf("Starting %s with %d evaluators", phase, evaluators.size());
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
                    span.setAttribute("keycloak.risk.engine.evaluator.remote", registration.evaluator().isRemote());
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
            logger.debugf("Completed %s with %d/%d evaluators in %d ms", phase, results.size(), evaluators.size(),
                    Duration.ofNanos(System.nanoTime() - start).toMillis());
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
        var start = session.getAttribute(BackgroundRiskEvaluation.START_NANOS, Long.class);
        if (start != null && phase == RiskEvaluator.EvaluationPhase.BEFORE_AUTHN) {
            return new EvaluationBudget(attempts, start, BackgroundRiskEvaluation.WORKER_TIMEOUT);
        }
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
                if (attempt + 1 == limit || budget.expired()) {
                    logger.errorf(e, "Evaluator %s failed after %d attempts", registration.id(), attempt + 1);
                    break;
                }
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
