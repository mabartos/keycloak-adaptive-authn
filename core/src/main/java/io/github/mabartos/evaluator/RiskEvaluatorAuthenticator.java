package io.github.mabartos.evaluator;

import io.github.mabartos.engine.core.BackgroundRiskEvaluation;
import io.github.mabartos.spi.audit.RiskAuditPublisher;
import io.github.mabartos.spi.engine.ConfigurableRequirements;
import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.AuthenticationFlowError;
import org.keycloak.authentication.Authenticator;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

import java.util.Optional;

import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.BACKGROUND;
import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.DEFAULT_BACKGROUND;
import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.DEFAULT_WAIT_MILLIS;
import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.REQUIRES_USER_CONFIG;
import static io.github.mabartos.evaluator.RiskEvaluatorAuthenticatorFactory.WAIT_MILLIS;

public class RiskEvaluatorAuthenticator implements Authenticator, ConfigurableRequirements {
    private static final Logger logger = Logger.getLogger(RiskEvaluatorAuthenticator.class);

    private final KeycloakSession session;
    private final RiskEngine riskEngine;

    public RiskEvaluatorAuthenticator(KeycloakSession session) {
        this.session = session;
        this.riskEngine = session.getProvider(RiskEngine.class);
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        if (!riskEngine.isRiskBasedAuthnEnabled(context.getRealm())) {
            context.success();
            return;
        }

        var config = context.getAuthenticatorConfig();
        var requiresUser = requiresUser(config);
        var phase = requiresUser ? RiskEvaluator.EvaluationPhase.USER_KNOWN : RiskEvaluator.EvaluationPhase.BEFORE_AUTHN;
        var storedRisk = riskEngine.getRisk(phase);

        try {
            if (requiresUser && !BackgroundRiskEvaluation.finish(session)) {
                logger.warn("Missing or expired background risk evaluation");
                context.failure(AuthenticationFlowError.GENERIC_AUTHENTICATION_ERROR);
                return;
            }
            if (!requiresUser && !storedRisk.isValid() && startBackground(config)) {
                context.success();
                return;
            }
        } catch (RuntimeException e) {
            logger.error("Background risk evaluation failed", e);
            context.failure(AuthenticationFlowError.INTERNAL_ERROR);
            return;
        }

        if (storedRisk.isValid()) {
            logger.debugf("Risk for phase '%s' is already evaluated ('%s'). Skipping it...", phase.name(), storedRisk.getScore());
            if (requiresUser && context.getUser() != null) {
                auditStoredRisk(context);
            }
        } else {
            riskEngine.evaluateRisk(phase, context.getRealm(), context.getUser());
        }

        context.success();
    }

    private void auditStoredRisk(AuthenticationFlowContext context) {
        var auditPublisher = RiskAuditPublisher.get(session);
        if (auditPublisher != null) {
            auditPublisher.recordLoginEvaluationFromStored(context.getRealm(), context.getUser());
            auditPublisher.flushNow(); // sync path when evaluation was skipped
        }
    }

    private boolean startBackground(AuthenticatorConfigModel model) {
        if (!backgroundEnabled(model)) {
            return false;
        }
        int wait = setting(model, WAIT_MILLIS).map(Integer::parseInt).orElse(DEFAULT_WAIT_MILLIS);
        BackgroundRiskEvaluation.start(session, wait);
        return true;
    }

    static boolean backgroundEnabled(AuthenticatorConfigModel model) {
        return setting(model, BACKGROUND).map(Boolean::parseBoolean).orElse(DEFAULT_BACKGROUND);
    }

    @Override
    public boolean requiresUser(AuthenticatorConfigModel model) {
        return setting(model, REQUIRES_USER_CONFIG).map(Boolean::parseBoolean).orElse(false);
    }

    private static Optional<String> setting(AuthenticatorConfigModel model, String key) {
        return Optional.ofNullable(model).map(AuthenticatorConfigModel::getConfig).map(config -> config.get(key));
    }

    @Override
    public void action(AuthenticationFlowContext context) {

    }

    @Override
    public boolean requiresUser() {
        return false;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return false;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {

    }

    @Override
    public void close() {

    }
}
