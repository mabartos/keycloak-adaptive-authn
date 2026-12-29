package io.github.mabartos;

import io.github.mabartos.engine.core.DefaultRiskEngine;
import io.github.mabartos.evaluator.login.LoginFailuresRiskEvaluatorFactory;
import io.github.mabartos.spi.engine.RiskEngine;
import io.github.mabartos.spi.engine.RiskScoreAlgorithm;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import io.github.mabartos.spi.level.Risk;
import io.github.mabartos.spi.remote.RemoteCallExecutor;
import org.junit.jupiter.api.Test;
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

import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.USER_KNOWN;
import static io.github.mabartos.spi.level.Risk.Score.HIGH;
import static io.github.mabartos.spi.level.Risk.Score.MEDIUM;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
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
            var engine = session.getProvider(RiskEngine.class);
            assertThat(engine, instanceOf(DefaultRiskEngine.class));
            var evaluator = session.getProvider(RiskEvaluator.class, LoginFailuresRiskEvaluatorFactory.PROVIDER_ID);
            assertThat(engine.getRiskEvaluators(USER_KNOWN, realm).contains(evaluator), is(true));
            assertThat(evaluator.getRisk().isValid(), is(false));

            var score = engine.evaluateRisk(USER_KNOWN, realm, user);

            assertThat(score.isValid(), is(true));
            assertThat(evaluator.getRisk().isValid(), is(true));
            assertThat(session.getTransactionManager().isActive(), is(true));
            assertThat(session.getTransactionManager().getRollbackOnly(), is(false));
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
            return builder.dependency("io.github.mabartos", "keycloak-adaptive-authn")
                    .option("features", "declarative-ui");
        }
    }
}
