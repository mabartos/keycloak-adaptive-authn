package io.github.mabartos.spi.remote;

/**
 * A detached I/O operation. Capture only immutable request data and a thread-safe client.
 * Never capture an evaluator, Keycloak session, provider, or model.
 */
@FunctionalInterface
public interface RemoteCall<T> {
    T execute() throws Exception;
}
