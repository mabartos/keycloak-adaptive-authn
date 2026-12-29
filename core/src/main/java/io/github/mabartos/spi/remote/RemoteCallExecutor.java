package io.github.mabartos.spi.remote;

import org.keycloak.provider.Provider;

import java.time.Duration;
import java.util.concurrent.CompletionStage;

public interface RemoteCallExecutor extends Provider {

    /**
     * Submit one detached call with a positive timeout. Consume the result on the calling
     * thread before accessing Keycloak again. Cancellation and interruption are best effort.
     */
    <T> CompletionStage<T> execute(RemoteCall<T> call, Duration timeout);

    @Override
    default void close() {
    }
}
