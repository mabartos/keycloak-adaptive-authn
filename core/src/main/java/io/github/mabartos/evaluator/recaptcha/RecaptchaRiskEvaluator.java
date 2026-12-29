package io.github.mabartos.evaluator.recaptcha;

import io.github.mabartos.engine.core.BackgroundHttpTimeout;
import io.github.mabartos.spi.level.Risk;
import io.github.mabartos.spi.evaluator.EvaluationPhase;
import io.github.mabartos.spi.evaluator.DeviceRiskEvaluator;

import jakarta.annotation.Nonnull;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import org.apache.http.HttpResponse;
import org.apache.http.HttpStatus;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.forms.RecaptchaAssessmentRequest;
import org.keycloak.authentication.forms.RecaptchaAssessmentResponse;
import org.keycloak.connections.httpclient.HttpClientProvider;
import org.keycloak.models.AuthenticatorConfigModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.util.JsonSerialization;
import org.keycloak.utils.StringUtil;

import java.io.IOException;

import static io.github.mabartos.evaluator.recaptcha.RecaptchaAuthenticatorFactory.API_KEY_CONSOLE;
import static io.github.mabartos.evaluator.recaptcha.RecaptchaAuthenticatorFactory.PROJECT_ID_CONSOLE;
import static io.github.mabartos.evaluator.recaptcha.RecaptchaAuthenticatorFactory.SITE_KEY_CONSOLE;
import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.BEFORE_AUTHN;
import static io.github.mabartos.spi.level.Risk.Score.EXTREME;
import static io.github.mabartos.spi.level.Risk.Score.HIGH;
import static io.github.mabartos.spi.level.Risk.Score.INVALID;
import static io.github.mabartos.spi.level.Risk.Score.MEDIUM;
import static io.github.mabartos.spi.level.Risk.Score.NONE;
import static io.github.mabartos.spi.level.Risk.Score.SMALL;
import static io.github.mabartos.spi.level.Risk.Score.VERY_HIGH;
import static io.github.mabartos.spi.level.Risk.Score.VERY_SMALL;

@EvaluationPhase(BEFORE_AUTHN)
public class RecaptchaRiskEvaluator extends DeviceRiskEvaluator implements Authenticator {
    private static final Logger log = Logger.getLogger(RecaptchaRiskEvaluator.class);

    private static final String CONFIG_ID = "adaptive-recaptcha-config";
    protected static final String CAPTCHA_TOKEN_KEY = "adaptive-recaptcha-token";
    protected static final String G_RECAPTCHA_RESPONSE = "g-recaptcha-response";

    private final KeycloakSession session;
    private final CloseableHttpClient httpClient;
    private String recaptchaSiteKey;
    private String recaptchaProjectId;
    private String recaptchaProjectApiKey;

    public RecaptchaRiskEvaluator(KeycloakSession session) {
        this.session = session;
        this.httpClient = session.getProvider(HttpClientProvider.class).getHttpClient();
        this.recaptchaSiteKey = RecaptchaAuthenticatorFactory.getSiteKey().orElse("");
        this.recaptchaProjectId = RecaptchaAuthenticatorFactory.getProjectId().orElse("");
        this.recaptchaProjectApiKey = RecaptchaAuthenticatorFactory.getProjectApiKey().orElse("");
    }

    public static Captcha capture(AuthenticationSessionModel auth) {
        return new Captcha(auth.getAuthNote(CAPTCHA_TOKEN_KEY), auth.getAuthNote(CONFIG_ID));
    }

    public record Captcha(String token, String configId) {
        public void restore(KeycloakSession worker) {
            worker.setAttribute(Captcha.class.getName(), this);
        }

        @Override
        public String toString() {
            return "Captcha[redacted]";
        }
    }

    @Override
    public boolean isRemote() {
        return true;
    }

    @Override
    public boolean allowRetries() {
        return false;
    }

    @Override
    public Risk evaluate(@Nonnull RealmModel realm) {
        var captcha = session.getAttribute(Captcha.class.getName(), Captcha.class);
        if (captcha == null) {
            var auth = session.getContext().getAuthenticationSession();
            if (auth == null) {
                return Risk.invalid("No authentication session available");
            }
            captcha = capture(auth);
        }
        if (captcha.configId() != null) {
            setAuthenticatorConfig(realm.getAuthenticatorConfigById(captcha.configId()));
        }
        if (!configIsValid() || StringUtil.isBlank(captcha.token())) {
            return Risk.invalid("Missing reCAPTCHA configuration or token");
        }
        try {
            var request = buildAssessmentRequest(captcha.token());
            if (!BackgroundHttpTimeout.apply(session, httpClient, request)) {
                return Risk.invalid("Background evaluation timed out");
            }
            try (var response = httpClient.execute(request)) {
                return assess(response);
            }
        } catch (IOException e) {
            log.warnf("reCAPTCHA assessment failed (%s)", e.getClass().getSimpleName());
            return Risk.invalid("Cannot evaluate reCAPTCHA");
        }
    }

