package io.github.mabartos;

import io.github.mabartos.context.UserContexts;
import io.github.mabartos.context.ip.client.IpAddressContext;
import io.github.mabartos.context.location.AuthnSessionLocationContext;
import io.github.mabartos.context.location.GlobalCacheLocationContext;
import io.github.mabartos.context.location.LocationContext;
import io.github.mabartos.context.location.LocationDataUtils;
import io.github.mabartos.engine.core.BackgroundRiskEvaluation;
import io.github.mabartos.engine.core.DefaultRiskEngine;
import io.github.mabartos.evaluator.login.LoginFailuresRiskEvaluatorFactory;
import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.engine.RiskScoreAlgorithm;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import io.github.mabartos.spi.level.Risk;
import io.github.mabartos.spi.remote.RemoteCallExecutor;
import org.junit.jupiter.api.Test;
import org.keycloak.sessions.AuthenticationSessionCompoundId;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import java.time.Duration;
import java.util.List;

import static io.github.mabartos.spi.engine.StoredRiskProperties.LOCATION_MISS_IP;
import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.BEFORE_AUTHN;
import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.USER_KNOWN;
import static io.github.mabartos.spi.level.Risk.Score.HIGH;
import static io.github.mabartos.spi.level.Risk.Score.MEDIUM;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;

