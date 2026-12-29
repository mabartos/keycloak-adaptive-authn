package io.github.mabartos.context.ip.client;

import io.github.mabartos.context.ip.IPAddress;
import io.github.mabartos.context.DeviceContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

import java.util.Optional;

public abstract class IpAddressContext extends DeviceContext<IPAddress> {

    public IpAddressContext(KeycloakSession session) {
        super(session);
    }

    @Override
    public Optional<IPAddress> getData(RealmModel realm, UserModel user) {
        var captured = session.getAttribute(IpAddressContext.class.getName(), String.class);
        return captured == null ? super.getData(realm, user) : Optional.ofNullable(IPAddress.parse(captured));
    }
}
