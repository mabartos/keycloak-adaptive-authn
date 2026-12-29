package io.github.mabartos.spi.remote;

import org.keycloak.provider.Provider;
import org.keycloak.provider.ProviderFactory;
import org.keycloak.provider.Spi;

/**
 * Executes detached remote operations.
 */
public class RemoteCallExecutorSpi implements Spi {
    public static final String SPI_NAME = "remote-call-executor";

    @Override
    public boolean isInternal() {
        return false;
    }

    @Override
    public String getName() {
        return SPI_NAME;
    }

    @Override
    public Class<? extends Provider> getProviderClass() {
        return RemoteCallExecutor.class;
    }

    @Override
    public Class<? extends ProviderFactory> getProviderFactoryClass() {
        return RemoteCallExecutorFactory.class;
    }
}
