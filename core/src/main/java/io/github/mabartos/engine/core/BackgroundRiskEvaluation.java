package io.github.mabartos.engine.core;

import io.github.mabartos.context.UserContexts;
import io.github.mabartos.context.device.DeviceRepresentationContext;
import io.github.mabartos.context.ip.client.IpAddressContext;
import io.github.mabartos.context.location.AuthnSessionLocationContext;
import io.github.mabartos.context.location.AuthnSessionLocationContextFactory;
import io.github.mabartos.context.location.LocationContext;
import io.github.mabartos.context.location.LocationDataUtils;
import io.github.mabartos.evaluator.recaptcha.RecaptchaRiskEvaluator;
import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.level.Risk;
import org.jboss.logging.Logger;
import org.keycloak.cluster.ClusterProvider;
import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.SessionExpiration;
import org.keycloak.representations.account.DeviceRepresentation;
import org.keycloak.sessions.AuthenticationSessionCompoundId;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.util.JsonSerialization;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static io.github.mabartos.spi.engine.StoredRiskProperties.LOCATION_MISS_IP;
import static io.github.mabartos.spi.engine.StoredRiskProperties.TIMED_OUT;

/** Coordinates a single BEFORE_AUTHN attempt without opening the browser's session on a worker. */
public final class BackgroundRiskEvaluation {
    private static final Logger logger = Logger.getLogger(BackgroundRiskEvaluation.class);
    private static final String NOTE = "adaptive-before-authn";
    private static final String FAILED = "failed";
    static final String START_NANOS = BackgroundRiskEvaluation.class.getName() + ".start";
    static final Duration WORKER_TIMEOUT = Duration.ofSeconds(5);
    private static final int TASK_TIMEOUT_SECONDS = 10;

    private BackgroundRiskEvaluation() {
    }

    /** Returns whether a background attempt is still recorded, including after failure. */
    public static boolean isPending(AuthenticationSessionModel auth) {
        return auth.getAuthNote(NOTE) != null;
    }

    public static void start(KeycloakSession session, int waitMillis) {
        if (waitMillis < 1 || waitMillis > 10_000) {
            throw new IllegalArgumentException("Background result wait must be between 1 and 10000 ms");
        }
        var auth = session.getContext().getAuthenticationSession();
        if (isPending(auth)) {
            return;
        }
        var realm = auth.getRealm();
        var device = UserContexts.getContext(session, DeviceRepresentationContext.class).getData(realm)
                .orElseGet(DeviceRepresentation::unknown);
        var lifetime = Math.max(TASK_TIMEOUT_SECONDS, SessionExpiration.getAuthSessionLifespan(realm));
        var input = new Input(KeycloakModelUtils.generateId(), realm.getId(), auth.getClient().getId(),
                currentIp(session, realm), device.getBrowser(), device.getOs(), device.getOsVersion(),
                System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(lifetime));
        var captcha = RecaptchaRiskEvaluator.capture(auth);
        var attempt = new Attempt(AuthenticationSessionCompoundId.fromAuthSession(auth).getEncodedId(),
                input, waitMillis);
        auth.setAuthNote(NOTE, serialize(attempt));

        var factory = session.getKeycloakSessionFactory();
        var cluster = session.getProvider(ClusterProvider.class);
        session.getTransactionManager().enlistAfterCompletion(new AbstractKeycloakTransaction() {
            @Override
            protected void commitImpl() {
                try {
                    submit(cluster, factory, input, captcha);
                } catch (RuntimeException e) {
                    logger.warn("Could not start background evaluation. The next login step can submit it again.", e);
                }
            }

            @Override
            protected void rollbackImpl() {
            }
        });
    }

    public static boolean finish(KeycloakSession session) {
        var auth = session.getContext().getAuthenticationSession();
        var note = auth.getAuthNote(NOTE);
        if (note == null) {
            return true;
        }
        if (FAILED.equals(note)) {
            return false;
        }
        var attempt = deserialize(note, Attempt.class);
        var input = attempt.input();
        var realm = auth.getRealm();
        if (!attempt.sessionId().equals(AuthenticationSessionCompoundId.fromAuthSession(auth).getEncodedId())
                || !input.realmId().equals(realm.getId()) || input.expired()) {
            return false;
        }

        // A failed attempt must never accept a late result on a retry.
        auth.setAuthNote(NOTE, FAILED);
        var store = session.singleUseObjects();
        var data = store.remove(input.resultKey());
        if (data == null) {
            var completion = submit(session.getProvider(ClusterProvider.class), session.getKeycloakSessionFactory(),
                    input, RecaptchaRiskEvaluator.capture(auth));
            try {
                if (!await(completion, attempt.waitMillis())) {
                    return false;
                }
            } catch (TimeoutException e) {
                logger.debugf("Background evaluation still pending after waiting %d ms", attempt.waitMillis());
                auth.setAuthNote(TIMED_OUT, "true");
                auth.removeAuthNote(NOTE);
                return true;
            }
            data = store.remove(input.resultKey());
        }
        if (data == null || input.expired()) {
            return false;
        }
        var result = deserialize(data.get("result"), Output.class);
        if (result.timedOut()) {
            logger.debugf("Background evaluation exceeded its %d ms budget", WORKER_TIMEOUT.toMillis());
            auth.setAuthNote(TIMED_OUT, "true");
        }
        if ((result.location() != null || result.locationMiss()) && input.ip().equals(currentIp(session, realm))) {
            if (result.location() != null) {
                AuthnSessionLocationContext cache = UserContexts.getContext(session, AuthnSessionLocationContextFactory.PROVIDER_ID);
                cache.updateCache(realm, LocationDataUtils.parseFromAttribute(result.location()));
            } else {
                LocationContext.rememberMiss(session, input.ip());
            }
        }
        var results = result.evidence().stream().map(Evidence::restore).toList();
        if (!session.getProvider(RiskEngine.class).finishBeforeAuthn(realm, results) && !result.timedOut()) {
            return false;
        }
        auth.removeAuthNote(NOTE);
        return true;
    }

