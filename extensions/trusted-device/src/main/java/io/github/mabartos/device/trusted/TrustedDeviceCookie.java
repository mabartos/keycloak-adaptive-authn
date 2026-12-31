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

import jakarta.ws.rs.core.NewCookie;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.services.resources.RealmsResource;

/** The cookie of the current request: only meaningful inside an authentication flow. */
final class TrustedDeviceCookie {

    private TrustedDeviceCookie() {
    }

    static boolean isTrusted(KeycloakSession session, UserModel user) {
        var cookie = session.getContext().getHttpRequest().getHttpHeaders().getCookies()
                .get(TrustedDevices.cookieName(user));
        return cookie != null && TrustedDevices.find(user, cookie.getValue()).isPresent();
    }

    static void write(KeycloakSession session, RealmModel realm, UserModel user, String secret, int maxAgeSeconds) {
        var uri = session.getContext().getUri();
        session.getContext().getHttpResponse().setCookieIfAbsent(new NewCookie.Builder(TrustedDevices.cookieName(user))
                .value(secret)
                .path(RealmsResource.realmBaseUrl(uri).build(realm.getName()).getRawPath() + "/")
                .maxAge(maxAgeSeconds)
                .httpOnly(true)
                .secure("https".equalsIgnoreCase(uri.getBaseUri().getScheme()))
                .sameSite(NewCookie.SameSite.LAX)
                .build());
    }
}
