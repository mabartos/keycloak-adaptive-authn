package io.github.mabartos;

import io.github.mabartos.evaluator.EvaluatorUtils;
import io.github.mabartos.evaluator.browser.BrowserRiskEvaluator;
import io.github.mabartos.ui.RiskBasedPoliciesUiTab;
import org.junit.jupiter.api.Test;
import org.keycloak.component.ComponentModel;
import org.keycloak.services.ui.extend.UiTabProvider;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import static io.github.mabartos.spi.evaluator.RiskEvaluatorFactory.getTrustConfig;
import static io.github.mabartos.spi.evaluator.RiskEvaluatorFactory.isEnabledConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = ChainedUserContextTest.Config.class)
public class RiskBasedPoliciesUiTabTest {

    @InjectRealm(config = AdaptiveRealmConfig.class, ref = "adaptive")
    ManagedRealm adaptiveRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    public void loadsRealmValuesAndDefaults() {
        runOnServer.run(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            var tab = (RiskBasedPoliciesUiTab) session.getKeycloakSessionFactory()
                    .getProviderFactory(UiTabProvider.class, "Risk-based policies");
            var enabled = isEnabledConfig(BrowserRiskEvaluator.class);
            var trust = getTrustConfig(BrowserRiskEvaluator.class);
            realm.setAttribute(enabled, "false");
            realm.setAttribute(trust, "0.75");
            var model = new ComponentModel();
            tab.validateConfiguration(session, realm, model);
            assertEquals("false", model.get(enabled));
            assertEquals("0.75", model.get(trust));

            realm.setAttribute(enabled, " ");
            realm.removeAttribute(trust);
            var defaults = new ComponentModel();
            tab.validateConfiguration(session, realm, defaults);
            assertEquals("true", defaults.get(enabled));
            assertEquals("1.0", defaults.get(trust));
            assertTrue(EvaluatorUtils.isEvaluatorEnabled(realm, BrowserRiskEvaluator.class));
        });
    }

    @Test
    public void preservesAdminChangesOnRepeatedSaves() {
        runOnServer.run(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            var model = realm.getComponentsStream(realm.getId(), UiTabProvider.class.getName())
                    .filter(component -> "Risk-based policies".equals(component.getProviderId()))
                    .findFirst().orElseThrow();
            var enabled = isEnabledConfig(BrowserRiskEvaluator.class);
            var trust = getTrustConfig(BrowserRiskEvaluator.class);
            model.getConfig().putSingle(enabled, "false");
            model.getConfig().putSingle(trust, "0.75");
            realm.updateComponent(model);
            assertFalse(EvaluatorUtils.isEvaluatorEnabled(realm, BrowserRiskEvaluator.class));
            assertEquals("0.75", realm.getAttribute(trust));

            var updated = realm.getComponent(model.getId());
            updated.getConfig().putSingle(enabled, "true");
            updated.getConfig().putSingle(trust, "0.5");
            realm.updateComponent(updated);
            assertEquals("true", realm.getAttribute(enabled));
            assertEquals("0.5", realm.getAttribute(trust));
        });
    }
}
