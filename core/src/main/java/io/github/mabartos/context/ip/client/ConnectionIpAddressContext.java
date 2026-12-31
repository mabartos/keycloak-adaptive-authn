/*
 * Copyright 2024 Red Hat, Inc. and/or its affiliates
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
package io.github.mabartos.context.ip.client;

import io.github.mabartos.context.ip.IPAddress;
import jakarta.annotation.Nonnull;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;

import java.util.Optional;

/**
 * Connection address, as resolved by Keycloak's proxy settings. Forwarding headers are never read here: any client can
 * set them.
 */
public class ConnectionIpAddressContext extends IpAddressContext {

    public ConnectionIpAddressContext(KeycloakSession session) {
        super(session);
    }

    @Override
    public Optional<IPAddress> initData(@Nonnull RealmModel realm) {
        return Optional.ofNullable(session.getContext())
                .map(KeycloakContext::getConnection)
                .map(connection -> IPAddress.parse(connection.getRemoteAddr()));
    }
}
