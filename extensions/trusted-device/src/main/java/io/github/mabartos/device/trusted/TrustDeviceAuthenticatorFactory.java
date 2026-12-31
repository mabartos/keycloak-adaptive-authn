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

import org.keycloak.Config;
import org.keycloak.authentication.Authenticator;
import org.keycloak.authentication.AuthenticatorFactory;
import org.keycloak.models.AuthenticationExecutionModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;

import java.util.List;

public class TrustDeviceAuthenticatorFactory implements AuthenticatorFactory {
    public static final String PROVIDER_ID = "adaptive-trust-device";

    @Override
    public Authenticator create(KeycloakSession session) {
        return new TrustDeviceAuthenticator();
    }

    @Override
    public String getId() {
        return PROVIDER_ID;
    }

    @Override
    public String getDisplayType() {
        return "Trust this device";
    }

    @Override
    public String getHelpText() {
        return "Asks the user whether to trust this browser. Place it after the second factor, in the same subflow.";
    }

    /** Also what makes the account console list the trusted devices. */
    @Override
    public String getReferenceCategory() {
        return TrustedDevices.CREDENTIAL_TYPE;
    }

    @Override
    public boolean isConfigurable() {
        return true;
    }

    @Override
    public List<ProviderConfigProperty> getConfigProperties() {
        return ProviderConfigurationBuilder.create()
                .property()
                .name(TrustDeviceAuthenticator.DAYS_CONFIG)
                .label("Trust duration (days)")
                .helpText("How long a device stays trusted, from 1 to " + TrustDeviceAuthenticator.MAX_DAYS
                        + ". Signing in again does not extend it.")
                .type(ProviderConfigProperty.STRING_TYPE)
                .defaultValue(String.valueOf(TrustDeviceAuthenticator.DEFAULT_DAYS))
                .add()
                .build();
    }

    @Override
    public AuthenticationExecutionModel.Requirement[] getRequirementChoices() {
        return new AuthenticationExecutionModel.Requirement[]{
                AuthenticationExecutionModel.Requirement.REQUIRED,
                AuthenticationExecutionModel.Requirement.DISABLED
        };
    }

    @Override
    public boolean isUserSetupAllowed() {
        return false;
    }

    @Override
    public void init(Config.Scope config) {
    }

    @Override
    public void postInit(KeycloakSessionFactory factory) {
    }

    @Override
    public void close() {
    }
}