    static boolean await(Future<Boolean> completion, int waitMillis) throws TimeoutException {
        try {
            return Boolean.TRUE.equals(completion.get(waitMillis, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            logger.debug("Background evaluation did not complete successfully", e);
            return false;
        }
    }

    private static Future<Boolean> submit(ClusterProvider cluster, KeycloakSessionFactory factory, Input input,
                                          RecaptchaRiskEvaluator.Captcha captcha) {
        return cluster.executeIfNotExecutedAsync(input.key(), TASK_TIMEOUT_SECONDS, () -> {
            // Joining a finished cluster task can execute the callable again.
            if (input.expired()) {
                return null;
            }
            boolean claimed = KeycloakModelUtils.runJobInTransactionWithResult(factory, worker ->
                    worker.singleUseObjects().putIfAbsent(input.key() + ":claimed", input.lifetime()));
            if (claimed) {
                KeycloakModelUtils.runJobInTransaction(factory, worker -> evaluate(worker, input, captcha));
            }
            return null;
        });
    }

    private static void evaluate(KeycloakSession worker, Input input, RecaptchaRiskEvaluator.Captcha captcha) {
        var realm = worker.realms().getRealm(input.realmId());
        if (realm == null || input.expired()) {
            return;
        }
        worker.getContext().setRealm(realm);
        var client = worker.clients().getClientById(realm, input.clientId());
        if (client == null) {
            return;
        }
        worker.getContext().setClient(client);
        var device = new DeviceRepresentation();
        device.setBrowser(input.browser());
        device.setOs(input.os());
        device.setOsVersion(input.osVersion());
        device.setIpAddress(input.ip());
        worker.setAttribute(DeviceRepresentationContext.class.getName(), device);
        worker.setAttribute(IpAddressContext.class.getName(), input.ip());

        captcha.restore(worker);
        long start = System.nanoTime();
        worker.setAttribute(START_NANOS, start);
        var results = worker.getProvider(RiskEngine.class).evaluateBeforeAuthn(realm);
        var evidence = results.stream().map(Evidence::from).toList();
        var location = UserContexts.getContext(worker, LocationContext.class);
        var cached = location.isInitialized()
                ? location.getData(realm).map(LocationDataUtils::formatToAttribute).orElse(null) : null;
        if (input.expired()) {
            return;
        }

        boolean timedOut = remainingMillis(start, System.nanoTime()) == 0;
        boolean locationMiss = input.ip().equals(worker.getAttribute(LOCATION_MISS_IP));
        var result = serialize(new Output(evidence, cached, locationMiss, timedOut));
        worker.singleUseObjects().put(input.resultKey(), input.lifetime(), Map.of("result", result));
    }

    static String serialize(Object value) {
        try {
            return JsonSerialization.writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalStateException("Could not serialize background evaluation " + value.getClass().getSimpleName(), e);
        }
    }

    static <T> T deserialize(String json, Class<T> type) {
        try {
            return JsonSerialization.readValue(json, type);
        } catch (IOException e) {
            throw new IllegalStateException("Could not deserialize background evaluation " + type.getSimpleName(), e);
        }
    }

    static int remainingMillis(long start, long now) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(now - start);
        return (int) Math.max(0, WORKER_TIMEOUT.toMillis() - elapsed);
    }

    private static String currentIp(KeycloakSession session, RealmModel realm) {
        return UserContexts.getContext(session, IpAddressContext.class).getData(realm).map(Object::toString).orElse("");
    }

    record Input(String id, String realmId, String clientId, String ip, String browser, String os,
                 String osVersion, long expiresAt) {
        String key() {
            return NOTE + ":" + realmId + ":" + id;
        }

        String resultKey() {
            return key() + ":result";
        }

        boolean expired() {
            return System.currentTimeMillis() >= expiresAt;
        }

        long lifetime() {
            return Math.max(1, TimeUnit.MILLISECONDS.toSeconds(expiresAt - System.currentTimeMillis()) + 1);
        }
    }

    record Attempt(String sessionId, Input input, int waitMillis) {
    }

    record Output(List<Evidence> evidence, String location, boolean locationMiss, boolean timedOut) {
    }

    record Evidence(String id, Risk.Score score, String reason, double trust, long nanos) {
        static Evidence from(EvaluatorResult result) {
            return new Evidence(result.evaluatorId(), result.risk().getScore(), result.risk().getReason().orElse(""),
                    result.trust(), result.duration().toNanos());
        }

        EvaluatorResult restore() {
            return new EvaluatorResult(id, Risk.of(score, reason), trust, Duration.ofNanos(nanos));
        }
    }
}