@KeycloakIntegrationTest(config = RiskEngineIT.Config.class)
class RiskEngineIT {
    @InjectRealm(config = AdaptiveRealmConfig.class, ref = "adaptive", lifecycle = LifeCycle.CLASS)
    ManagedRealm adaptiveRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    void evaluatesLoginFailuresWithTheRequestSession() {
        runOnServer.run(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            session.getContext().setRealm(realm);
            var user = session.users().getUserByUsername(realm, "user");
            var client = realm.getClientByClientId("account");
            var root = session.authenticationSessions().createRootAuthenticationSession(realm);
            session.getContext().setClient(client);
            session.getContext().setAuthenticationSession(root.createAuthenticationSession(client));
            var engine = session.getProvider(RiskEngine.class);
            assertThat(engine, instanceOf(DefaultRiskEngine.class));
            var evaluator = session.getProvider(RiskEvaluator.class, LoginFailuresRiskEvaluatorFactory.PROVIDER_ID);
            assertThat(engine.getRiskEvaluators(USER_KNOWN, realm).contains(evaluator), is(true));
            assertThat(evaluator.getRisk().isValid(), is(false));

            var score = engine.evaluateRisk(USER_KNOWN, realm, user);

            assertThat(score.isValid(), is(true));
            assertThat(engine.getRisk(USER_KNOWN).getScore(), is(score.getScore()));
            assertThat(engine.getOverallRisk().isValid(), is(true));
            assertThat(engine.getOverallRisk().getScore(), is(engine.getRiskScoreAlgorithm(realm).getOverallRisk().getScore()));
            assertThat(evaluator.getRisk().isValid(), is(true));
            assertThat(session.getTransactionManager().isActive(), is(true));
            assertThat(session.getTransactionManager().getRollbackOnly(), is(false));
            session.authenticationSessions().removeRootAuthenticationSession(realm, root);
        });
    }

    @Test
    void handsOffBackgroundResultsOnlyToTheStartingTab() {
        var encoded = runOnServer.fetchString(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            var client = realm.getClientByClientId("account");
            var root = session.authenticationSessions().createRootAuthenticationSession(realm);
            var auth = root.createAuthenticationSession(client);
            session.getContext().setRealm(realm);
            session.getContext().setClient(client);
            session.getContext().setAuthenticationSession(auth);

            session.setAttribute(IpAddressContext.class.getName(), "192.0.2.82");
            new GlobalCacheLocationContext(session).updateCache(realm, LocationDataUtils.create("CZ", "Brno"));
            BackgroundRiskEvaluation.start(session, 5000);
            var note = auth.getAuthNote("adaptive-before-authn");
            assertThat(note, notNullValue());
            BackgroundRiskEvaluation.start(session, 5000);
            assertThat(auth.getAuthNote("adaptive-before-authn"), is(note));
            return AuthenticationSessionCompoundId.fromAuthSession(auth).getEncodedId();
        });

        runOnServer.run(session -> {
            var id = AuthenticationSessionCompoundId.encoded(encoded);
            var realm = session.realms().getRealmByName("adaptive");
            var client = realm.getClientByClientId("account");
            var root = session.authenticationSessions().getRootAuthenticationSession(realm, id.getRootSessionId());
            var auth = root.getAuthenticationSession(client, id.getTabId());
            session.getContext().setRealm(realm);
            session.getContext().setClient(client);
            var note = auth.getAuthNote("adaptive-before-authn");
            session.setAttribute(IpAddressContext.class.getName(), "192.0.2.82");
            var other = root.createAuthenticationSession(client);
            other.setAuthNote("adaptive-before-authn", note);
            session.getContext().setAuthenticationSession(other);
            assertThat(BackgroundRiskEvaluation.finish(session), is(false));

            session.getContext().setAuthenticationSession(auth);
            var location = new AuthnSessionLocationContext(session);
            assertThat(location.initData(realm).isEmpty(), is(true));
            assertThat(BackgroundRiskEvaluation.finish(session), is(true));
            assertThat(location.initData(realm).orElseThrow().getCity(), is("Brno"));
            assertThat(session.getProvider(RiskEngine.class).getRisk(BEFORE_AUTHN).isValid(), is(true));

            auth.setAuthNote("adaptive-before-authn", note);
            assertThat(BackgroundRiskEvaluation.finish(session), is(false));
            session.authenticationSessions().removeRootAuthenticationSession(realm, root);
        });
    }

    @Test
    void reusesBackgroundLocationMissOnlyForTheSameIp() {
        var encoded = runOnServer.fetchString(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            var client = realm.getClientByClientId("account");
            var root = session.authenticationSessions().createRootAuthenticationSession(realm);
            var auth = root.createAuthenticationSession(client);
            session.getContext().setRealm(realm);
            session.getContext().setClient(client);
            session.getContext().setAuthenticationSession(auth);
            session.setAttribute(IpAddressContext.class.getName(), "127.0.0.1");
            BackgroundRiskEvaluation.start(session, 5000);
            return AuthenticationSessionCompoundId.fromAuthSession(auth).getEncodedId();
        });

        runOnServer.run(session -> {
            var id = AuthenticationSessionCompoundId.encoded(encoded);
            var realm = session.realms().getRealmByName("adaptive");
            var client = realm.getClientByClientId("account");
            var root = session.authenticationSessions().getRootAuthenticationSession(realm, id.getRootSessionId());
            var auth = root.getAuthenticationSession(client, id.getTabId());
            session.getContext().setRealm(realm);
            session.getContext().setClient(client);
            session.getContext().setAuthenticationSession(auth);
            session.setAttribute(IpAddressContext.class.getName(), "127.0.0.1");
            assertThat(BackgroundRiskEvaluation.finish(session), is(true));
            assertThat(auth.getAuthNote(LOCATION_MISS_IP), is("127.0.0.1"));

            // A repeated lookup would write a fresh request marker.
            session.removeAttribute(LOCATION_MISS_IP);
            var location = UserContexts.getContext(session, LocationContext.class);
            assertThat(location.getData(realm).isEmpty(), is(true));
            assertThat(session.getAttribute(LOCATION_MISS_IP), nullValue());

            session.setAttribute(IpAddressContext.class.getName(), "127.0.0.2");
            assertThat(location.getData(realm).isEmpty(), is(true));
            assertThat(auth.getAuthNote(LOCATION_MISS_IP), is("127.0.0.2"));
            session.authenticationSessions().removeRootAuthenticationSession(realm, root);
        });
    }

    @Test
    void scoresSnapshotsUsingTheirRecordedTrust() {
        runOnServer.run(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            session.getContext().setRealm(realm);
            var user = session.users().getUserByUsername(realm, "user");
            var results = List.of(
                    new EvaluatorResult("first", Risk.of(HIGH), 0.5, Duration.ZERO),
                    new EvaluatorResult("second", Risk.of(MEDIUM), 1.0, Duration.ZERO));

            var weighted = session.getProvider(RiskScoreAlgorithm.class, "weighted-average");
            var logOdds = session.getProvider(RiskScoreAlgorithm.class, "log-odds");

            assertThat(weighted.evaluateRisk(results, USER_KNOWN, realm, user).getScore(),
                    closeTo((0.7 * 0.5 + 0.5) / 1.5, 1e-9));
            assertThat(logOdds.evaluateRisk(results, USER_KNOWN, realm, user).getScore(),
                    closeTo(1.0 / (1.0 + Math.exp(-(1.5 * 0.5 + 0.8 - 0.5))), 1e-9));
        });
    }

    @Test
    void resolvesBothRemoteExecutorsIndependentlyOfTheEngine() {
        runOnServer.run(session -> {
            var executor = session.getProvider(RemoteCallExecutor.class);
            assertThat(executor, notNullValue());
            assertThat(executor, sameInstance(session.getProvider(RemoteCallExecutor.class, "virtual-threads")));
            assertThat(session.getProvider(RemoteCallExecutor.class, "mutiny"), notNullValue());
        });
    }

    public static class Config implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder builder) {
            // Exercise the location cache with an empty resolver chain, independent of external services.
            for (String provider : List.of("ipapi-co-free", "ipapi-co-pro", "ip-api-com-free", "ip-api-com-pro")) {
                builder.option("spi-geo-ip-resolver--" + provider + "--enabled", "false");
            }
            return builder.dependency("io.github.mabartos", "keycloak-adaptive-authn")
                    .dependency("io.github.mabartos", "keycloak-adaptive-ext-ip-api")
                    .option("features", "declarative-ui");
        }
    }
}
