/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.mabartos.engine.core;

import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import io.github.mabartos.spi.level.ResultRisk;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static io.github.mabartos.engine.core.DefaultVTRiskEngineFactory.DEFAULT_EVALUATOR_RETRIES;
import static io.github.mabartos.engine.core.DefaultVTRiskEngineFactory.DEFAULT_EVALUATOR_TIMEOUT;
import static io.github.mabartos.engine.core.DefaultVTRiskEngineFactory.EVALUATOR_RETRIES_CONFIG;
import static io.github.mabartos.engine.core.DefaultVTRiskEngineFactory.EVALUATOR_TIMEOUT_CONFIG;

/**
 * Risk engine implementation for the authentication phases.
 * <p>
 * The authentication-phase evaluators are executed sequentially on the request thread.
 * They used to be forked on virtual threads, but the evaluator instances are created once
 * on the request {@link KeycloakSession} (see {@code AbstractRiskEngine.initializeRiskEvaluators})
 * and keep providers bound to it (e.g. {@code EventStoreProvider}, which wraps the request's
 * Hibernate {@code EntityManager}). Running them from several threads at once used the same,
 * non-thread-safe {@code EntityManager} concurrently and intermittently corrupted Hibernate's
 * cascade state, so the end-of-request commit failed with
 * "Flush during cascade is dangerous" and the login returned HTTP 500. See issue #82.
 * <p>
 * When used, the JAVA_OPTS_APPEND=--enable-preview should be set when starting server
 */
public class DefaultVTRiskEngine extends AbstractRiskEngine {
    public DefaultVTRiskEngine(KeycloakSession session) {
        super(session);
    }

