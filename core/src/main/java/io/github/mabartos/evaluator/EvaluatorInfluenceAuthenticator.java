package io.github.mabartos.evaluator;

import io.github.mabartos.engine.algorithm.EvaluatorInfluence;
import io.github.mabartos.engine.core.BackgroundRiskEvaluation;
import io.github.mabartos.spi.engine.StoredRiskProvider;
import io.github.mabartos.spi.evaluator.RiskEvaluatorFactory;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.utils.StringUtil;

import java.util.List;
import java.util.Set;

import static io.github.mabartos.evaluator.EvaluatorInfluenceAuthenticatorFactory.EVALUATORS;
import static io.github.mabartos.evaluator.EvaluatorInfluenceAuthenticatorFactory.INFLUENCE;
import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.BEFORE_AUTHN;
import static org.keycloak.models.Constants.CFG_DELIMITER_PATTERN;

/** Records the configured influence for selected evaluators in the current authentication session. */
public final class EvaluatorInfluenceAuthenticator implements Authenticator {
    private final List<RiskEvaluatorFactory> evaluators;

    EvaluatorInfluenceAuthenticator(List<RiskEvaluatorFactory> evaluators) {
        this.evaluators = evaluators;
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        var model = context.getAuthenticatorConfig();
        if (model != null && model.getConfig() != null) {
            var config = model.getConfig();
            var influence = EvaluatorInfluence.fromName(config.get(INFLUENCE));
            var selection = config.get(EVALUATORS);
            Set<String> selectedIds = StringUtil.isBlank(selection)
                    ? Set.of() : Set.copyOf(List.of(CFG_DELIMITER_PATTERN.split(selection)));
            var storage = context.getSession().getProvider(StoredRiskProvider.class);
            boolean pending = BackgroundRiskEvaluation.isPending(context.getAuthenticationSession());
            for (var evaluator : evaluators) {
                // Background evidence is scored later, using the influence set before the phase started.
                if (pending && evaluator.evaluationPhase() == BEFORE_AUTHN) {
                    continue;
                }
                var id = evaluator.getId();
                if (selectedIds.contains(id)) {
                    influence.store(storage, id);
                }
            }
        }
        context.success();
    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }

    @Override
    public void action(AuthenticationFlowContext context) {
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
    }

    @Override
    public void close() {
    }
}
