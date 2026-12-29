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
package io.github.mabartos.evaluator.location;

import io.github.mabartos.context.UserContexts;
import io.github.mabartos.context.location.LocationContext;
import io.github.mabartos.spi.level.Risk;
import io.github.mabartos.spi.evaluator.EvaluationPhase;
import io.github.mabartos.spi.evaluator.AbstractRiskEvaluator;

import static io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase.BEFORE_AUTHN;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.jboss.logging.Logger;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

import static io.github.mabartos.spi.level.Risk.Score.NONE;

/**
 * Dummy risk evaluator that initializes location data in the BEFORE_AUTHN phase.
 * This triggers location fetching and caching early in the authentication flow,
 * avoiding redundant API calls in later phases.
 */
@EvaluationPhase(BEFORE_AUTHN)
public class InitLocationRiskEvaluator extends AbstractRiskEvaluator {
    private static final Logger logger = Logger.getLogger(InitLocationRiskEvaluator.class);

    private final LocationContext locationContext;

    public InitLocationRiskEvaluator(KeycloakSession session) {
        this.locationContext = UserContexts.getContext(session, LocationContext.class);
    }

    @Override
    public boolean isRemote() {
        return true;
    }

    @Override
    public boolean allowRetries() {
        return false;
    }

    @Override
    public Risk evaluate(@Nonnull RealmModel realm, @Nullable UserModel knownUser) {
        // Trigger location data fetching and caching
        var location = locationContext.getData(realm).orElse(null);

        if (location == null) {
            logger.trace("Could not initialize location data");
            return Risk.invalid("Location data not available");
        }

        logger.tracef("Location data initialized: country=%s, city=%s",
                location.getCountry(), location.getCity());

        // Return no risk - this is just for initialization
        return Risk.of(NONE, "Location data initialized");
    }
}
