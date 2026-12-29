package io.github.mabartos.evaluator;

import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

import java.util.List;

public class RiskEvaluatorAuthenticatorFactory implements AuthenticatorFactory {
    public static final String PROVIDER_ID = "default-risk-evaluator";

    public static final String REQUIRES_USER_CONFIG = "requiresUserConfig";

    static final String BACKGROUND = "backgroundBeforeAuthn";
    static final String WAIT_MILLIS = "backgroundWaitMillis";
    static final boolean DEFAULT_BACKGROUND = true;
    static final int DEFAULT_WAIT_MILLIS = 500;

    @Override
    public Authenticator create(KeycloakSession session) {
        return new RiskEvaluatorAuthenticator(session);
    }

    @Override
    public String getDisplayType() {
        return "Risk score evaluator for the adaptive authentication";
    }

    @Override
    public String getReferenceCategory() {
        return null;
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

    private static final AuthenticationExecutionModel.Requirement[] REQUIREMENT_CHOICES = {
            AuthenticationExecutionModel.Requirement.REQUIRED,
            AuthenticationExecutionModel.Requirement.DISABLED
    };

    @Override
    public AuthenticationExecutionModel.Requirement[] getRequirementChoices() {
        return REQUIREMENT_CHOICES;
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public String getHelpText() {
        return "Evaluate probability of improper authentication";
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(REQUIRES_USER_CONFIG)
                .label(REQUIRES_USER_CONFIG)
                .helpText(REQUIRES_USER_CONFIG + ".tooltip")
                .type(ProviderConfigProperty.BOOLEAN_TYPE)
                .defaultValue(false)
                .add()
                .property()
                .name(BACKGROUND)
                .label("Run the before-authentication phase in the background")
                .helpText("Requires a user-known evaluation after credentials. Disable to finish evaluation before showing the login form.")
                .type(ProviderConfigProperty.BOOLEAN_TYPE)
                .defaultValue(DEFAULT_BACKGROUND)
                .add()
                .property()
                .name(WAIT_MILLIS)
                .label("Background result wait (ms)")
                .helpText("Wait after credentials for pending checks. A timeout applies the configured fallback level. Range 1 to 10000 ms.")
                .type(ProviderConfigProperty.INTEGER_TYPE)
                .defaultValue(DEFAULT_WAIT_MILLIS)
                .add()
                .build();
    }


    @Override
    public void init(Config.Scope config) {

    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {

    }

    @Override
    public void close() {

    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }
}
