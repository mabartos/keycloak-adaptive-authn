package io.github.mabartos;

import io.github.mabartos.evaluator.login.LoginFailuresRiskEvaluatorFactory;
import io.github.mabartos.spi.evaluator.RiskEvaluator;
import org.junit.jupiter.api.Test;
import org.keycloak.common.util.Time;
import org.keycloak.events.Event;
import org.keycloak.events.EventStoreProvider;
import org.keycloak.events.EventType;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;

import java.time.Duration;
import java.util.List;

import static io.github.mabartos.spi.level.Risk.Score.MEDIUM;
import static io.github.mabartos.spi.level.Risk.Score.NONE;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

@KeycloakIntegrationTest(config = BasicAdaptiveAuthnTest.Config.class)
class LoginFailuresRiskEvaluatorTest {
    @InjectRealm(config = AdaptiveRealmConfig.class, ref = "adaptive")
    ManagedRealm adaptiveRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    void lastFailureIpMismatchExpiresAfterFifteenMinutes() {
        runOnServer.run(session -> {
            var realm = session.realms().getRealmByName("adaptive");
            session.getContext().setRealm(realm);
            var user = session.users().addUser(realm, "failure-ip-window");
            var store = session.getProvider(EventStoreProvider.class);
            var evaluator = session.getProvider(RiskEvaluator.class, LoginFailuresRiskEvaluatorFactory.PROVIDER_ID);

            // Insert oldest first so each event becomes the latest failure.
            for (int minutes : List.of(16, 15, 14)) {
                var failure = new Event();
                failure.setType(EventType.LOGIN_ERROR);
                failure.setRealmId(realm.getId());
                failure.setUserId(user.getId());
                failure.setIpAddress("192.0.2.10");
                failure.setTime(Time.currentTimeMillis() - Duration.ofMinutes(minutes).toMillis());
                store.onEvent(failure);

                evaluator.evaluateRisk(realm, user);
                assertThat("Failure age in minutes: " + minutes, evaluator.getRisk().getScore(),
                        is(minutes == 14 ? MEDIUM : NONE));
            }
            session.users().removeUser(realm, user);
        });
    }
}
