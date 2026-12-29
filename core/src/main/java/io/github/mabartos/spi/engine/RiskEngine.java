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
package io.github.mabartos.spi.engine;

import io.github.mabartos.spi.level.ResultRisk;
import io.github.mabartos.spi.level.Risk;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.provider.Provider;

import java.util.List;
import java.util.Set;

/**
 * Risk engine for aggregating risk scores from the {@link RiskEvaluator}s and calculating the overall risk score for
 * the whole authentication request.
 */
public interface RiskEngine extends Provider {
    /**
     * Default period for continuous risk evaluation in minutes
     */
    int DEFAULT_CONTINUOUS_RISK_EVALUATION_PERIOD_MINUTES = 10;

    /**
     * Get the overall risk score for the authentication request
     * Never must be null - return {@link Risk#invalid()} instead
     *
     * @return risk score in range (0,1> with additional parameters
     */
    ResultRisk getOverallRisk();

    /**
     * Get the risk score for the specific {@link RiskEvaluator.EvaluationPhase} evaluation phase
     * Never must be null - return {@link Risk#invalid()} instead
     *
     * @return risk score in range (0,1> with additional parameters
     */
    ResultRisk getRisk(RiskEvaluator.EvaluationPhase phase);

    /**
     * Risk evaluators that contributes to the overall risk score calculations based on the requirement of knowing the user
     *
     * @return set of risk evaluators
     */
    Set<RiskEvaluator> getRiskEvaluators(@Nonnull RiskEvaluator.EvaluationPhase evaluationPhase, @Nonnull RealmModel realm);

    /**
     * Start the risk scores evaluation for evaluation phase
     *
     * @param evaluationPhase {@link RiskEvaluator.EvaluationPhase}
     * @param knownUser       information about the user - if the {@code #evaluationPhase} is {@link RiskEvaluator.EvaluationPhase#BEFORE_AUTHN}, the {@code #knownUser} is null
     */
    ResultRisk evaluateRisk(@Nonnull RiskEvaluator.EvaluationPhase evaluationPhase,
                      @Nonnull RealmModel realm,
                      @Nullable UserModel knownUser);

    /** Run BEFORE_AUTHN in a fresh worker session without a browser request. */
    List<EvaluatorResult> evaluateBeforeAuthn(@Nonnull RealmModel realm);

    /** Score and store the completed background evidence in the login request. */
    boolean finishBeforeAuthn(@Nonnull RealmModel realm, @Nonnull List<EvaluatorResult> results);

    /**
     * Get the risk score algorithm for the given realm
     *
     * @param realm the realm to resolve the algorithm for
     * @return the risk score algorithm
     */
    RiskScoreAlgorithm getRiskScoreAlgorithm(@Nonnull RealmModel realm);

    /**
     * Check if risk-based authentication is enabled for the current realm
     *
     * @return true if risk-based authentication is enabled, false otherwise
     */
    boolean isRiskBasedAuthnEnabled(@Nonnull RealmModel realm);

    @Override
    default void close() {

    }
}
