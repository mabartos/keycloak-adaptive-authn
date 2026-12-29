package io.github.mabartos.engine.remote;

import io.github.mabartos.spi.remote.RemoteCallExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemoteCallExecutorTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final ExecutorService workers = Executors.newSingleThreadExecutor();
    private final List<RemoteCallExecutor> executors = List.of(
            new VirtualThreadRemoteCallExecutor(), new MutinyRemoteCallExecutor(workers));

    @AfterEach
    void cleanup() {
        workers.shutdownNow();
    }

    @Test
    void executesOnAnotherThread() throws Exception {
        for (var executor : executors) {
            var worker = executor.execute(Thread::currentThread, TIMEOUT).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertNotSame(Thread.currentThread(), worker);
            if (executor instanceof VirtualThreadRemoteCallExecutor) {
                assertTrue(worker.isVirtual());
            }
        }
    }

    @Test
    void propagatesCallFailure() {
        for (var executor : executors) {
            var failure = new IOException("Unavailable");
            var result = executor.execute(() -> {
                throw failure;
            }, TIMEOUT).toCompletableFuture();
            var exception = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
            assertSame(failure, exception.getCause());
        }
    }

    @Test
    void timesOutBlockedCalls() {
        for (var executor : executors) {
            var result = executor.execute(() -> new CountDownLatch(1).await(10, TimeUnit.SECONDS),
                    Duration.ofMillis(100)).toCompletableFuture();
            var exception = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
            assertInstanceOf(TimeoutException.class, exception.getCause());
        }
    }

    @Test
    void rejectsNonPositiveTimeout() {
        for (var executor : executors) {
            assertThrows(IllegalArgumentException.class, () -> executor.execute(() -> true, Duration.ZERO));
        }
    }
}
