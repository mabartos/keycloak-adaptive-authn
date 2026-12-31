package io.github.mabartos;

import io.github.mabartos.evaluator.client.ClientRoleRiskEvaluator;
import io.github.mabartos.spi.level.Risk;
import org.junit.jupiter.api.Test;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.UserModel;
import org.keycloak.sessions.AuthenticationSessionModel;
import org.keycloak.sessions.RootAuthenticationSessionModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import java.io.Serializable;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;

@KeycloakIntegrationTest(config = ClientRoleRiskEvaluatorIT.Config.class)
class ClientRoleRiskEvaluatorIT {

    private static final String TEST_CLIENT_ID = "risk-role-client";

    @InjectRealm(config = AdaptiveRealmConfig.class, ref = "adaptive", lifecycle = LifeCycle.CLASS)
    ManagedRealm adaptiveRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    void evaluate_returnsConfiguredScoreForMappedClientRole() {
        withRoleFixture((session, realm, client, user) -> {
            setRoleScore(client, "admin", Risk.Score.HIGH);
            grantClientRole(user, client, "admin");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.HIGH));
                assertThat(risk.getReason().orElse(""), containsString("admin"));
            });
        });
    }

    @Test
    void evaluate_usesPrefixHeuristicsWhenNoAttribute() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, "manage-reports");
            grantClientRole(user, client, "manage-reports");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.MEDIUM));
                assertThat(risk.getReason().orElse(""), containsString("manage-reports"));
            });
        });
    }

    @Test
    void evaluate_returnsNegativeLowWhenUserHasNoClientRoles() {
        withRoleFixture((session, realm, client, user) -> {
            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.NEGATIVE_LOW));
            });
        });
    }

    @Test
    void evaluate_usesMaxScoreAcrossMappedRoles() {
        withRoleFixture((session, realm, client, user) -> {
            setRoleScore(client, "admin", Risk.Score.HIGH);
            setRoleScore(client, "viewer", Risk.Score.VERY_SMALL);
            grantClientRole(user, client, "admin");
            grantClientRole(user, client, "viewer");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.HIGH));
            });
        });
    }

    @Test
    void evaluate_attributeOverridesPrefixHeuristic() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, "manage-reports");
            setRoleScore(client, "manage-reports", Risk.Score.NONE);
            grantClientRole(user, client, "manage-reports");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.NONE));
                assertThat(risk.getReason().orElse(""), containsString("manage-reports"));
            });
        });
    }

    @Test
    void evaluate_usesPrefixScoreForUnconfiguredAssignedRole() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, "create-reports");
            grantClientRole(user, client, "create-reports");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.SMALL));
                assertThat(risk.getReason().orElse(""), containsString("create-reports"));
            });
        });
    }

    @Test
    void evaluate_usesPrefixScoreForQueryRole() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, "query-reports");
            grantClientRole(user, client, "query-reports");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.NONE));
                assertThat(risk.getReason().orElse(""), containsString("query-reports"));
            });
        });
    }

    @Test
    void evaluate_usesPrefixScoreForViewRole() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, "view-reports");
            grantClientRole(user, client, "view-reports");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.NONE));
                assertThat(risk.getReason().orElse(""), containsString("view-reports"));
            });
        });
    }

    @Test
    void evaluate_usesSensitiveRoleScoreForImpersonation() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, AdminRoles.IMPERSONATION);
            grantClientRole(user, client, AdminRoles.IMPERSONATION);

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.MEDIUM));
                assertThat(risk.getReason().orElse(""), containsString(AdminRoles.IMPERSONATION));
            });
        });
    }

    @Test
    void evaluate_fallsBackToPrefixWhenAttributeInvalid() {
        withRoleFixture((session, realm, client, user) -> {
            requireClientRole(client, "manage-reports");
            setRoleScoreRaw(client, "manage-reports", "NOT_A_SCORE");
            grantClientRole(user, client, "manage-reports");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.MEDIUM));
                assertThat(risk.getReason().orElse(""), containsString("manage-reports"));
            });
        });
    }

    @Test
    void evaluate_keepsNegativeHighOfTheOnlyAssignedRole() {
        withRoleFixture((session, realm, client, user) -> {
            setRoleScore(client, "admin", Risk.Score.NEGATIVE_HIGH);
            grantClientRole(user, client, "admin");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.NEGATIVE_HIGH));
            });
        });
    }

    @Test
    void evaluate_parsesLowercaseAttributeScore() {
        withRoleFixture((session, realm, client, user) -> {
            setRoleScoreRaw(client, "admin", "negative_low");
            grantClientRole(user, client, "admin");

            withAuthSession(session, realm, client, () -> {
                Risk risk = new ClientRoleRiskEvaluator(session).evaluate(realm, user);
                assertThat(risk.getScore(), is(Risk.Score.NEGATIVE_LOW));
            });
        });
    }

    private void withRoleFixture(RoleFixtureBody body) {
        runOnServer.run(session -> {
            RealmModel realm = session.realms().getRealmByName("adaptive");
            ClientModel client = createTestClient(realm);
            UserModel user = requireUser(session, realm);
            try {
                body.accept(session, realm, client, user);
            } finally {
                // also drops the client's roles and their user mappings
                realm.removeClient(client.getId());
            }
        });
    }

    @FunctionalInterface
    private interface RoleFixtureBody extends Serializable {
        void accept(KeycloakSession session, RealmModel realm, ClientModel client, UserModel user);
    }

    private static ClientModel createTestClient(RealmModel realm) {
        ClientModel client = realm.addClient(TEST_CLIENT_ID);
        client.addRole("admin");
        client.addRole("viewer");
        return client;
    }

    private static RoleModel requireClientRole(ClientModel client, String roleName) {
        RoleModel role = client.getRole(roleName);
        if (role == null) {
            role = client.addRole(roleName);
        }
        return role;
    }

    private static UserModel requireUser(KeycloakSession session, RealmModel realm) {
        UserModel user = session.users().getUserByUsername(realm, "user");
        assertThat("Expected test user in adaptive realm", user != null, is(true));
        return user;
    }

    private static void grantClientRole(UserModel user, ClientModel client, String roleName) {
        user.grantRole(requireClientRole(client, roleName));
    }

    private static void withAuthSession(
            KeycloakSession session, RealmModel realm, ClientModel client, Runnable action) {
        RootAuthenticationSessionModel root = session.authenticationSessions().createRootAuthenticationSession(realm);
        try {
            AuthenticationSessionModel authSession = root.createAuthenticationSession(client);
            session.getContext().setRealm(realm);
            session.getContext().setAuthenticationSession(authSession);
            action.run();
        } finally {
            session.authenticationSessions().removeRootAuthenticationSession(realm, root);
        }
    }

    private static void setRoleScore(ClientModel client, String roleName, Risk.Score score) {
        setRoleScoreRaw(client, roleName, score.name());
    }

    private static void setRoleScoreRaw(ClientModel client, String roleName, String scoreRaw) {
        requireClientRole(client, roleName).setSingleAttribute(
                ClientRoleRiskEvaluator.RISK_SCORE_ATTRIBUTE, scoreRaw);
    }

    public static class Config implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder builder) {
            builder.log().categoryLevel("io.github.mabartos", "debug");
            return builder.dependency("io.github.mabartos", "keycloak-adaptive-authn")
                    .option("features", "declarative-ui");
        }
    }
}
