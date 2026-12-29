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
package io.github.mabartos.context.location;

import io.github.mabartos.context.DeviceContext;
import io.github.mabartos.spi.engine.StoredRiskProperties;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

import java.util.Optional;

/**
 * Context for obtaining location data
 */
public abstract class LocationContext extends DeviceContext<LocationData> {

    public LocationContext(KeycloakSession session) {
        super(session);
    }

    @Override
    public Optional<LocationData> getData(RealmModel realm, UserModel user) {
        if (isRemote() && !isInitialized()) {
            var auth = session.getContext().getAuthenticationSession();
            if (auth != null && Boolean.parseBoolean(auth.getAuthNote(StoredRiskProperties.TIMED_OUT))) {
                // USER_KNOWN must not start the timed-out lookup again.
                return Optional.empty();
            }
        }
        return super.getData(realm, user);
    }
}
