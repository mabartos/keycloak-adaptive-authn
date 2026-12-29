package io.github.mabartos.engine.remote;

import io.github.mabartos.spi.remote.RemoteCall;
import io.github.mabartos.spi.remote.RemoteCallExecutor;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

final class VirtualThreadRemoteCallExecutor implements RemoteCallExecutor {
    @Override
    public <T> CompletionStage<T> execute(RemoteCall<T> call, Duration timeout) {
        if (!timeout.isPositive()) {
            throw new IllegalArgumentException("Remote call timeout must be positive");
        }
        var result = new CompletableFuture<T>();
        var worker = Thread.ofVirtual().inheritInheritableThreadLocals(false).unstarted(() -> {
            if (result.isDone()) {
                return;
            }
            try {
                result.complete(call.execute());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        result.orTimeout(timeout.toNanos(), TimeUnit.NANOSECONDS).whenComplete((value, failure) -> {
            if (failure != null && Thread.currentThread() != worker) {
                worker.interrupt();
            }
        });
        worker.start();
        return result;
    }
}
