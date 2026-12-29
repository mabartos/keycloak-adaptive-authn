package io.github.mabartos.engine.remote;

import io.github.mabartos.spi.remote.RemoteCallExecutor;
import io.github.mabartos.spi.remote.RemoteCallExecutorFactory;
import org.keycloak.models.KeycloakSession;

public final class VirtualThreadRemoteCallExecutorFactory implements RemoteCallExecutorFactory {
    private final RemoteCallExecutor executor = new VirtualThreadRemoteCallExecutor();

    @Override
    public String getId() {
        return "virtual-threads";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public RemoteCallExecutor create(KeycloakSession session) {
        return executor;
    }
}
