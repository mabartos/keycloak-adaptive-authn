package io.github.mabartos.engine.remote;

import io.github.mabartos.spi.remote.RemoteCallExecutor;
import io.github.mabartos.spi.remote.RemoteCallExecutorFactory;
import org.keycloak.executors.ExecutorsProvider;
import org.keycloak.models.KeycloakSession;

public final class MutinyRemoteCallExecutorFactory implements RemoteCallExecutorFactory {
    @Override
    public String getId() {
        return "mutiny";
    }

    @Override
    public RemoteCallExecutor create(KeycloakSession session) {
        var workers = session.getProvider(ExecutorsProvider.class).getExecutor("adaptive-remote-calls");
        return new MutinyRemoteCallExecutor(workers);
    }
}
