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
package io.github.mabartos.level;

import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.engine.RiskScoreAlgorithm;
import io.github.mabartos.spi.engine.StoredRiskProperties;
import io.github.mabartos.spi.level.AdvancedRiskLevels;
import io.github.mabartos.spi.level.RiskLevel;
import io.github.mabartos.spi.level.ResultRisk;
import io.github.mabartos.spi.level.SimpleRiskLevels;
import io.github.mabartos.ui.RiskBasedPoliciesUiTab;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.authenticators.conditional.ConditionalAuthenticator;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.utils.StringUtil;

import java.util.List;

/**
 * Condition for checking the evaluated overall risk score.
 * Gets risk levels directly from the RiskScoreAlgorithm being used.
 */
public class RiskLevelCondition implements ConditionalAuthenticator {
    private static final Logger logger = Logger.getLogger(RiskLevelCondition.class);

    private final boolean isAdvanced;

    public RiskLevelCondition(boolean isAdvanced) {
        this.isAdvanced = isAdvanced;
    }

    @Override
    public boolean matchCondition(AuthenticationFlowContext context) {
        final AuthenticatorConfigModel authConfig = context.getAuthenticatorConfig();

        if (authConfig == null) {
            return false;
        }

        // Check if risk-based authentication is enabled
        var riskEngine = context.getSession().getProvider(RiskEngine.class);
        if (riskEngine == null) {
            logger.error("RiskEngine not available");
            throw new IllegalStateException("RiskEngine not found");
        }
        if (!riskEngine.isRiskBasedAuthnEnabled(context.getRealm())) {
            logger.warn("Risk-based authentication is disabled. Skipping risk level condition check.");
            return false;
        }

        RiskScoreAlgorithm algorithm = riskEngine.getRiskScoreAlgorithm(context.getRealm());
        if (algorithm == null) {
            logger.error("RiskScoreAlgorithm not available");
            throw new IllegalStateException("RiskScoreAlgorithm not found");
        }

        // Get the appropriate risk levels (simple or advanced) from the algorithm
        List<RiskLevel> riskLevels = isAdvanced
                ? algorithm.getAdvancedRiskLevels().getLevels()
                : algorithm.getSimpleRiskLevels().getLevels();
        var configuredLevel = authConfig.getConfig().get(AbstractRiskLevelConditionFactory.LEVEL_CONFIG);
        var level = riskLevels.stream()
                .filter(candidate -> candidate.name().equals(configuredLevel))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Cannot find specified level: " + configuredLevel));

        var overallRisk = algorithm.getOverallRisk();
        var timedOut = Boolean.parseBoolean(context.getAuthenticationSession().getAuthNote(StoredRiskProperties.TIMED_OUT));
        if (timedOut || overallRisk == null || !overallRisk.isValid()) {
            var fallback = getFallbackLevel(context.getRealm(), riskLevels);
            var selected = selectFallback(riskLevels, fallback, overallRisk);
            logger.warnf("Risk evaluation %s. Configured fallback %s, selected level %s",
                    timedOut ? "timed out" : "returned no valid score", fallback, selected);
            return level.name().equals(selected);
        }

        var description = isAdvanced ? AdvancedRiskLevels.getDescription() : SimpleRiskLevels.getDescription();
        var score = overallRisk.getScore();
        if (level.matchesRisk(score)) {
            logger.debugf("Using %s risk levels from algorithm: %s", description, algorithm.getClass().getSimpleName());
            logger.debugf("Risk Level Condition (%s) matches the evaluated level: %f < %f <= %f",
                    level.name(), level.lowestRiskValue(), score, level.highestRiskValue());
            return true;
        }
        logger.tracef("Using %s risk levels from algorithm: %s", description, algorithm.getClass().getSimpleName());
        logger.tracef("Risk Level Condition (%s) DOES NOT MATCH the evaluated level: %f", level.name(), score);
        return false;
    }

    // A timeout must never lower a higher risk indicated by the available evidence.
    static String selectFallback(List<RiskLevel> levels, String fallback, ResultRisk risk) {
        if (risk == null || !risk.isValid()) {
            return fallback;
        }
        var minimum = levels.stream().filter(level -> level.name().equals(fallback))
                .mapToDouble(RiskLevel::highestRiskValue).findFirst().orElse(1.0);
        return levels.stream().filter(level -> level.matchesRisk(risk.getScore()))
                .filter(level -> level.highestRiskValue() > minimum)
                .map(RiskLevel::name).findFirst().orElse(fallback);
    }

    private String getFallbackLevel(RealmModel realm, List<RiskLevel> riskLevels) {
        String configKey = isAdvanced
                ? RiskBasedPoliciesUiTab.ADVANCED_FALLBACK_LEVEL_CONFIG
                : RiskBasedPoliciesUiTab.SIMPLE_FALLBACK_LEVEL_CONFIG;
        String defaultFallback = SimpleRiskLevels.MEDIUM;

        String fallback = realm.getAttribute(configKey);
        if (StringUtil.isNotBlank(fallback) && riskLevels.stream().anyMatch(l -> l.name().equals(fallback))) {
            return fallback;
        }
        return defaultFallback;
    }

    @Override
    public void action(AuthenticationFlowContext context) {

    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {

    }

    @Override
    public void close() {

    }
}