    @Override
    protected ResultRisk evaluateRiskContinuous(@Nonnull RealmModel realm, @Nonnull UserModel knownUser) {
        var evaluators = getRiskEvaluators(RiskEvaluator.EvaluationPhase.CONTINUOUS, realm);

        return KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(), session.getContext(), _ ->
                tracingProvider.trace(DefaultVTRiskEngine.class, "evaluateContinuous", span -> {
                    var results = new EvaluatorResults();
                    evaluators.forEach(evaluator -> executeEvaluator(evaluator, realm, knownUser, 1, results));
                    var risk = getRiskScoreAlgorithm(realm).evaluateRisk(evaluators, RiskEvaluator.EvaluationPhase.CONTINUOUS, realm, knownUser);

                    if (risk.isValid()) {
                        if (span.isRecording()) {
                            span.setAttribute("keycloak.risk.engine.overall", risk.getScore());
                            span.setAttribute("keycloak.risk.engine.phase", RiskEvaluator.EvaluationPhase.CONTINUOUS.name());
                        }

                        if (risk.getScore() >= RISK_THRESHOLD_LOG_OUT_USER) {
                            session.sessions().removeUserSessions(realm, knownUser);
                            logger.warnf("User with ID %s was logged out due to suspicious activity. Evaluated risk score was %f.%s",
                                    knownUser.getId(),
                                    risk.getScore(),
                                    risk.getSummary().orElse(""));
                            auditContinuousRemediation(realm, knownUser, risk, getRiskScoreAlgorithm(realm), results);
                        }
                    }
                    results.logAll();
                    return risk;
                }), "DefaultVTRiskEngine.evaluateRiskContinuous");
    }

    @Override
    protected ResultRisk evaluateRiskBeforeAuthn(@Nonnull RealmModel realm) {
        return evaluateRiskAuthentication(RiskEvaluator.EvaluationPhase.BEFORE_AUTHN, realm, null);
    }

    @Override
    protected ResultRisk evaluateRiskUserKnown(@Nonnull RealmModel realm, @Nonnull UserModel knownUser) {
        return evaluateRiskAuthentication(RiskEvaluator.EvaluationPhase.USER_KNOWN, realm, knownUser);
    }

    // propagate UserModel user
    protected ResultRisk evaluateRiskAuthentication(@Nonnull RiskEvaluator.EvaluationPhase phase, @Nonnull RealmModel realm, @Nullable UserModel knownUser) {
        var timeout = getNumberRealmAttribute(realm, EVALUATOR_TIMEOUT_CONFIG, Long::parseLong)
                .map(Duration::ofMillis)
                .orElse(DEFAULT_EVALUATOR_TIMEOUT);
        var retries = getNumberRealmAttribute(realm, EVALUATOR_RETRIES_CONFIG, Integer::parseInt).orElse(DEFAULT_EVALUATOR_RETRIES);

        userContexts.stream()
                .filter(f -> f.requiresUser() == phase.requiresKnownUser)
                .filter(f -> !f.isInitialized())
                .filter(f -> !f.isRemote())
                .forEach(f -> f.initData(realm, knownUser));

        var evaluators = getRiskEvaluators(phase, realm);

        return KeycloakModelUtils.runJobInTransactionWithResult(session.getKeycloakSessionFactory(), session.getContext(), s -> {
            Tracer tracer = tracingProvider.getTracer(RiskEngine.class.getSimpleName());
            SpanBuilder spanBuilder = tracer.spanBuilder("%s.evaluateAll".formatted(RiskEngine.class.getSimpleName()));
            Span span = tracingProvider.startSpan(spanBuilder);
            try {
                if (span.isRecording()) {
                    span.setAttribute("keycloak.risk.engine.provider", DefaultVTRiskEngine.class.getSimpleName());
                }

                var results = new EvaluatorResults();
                var evaluatedRisks = evaluateInParallel(evaluators, realm, knownUser, retries, timeout, tracer, span, results);
                var algorithm = getRiskScoreAlgorithm(realm);
                risk = algorithm.evaluateRisk(evaluatedRisks, phase, realm, knownUser);

                if (risk.isValid()) {
                    logger.debugf("The phase risk score is %f - (evaluation phase: %s, algorithm: %s)", risk.getScore(), phase, algorithm.getClass().getSimpleName());

                    if (span.isRecording()) {
                        span.setAttribute("keycloak.risk.engine.phase.score", risk.getScore());
                        span.setAttribute("keycloak.risk.engine.phase", phase.name());
                    }
                }

                ResultRisk overallRisk = null;
                if (phase == RiskEvaluator.EvaluationPhase.USER_KNOWN) {
                    overallRisk = algorithm.getOverallRisk();
                    logger.debugf("The overall risk score is '%f' (algorithm: %s)", overallRisk.getScore(), algorithm.getClass().getSimpleName());
                    if (span.isRecording()) {
                        span.setAttribute("keycloak.risk.engine.overall", overallRisk.getScore());
                    }
                }

                storePhaseRiskAndAudit(phase, realm, knownUser, risk, overallRisk, algorithm, results);
                results.logAll();
                return risk;
            } catch (Exception e) {
                tracingProvider.error(e);
            } finally {
                tracingProvider.endSpan();
            }
            return risk;
        }, "DefaultVTRiskEngine.evaluateRiskAuthentication");
    }

    /**
     * Executes the authentication-phase evaluators sequentially on the request thread.
     * <p>
     * The evaluators are instances created once on the request {@link KeycloakSession} and hold
     * providers bound to it, so they must not be used concurrently from several threads: doing so
     * shares the request's non-thread-safe Hibernate {@code EntityManager} across threads and leads
     * to a sporadic "Flush during cascade is dangerous" failure at the end-of-request commit (HTTP
     * 500 on login). See issue #82.
     * <p>
     * Note: because execution is sequential, the overall {@code timeout} is no longer enforced across
     * evaluators; a slow remote evaluator is now bounded only by its own HTTP client timeout. The
     * method name and signature are kept to minimize the diff; {@code timeout} is currently unused.
     */
    protected Set<RiskEvaluator> evaluateInParallel(
            Set<RiskEvaluator> evaluators,
            @Nonnull RealmModel realm,
            @Nullable UserModel knownUser,
            int retries,
            @Nonnull Duration timeout,
            @Nonnull Tracer tracer,
            @Nonnull Span parentSpan,
            @Nonnull EvaluatorResults results
    ) {
        Set<RiskEvaluator> completedEvaluators = new LinkedHashSet<>();

        for (var evaluator : evaluators) {
            Span span = null;
            try {
                SpanBuilder spanBuilder = tracer.spanBuilder("%s.evaluate".formatted(evaluator.getClass().getSimpleName()));
                spanBuilder.setParent(Context.current().with(parentSpan));
                span = spanBuilder.startSpan();

                executeEvaluator(evaluator, realm, knownUser, retries, results);
                completedEvaluators.add(evaluator);

                if (span.isRecording()) {
                    span.setAttribute("keycloak.risk.engine.evaluator.score", evaluator.getRisk().getScore().name());
                    Span currentSpan = span;
                    evaluator.getRisk().getReason().ifPresent(reason -> currentSpan.setAttribute("keycloak.risk.engine.evaluator.reason", reason));
                    span.setAttribute("keycloak.risk.engine.evaluator.trust", evaluator.getTrust(realm));
                }
            } catch (Exception e) {
                logger.warnf(e, "Evaluator %s failed with exception", evaluator.getClass().getSimpleName());
            } finally {
                if (span != null) {
                    span.end();
                }
            }
        }

        logger.debugf("Risk evaluation completed - %d/%d evaluators finished", completedEvaluators.size(), evaluators.size());

        return completedEvaluators.stream()
                .filter(e -> e.getRisk().isValid())
                .collect(Collectors.toSet());
    }
}
