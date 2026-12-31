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
package io.github.mabartos.device.trusted;

import org.keycloak.common.util.SecretGenerator;
import org.keycloak.common.util.Time;
import org.keycloak.credential.CredentialModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.util.JsonSerialization;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Trusted devices of a user. The browser keeps a random secret in a cookie, the server keeps its hash in a
 * credential, so deleting the credential revokes the device.
 */
public final class TrustedDevices {
    public static final String CREDENTIAL_TYPE = "adaptive-trusted-device";
    private static final String EXPIRES_AT = "expiresAt";
    private static final String HASH = "hash";
    private static final String COOKIE_PREFIX = "ADAPTIVE_TRUSTED_DEVICE_";
    private static final int MAX_NAME_LENGTH = 255;

    private TrustedDevices() {
    }

    /** One cookie per user, so that users sharing a browser do not overwrite each other. */
    public static String cookieName(UserModel user) {
        return COOKIE_PREFIX + hash(user.getId()).substring(0, 16);
    }

    /** The unexpired trusted device matching the cookie value, if any. */
    public static Optional<CredentialModel> find(UserModel user, String secret) {
        if (secret == null || secret.isEmpty()) {
            return Optional.empty();
        }
        byte[] expected = hash(secret).getBytes(StandardCharsets.UTF_8);
        return active(user).stream()
                .filter(device -> {
                    var stored = read(device.getSecretData(), HASH);
                    return stored != null
                            && MessageDigest.isEqual(expected, stored.toString().getBytes(StandardCharsets.UTF_8));
                })
                .findFirst();
    }

    public static List<CredentialModel> active(UserModel user) {
        return all(user).stream().filter(device -> expiresAt(device) > Time.currentTime()).toList();
    }

    /** Expiry in epoch seconds; 0 (expired) when it cannot be read. */
    public static long expiresAt(CredentialModel device) {
        return read(device.getCredentialData(), EXPIRES_AT) instanceof Number number ? number.longValue() : 0;
    }

    /** Whether another trusted device of the user already has this name. Keycloak requires unique names. */
    public static boolean isNameTaken(UserModel user, String name) {
        return active(user).stream().anyMatch(device -> name.equalsIgnoreCase(device.getUserLabel()));
    }

    /** {@code base}, or {@code base (2)}, {@code base (3)}... when already used. */
    public static String freeName(UserModel user, String base) {
        var name = base;
        for (int i = 2; isNameTaken(user, name); i++) {
            name = base + " (" + i + ")";
        }
        return name;
    }

    public static boolean isValidName(String name) {
        return name != null && !name.isBlank() && name.length() <= MAX_NAME_LENGTH;
    }

    /**
     * Stores a new trusted device and returns the secret to put in the cookie. The expiry is fixed here and never
     * extended. Expired devices are removed, which also frees their names.
     */
    public static String trust(RealmModel realm, UserModel user, String name, long lifetimeSeconds) {
        var credentials = user.credentialManager();
        all(user).stream()
                .filter(device -> expiresAt(device) <= Time.currentTime())
                .forEach(device -> credentials.removeStoredCredentialById(device.getId()));

        var secret = SecretGenerator.getInstance().randomString(43);
        var device = new CredentialModel();
        device.setType(CREDENTIAL_TYPE);
        device.setUserLabel(name);
        device.setCreatedDate(Time.currentTimeMillis());
        device.setSecretData(write(Map.of(HASH, hash(secret))));
        device.setCredentialData(write(Map.of(EXPIRES_AT, Time.currentTime() + lifetimeSeconds)));
        credentials.createStoredCredential(device);
        return secret;
    }

    private static List<CredentialModel> all(UserModel user) {
        return user.credentialManager().getStoredCredentialsByTypeStream(CREDENTIAL_TYPE).toList();
    }

    private static String hash(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object read(String json, String key) {
        if (json == null) {
            return null;
        }
        try {
            return JsonSerialization.readValue(json, Map.class).get(key);
        } catch (IOException e) {
            return null;
        }
    }

    private static String write(Map<String, ?> data) {
        try {
            return JsonSerialization.writeValueAsString(data);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