    private static Risk assess(HttpResponse response) throws IOException {
        if (response.getStatusLine().getStatusCode() != HttpStatus.SC_OK) {
            log.tracef("Could not create reCAPTCHA assessment: %s", response.getStatusLine());
            EntityUtils.consumeQuietly(response.getEntity());
            return Risk.invalid("Cannot create reCAPTCHA assessment");
        }

        RecaptchaAssessmentResponse assessment = JsonSerialization.readValue(
                response.getEntity().getContent(), RecaptchaAssessmentResponse.class);
        log.trace("Received reCAPTCHA assessment response");

        boolean valid = assessment.getTokenProperties().isValid();
        double score = assessment.getRiskAnalysis().getScore();

        if (valid) {
            return Risk.of(mapDoubleToScore(1.0 - score));
        }
        return Risk.invalid("Cannot evaluate reCAPTCHA");
    }

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        setAuthenticatorConfig(context.getAuthenticatorConfig());

        if (!configIsValid()) {
            log.warn("Cannot obtain configuration for reCAPTCHA v3 risk evaluator: missing authenticator configuration, or env vars. Ignoring this evaluator.");
            context.success();
            return;
        }

        Response response = context.form()
                .setAttribute("recaptchaSiteKey", recaptchaSiteKey)
                .createForm("recaptcha-risk-evaluator.ftl");
        context.challenge(response);
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        MultivaluedMap<String, String> formData = context.getHttpRequest().getDecodedFormParameters();
        var receivedCaptcha = formData.getFirst(G_RECAPTCHA_RESPONSE);
        context.getAuthenticationSession().setAuthNote(CAPTCHA_TOKEN_KEY, receivedCaptcha);
        var config = context.getAuthenticatorConfig();
        context.getAuthenticationSession().setAuthNote(CONFIG_ID, config == null ? null : config.getId());
        context.success();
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

    protected boolean configIsValid() {
        return StringUtil.isNotBlank(recaptchaSiteKey) &&
                StringUtil.isNotBlank(recaptchaProjectId) &&
                StringUtil.isNotBlank(recaptchaProjectApiKey);
    }

    private void setAuthenticatorConfig(AuthenticatorConfigModel config) {
        if (config == null || config.getConfig() == null) {
            return;
        }
        var authenticatorSiteKey = config.getConfig().get(SITE_KEY_CONSOLE);
        var authenticatorProjectId = config.getConfig().get(PROJECT_ID_CONSOLE);
        var authenticatorProjectApiKey = config.getConfig().get(API_KEY_CONSOLE);

        if (StringUtil.isNotBlank(authenticatorSiteKey)) {
            recaptchaSiteKey = authenticatorSiteKey;
        }
        if (StringUtil.isNotBlank(authenticatorProjectId)) {
            recaptchaProjectId = authenticatorProjectId;
        }
        if (StringUtil.isNotBlank(authenticatorProjectApiKey)) {
            recaptchaProjectApiKey = authenticatorProjectApiKey;
        }
    }

    protected HttpPost buildAssessmentRequest(String captcha) throws IOException {
        String url = String.format("https://recaptchaenterprise.googleapis.com/v1/projects/%s/assessments?key=%s",
                recaptchaProjectId, recaptchaProjectApiKey);

        HttpPost request = new HttpPost(url);
        RecaptchaAssessmentRequest body = new RecaptchaAssessmentRequest(
                captcha, recaptchaSiteKey, "LOGIN");
        request.setEntity(new StringEntity(JsonSerialization.writeValueAsString(body)));
        request.setHeader("Content-type", "application/json; charset=utf-8");

        log.trace("Built reCAPTCHA assessment request");
        return request;
    }

    /**
     * TODO - find a better way on how to map it
     * Map a double risk value (0.0-1.0) to the corresponding Risk.Score enum
     */
    private static Risk.Score mapDoubleToScore(Double riskValue) {
        if (riskValue == null || riskValue < 0.0 || riskValue > 1.0) {
            return INVALID;
        }

        if (riskValue < 0.05) return NONE;
        if (riskValue < 0.2) return VERY_SMALL;
        if (riskValue < 0.4) return SMALL;
        if (riskValue < 0.6) return MEDIUM;
        if (riskValue < 0.775) return HIGH;
        if (riskValue < 0.925) return VERY_HIGH;
        return EXTREME;
    }
}
