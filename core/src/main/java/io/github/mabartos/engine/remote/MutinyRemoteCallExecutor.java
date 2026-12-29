package io.github.mabartos.engine.remote;

import io.github.mabartos.spi.remote.RemoteCall;
import io.github.mabartos.spi.remote.RemoteCallExecutor;
import io.smallrye.mutiny.Uni;

import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;

record MutinyRemoteCallExecutor(ExecutorService workers) implements RemoteCallExecutor {
    @Override
    public <T> CompletionStage<T> execute(RemoteCall<T> call, Duration timeout) {
        if (!timeout.isPositive()) {
            throw new IllegalArgumentException("Remote call timeout must be positive");
        }
        return Uni.createFrom().<T>emitter(emitter -> {
            var task = new FutureTask<T>(call::execute) {
                @Override
                protected void done() {
                    switch (state()) {
                        case SUCCESS -> emitter.complete(resultNow());
                        case FAILED -> emitter.fail(exceptionNow());
                    }
                }
            };
            emitter.onTermination(() -> task.cancel(true));
            workers.execute(task);
        }).ifNoItem().after(timeout).failWith(() -> new TimeoutException("Remote call timed out"))
                .subscribeAsCompletionStage();
    }
}
