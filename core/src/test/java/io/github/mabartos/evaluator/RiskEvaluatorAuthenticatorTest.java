package io.github.mabartos.evaluator;

import org.junit.jupiter.api.Test;
import org.keycloak.models.AuthenticatorConfigModel;

import java.util.Map;

import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticator.backgroundEnabled;
import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.BACKGROUND;
import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.REQUIRES_USER_CONFIG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiskEvaluatorAuthenticatorTest {
    @Test
    void backgroundIsEnabledForNewAndExistingFlows() {
        assertTrue(backgroundEnabled(null));
        var model = new AuthenticatorConfigModel();
        model.setConfig(Map.of(REQUIRES_USER_CONFIG, "false"));
        assertTrue(backgroundEnabled(model));

        var property = new RiskEvaluatorAuthenticatorFactory().getConfigProperties().stream()
                .filter(config -> BACKGROUND.equals(config.getName()))
                .findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, property.getDefaultValue());
    }

    @Test
    void explicitOptOutKeepsEvaluationSynchronous() {
        var model = new AuthenticatorConfigModel();
        model.setConfig(Map.of(BACKGROUND, "false"));
        assertFalse(backgroundEnabled(model));
    }
}
