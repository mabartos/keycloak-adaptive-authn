/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.mabartos;

import io.github.mabartos.device.trusted.TrustedDeviceRiskEvaluator;
import io.github.mabartos.device.trusted.TrustedDevices;
import org.junit.jupiter.api.Test;
import org.keycloak.common.util.Time;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.testframework.annotations.InjectRealm;
import org.keycloak.testframework.annotations.KeycloakIntegrationTest;
import org.keycloak.testframework.injection.LifeCycle;
import org.keycloak.testframework.realm.ManagedRealm;
import org.keycloak.testframework.remote.runonserver.InjectRunOnServer;
import org.keycloak.testframework.remote.runonserver.RunOnServerClient;
import org.keycloak.testframework.server.KeycloakServerConfig;
import org.keycloak.testframework.server.KeycloakServerConfigBuilder;

import static io.github.mabartos.spi.level.Risk.Score.MEDIUM;
import static io.github.mabartos.spi.level.Risk.Score.VERY_SMALL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KeycloakIntegrationTest(config = TrustedDeviceTest.Config.class)
class TrustedDeviceTest {

    @InjectRealm(config = AdaptiveRealmConfig.class, ref = "adaptive", lifecycle = LifeCycle.METHOD)
    ManagedRealm adaptiveRealm;

    @InjectRunOnServer
    RunOnServerClient runOnServer;

    @Test
    void recognizesOnlyTheSecretOfTheTrustedDevice() {
        runOnServer.run(session -> {
            var realm = realm(session);
            var user = user(session, realm);
            var secret = TrustedDevices.trust(realm, user, "Laptop", 60);

            assertEquals("Laptop", TrustedDevices.find(user, secret).orElseThrow().getUserLabel());
            assertTrue(TrustedDevices.find(user, secret + "x").isEmpty());
            assertTrue(TrustedDevices.find(user, null).isEmpty());
            assertFalse(TrustedDevices.find(user, secret).orElseThrow().getSecretData().contains(secret));
        });
    }

    @Test
    void namesAreUniquePerUser() {
        runOnServer.run(session -> {
            var realm = realm(session);
            var user = user(session, realm);
            TrustedDevices.trust(realm, user, "Laptop", 60);

            assertTrue(TrustedDevices.isNameTaken(user, "laptop"));
            assertEquals("Laptop (2)", TrustedDevices.freeName(user, "Laptop"));
            assertFalse(TrustedDevices.isValidName("  "));
            assertFalse(TrustedDevices.isValidName("a".repeat(256)));
        });
    }

    @Test
    void expiredAndRemovedDevicesAreNotRecognized() {
        runOnServer.run(session -> {
            var realm = realm(session);
            var user = user(session, realm);
            var secret = TrustedDevices.trust(realm, user, "Laptop", 60);
            var phone = TrustedDevices.trust(realm, user, "Phone", 3600);

            var id = TrustedDevices.find(user, phone).orElseThrow().getId();
            user.credentialManager().removeStoredCredentialById(id);
            assertTrue(TrustedDevices.find(user, phone).isEmpty());

            Time.setOffset(120);
            try {
                assertTrue(TrustedDevices.find(user, secret).isEmpty());
                assertFalse(TrustedDevices.isNameTaken(user, "Laptop"));
                TrustedDevices.trust(realm, user, "Laptop", 60);
                assertEquals(1, user.credentialManager()
                        .getStoredCredentialsByTypeStream(TrustedDevices.CREDENTIAL_TYPE).count());
            } finally {
                Time.setOffset(0);
            }
        });
    }

    @Test
    void scoresAUserWithoutTheCookie() {
        runOnServer.run(session -> {
            var realm = realm(session);
            var user = user(session, realm);
            var evaluator = new TrustedDeviceRiskEvaluator(session);

            assertEquals(VERY_SMALL, evaluator.evaluate(realm, user).getScore());
            TrustedDevices.trust(realm, user, "Laptop", 60);
            assertEquals(MEDIUM, evaluator.evaluate(realm, user).getScore());
        });
    }

    private static RealmModel realm(KeycloakSession session) {
        var realm = session.getContext().getRealm();
        return realm != null ? realm : session.realms().getRealmByName("adaptive");
    }

    private static UserModel user(KeycloakSession session, RealmModel realm) {
        session.getContext().setRealm(realm);
        return session.users().addUser(realm, "trusted-" + java.util.UUID.randomUUID());
    }

    public static class Config implements KeycloakServerConfig {
        @Override
        public KeycloakServerConfigBuilder configure(KeycloakServerConfigBuilder builder) {
            return builder.dependency("io.github.mabartos", "keycloak-adaptive-authn")
                    .dependency("io.github.mabartos", "keycloak-adaptive-ext-trusted-device");
        }
    }
}
