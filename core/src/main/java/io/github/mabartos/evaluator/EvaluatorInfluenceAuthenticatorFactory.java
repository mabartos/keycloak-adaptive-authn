package io.github.mabartos.evaluator;

import io.github.mabartos.engine.algorithm.EvaluatorInfluence;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import io.github.mabartos.spi.evaluator.RiskEvaluatorFactory;
import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel.Requirement;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.CONTINUOUS;

/** Exposes the influence levels and eligible login evaluators in the flow execution settings. */
public final class EvaluatorInfluenceAuthenticatorFactory implements AuthenticatorFactory {
    public static final String PROVIDER_ID = "adaptive-evaluator-influence";
    static final String INFLUENCE = "influence";
    static final String EVALUATORS = "evaluators";
    private List<RiskEvaluatorFactory> evaluators = List.of();

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        evaluators = factory.getProviderFactoriesStream(RiskEvaluator.class)
                .map(RiskEvaluatorFactory.class::cast)
                .filter(evaluator -> evaluator.evaluationPhase() != CONTINUOUS)
                .sorted(Comparator.comparing(RiskEvaluatorFactory::evaluationPhase)
                        .thenComparing(RiskEvaluatorFactory::getName))
                .toList();
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(INFLUENCE)
                .label("adaptiveEvaluatorInfluence.label")
                .type(ProviderConfigProperty.LIST_TYPE)
                .options(Arrays.stream(EvaluatorInfluence.values()).map(EvaluatorInfluence::name).toList())
                .defaultValue(EvaluatorInfluence.DEFAULT.name())
                .helpText("adaptiveEvaluatorInfluence.help")
                .add()
                .property()
                .name(EVALUATORS)
                .label("adaptiveEvaluatorInfluence.evaluators.label")
                .type(ProviderConfigProperty.MULTIVALUED_LIST_TYPE)
                .options(evaluators.stream().map(RiskEvaluatorFactory::getId).toList())
                .helpText("adaptiveEvaluatorInfluence.evaluators.help")
                .add()
                .build();
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public String getDisplayType() {
        return "Adjust evaluator influence";
    }

    @Override
    public String getHelpText() {
        return "Run before the selected phase starts. The last matching adjustment before that phase wins per evaluator.";
    }

    @Override
    public Authenticator create(KeycloakSession session) {
        return new EvaluatorInfluenceAuthenticator(evaluators);
    }

    @Override
    public Requirement[] getRequirementChoices() {
        return new Requirement[] {Requirement.REQUIRED, Requirement.DISABLED};
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

    @Override
    public String getReferenceCategory() {
        return null;
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void close() {
    }
}
