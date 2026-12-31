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

import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.keycloak.authentication.AuthenticationFlowContext;
import org.keycloak.authentication.Authenticator;
import org.keycloak.device.DeviceRepresentationProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.FormMessage;
import org.keycloak.theme.Theme;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.OptionalInt;
import java.util.Properties;

/**
 * Asks "Trust this device?" and lets the user name it. It trusts whoever reaches it: it must be placed after the
 * second factor, inside the same subflow.
 */
public class TrustDeviceAuthenticator implements Authenticator {
    private static final Logger logger = Logger.getLogger(TrustDeviceAuthenticator.class);

    static final String DAYS_CONFIG = "trust-duration-days";
    static final int DEFAULT_DAYS = 30;
    // Browsers cap cookie lifetimes at 400 days.
    static final int MAX_DAYS = 400;

    private static final String FORM = "adaptive-trust-device.ftl";
    private static final String NAME_FIELD = "deviceName";
    private static final String CHOICE_FIELD = "trust";

    @Override
    public void authenticate(AuthenticationFlowContext context) {
        var days = days(context);
        if (days.isEmpty() || isEnrolmentPending(context)
                || TrustedDeviceCookie.isTrusted(context.getSession(), context.getUser())) {
            context.success();
            return;
        }
        var name = TrustedDevices.freeName(context.getUser(), defaultName(context.getSession(), context.getRealm(), context.getUser()));
        context.challenge(form(context, name, days.getAsInt(), null));
    }

    @Override
    public void action(AuthenticationFlowContext context) {
        var days = days(context);
        var params = context.getHttpRequest().getDecodedFormParameters();
        var user = context.getUser();
        if (days.isEmpty() || isEnrolmentPending(context) || !"yes".equals(params.getFirst(CHOICE_FIELD))
                || TrustedDeviceCookie.isTrusted(context.getSession(), user)) {
            context.success();
            return;
        }

        var name = params.getFirst(NAME_FIELD) == null ? "" : params.getFirst(NAME_FIELD).trim();
        if (!TrustedDevices.isValidName(name)) {
            context.challenge(form(context, name, days.getAsInt(), "adaptiveTrustDeviceNameRequired"));
            return;
        }
        if (TrustedDevices.isNameTaken(user, name)) {
            context.challenge(form(context, name, days.getAsInt(), "adaptiveTrustDeviceNameTaken"));
            return;
        }

        var lifetime = (int) Duration.ofDays(days.getAsInt()).toSeconds();
        var secret = TrustedDevices.trust(context.getRealm(), user, name, lifetime);
        TrustedDeviceCookie.write(context.getSession(), context.getRealm(), user, secret, lifetime);
        context.success();
    }

    /**
     * A second factor that is not set up yet does not block the flow: Keycloak only adds a required action and goes
     * on. Trusting the device then would skip a second factor nobody has passed.
     */
    private static boolean isEnrolmentPending(AuthenticationFlowContext context) {
        return context.getUser().getRequiredActionsStream().findAny().isPresent()
                || !context.getAuthenticationSession().getRequiredActions().isEmpty();
    }

    private static Response form(AuthenticationFlowContext context, String name, int days, String error) {
        var form = context.form()
                .setAttribute(NAME_FIELD, name)
                .setAttribute("trustDays", days);
        if (error != null) {
            form.addError(new FormMessage(NAME_FIELD, error));
        }
        return form.createForm(FORM);
    }

    /** Empty on an invalid setting: no device gets trusted then. */
    private static OptionalInt days(AuthenticationFlowContext context) {
        var config = context.getAuthenticatorConfig();
        var value = config == null ? null : config.getConfig().get(DAYS_CONFIG);
        if (value == null || value.isBlank()) {
            return OptionalInt.of(DEFAULT_DAYS);
        }
        try {
            int days = Integer.parseInt(value.trim());
            if (days > 0 && days <= MAX_DAYS) {
                return OptionalInt.of(days);
            }
        } catch (NumberFormatException e) {
            logger.debug(e.getMessage());
        }
        logger.errorf("Invalid trust duration '%s' (expected 1 to %d days): no device is trusted", value, MAX_DAYS);
        return OptionalInt.empty();
    }

    /** For instance "Firefox on Linux", in the user's language and with the realm's overrides. */
    private static String defaultName(KeycloakSession session, RealmModel realm, UserModel user) {
        Properties messages;
        try {
            messages = session.theme().getTheme(Theme.Type.LOGIN)
                    .getEnhancedMessages(realm, session.getContext().resolveLocale(user));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var device = session.getProvider(DeviceRepresentationProvider.class).deviceRepresentation();
        if (device == null || device.getBrowser() == null) {
            return message(messages, "adaptiveTrustDeviceDefaultBrowser");
        }
        var browser = device.getBrowser().split("/")[0];
        return device.getOs() == null
                ? browser
                : message(messages, "adaptiveTrustDeviceDefaultName", browser, device.getOs());
    }

    private static String message(Properties messages, String key, Object... args) {
        return MessageFormat.format(messages.getProperty(key, key), args);
    }

    @Override
    public boolean requiresUser() {
        return true;
    }

    @Override
    public boolean configuredFor(KeycloakSession session, RealmModel realm, UserModel user) {
        return true;
    }

    @Override
    public void setRequiredActions(KeycloakSession session, RealmModel realm, UserModel user) {
    }

    @Override
    public void close() {
    }
}
