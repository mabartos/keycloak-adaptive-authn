package io.github.mabartos.engine.core;

import io.github.mabartos.engine.core.BackgroundRiskEvaluation.Attempt;
import io.github.mabartos.engine.core.BackgroundRiskEvaluation.Evidence;
import io.github.mabartos.engine.core.BackgroundRiskEvaluation.Input;
import io.github.mabartos.engine.core.BackgroundRiskEvaluation.Output;
import io.github.mabartos.spi.evaluator.EvaluatorResult;
import io.github.mabartos.spi.level.Risk;
import org.apache.http.client.config.RequestConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BackgroundRiskEvaluationTest {
    @Test
    void allLookupsShareFiveSecondsFromWorkerStart() {
        long start = 123;
        long deadline = start + Duration.ofSeconds(5).toNanos();
        assertEquals(5000, BackgroundRiskEvaluation.remainingMillis(start, start));
        assertEquals(1, BackgroundRiskEvaluation.remainingMillis(start, deadline - 1));
        assertEquals(0, BackgroundRiskEvaluation.remainingMillis(start, deadline));
        assertEquals(0, BackgroundRiskEvaluation.remainingMillis(start, deadline + 1));
    }

    @Test
    void capsHttpTimeoutsWithoutRelaxingStricterClientSettings() {
        var defaults = RequestConfig.custom().setConnectTimeout(100).setSocketTimeout(5000)
                .setConnectionRequestTimeout(0).setRedirectsEnabled(false).build();
        var limited = BackgroundHttpTimeout.limit(defaults, 250);
        assertEquals(100, limited.getConnectTimeout());
        assertEquals(250, limited.getSocketTimeout());
        assertEquals(250, limited.getConnectionRequestTimeout());
        assertFalse(limited.isRedirectsEnabled());
    }

    @Test
    void timeoutLeavesTheSharedClusterTaskRunning() throws TimeoutException {
        var completion = new CompletableFuture<Boolean>();
        assertThrows(TimeoutException.class, () -> BackgroundRiskEvaluation.await(completion, 1));
        assertFalse(completion.isDone());
        completion.complete(true);
        assertTrue(BackgroundRiskEvaluation.await(completion, 1));
    }

    @Test
    void rejectedAndFailedTasksStopTheLogin() throws TimeoutException {
        assertFalse(BackgroundRiskEvaluation.await(CompletableFuture.completedFuture(false), 1));
        assertFalse(BackgroundRiskEvaluation.await(CompletableFuture.failedFuture(new IOException()), 1));
    }

    @Test
    void malformedAuthenticationNotePreservesTheSerializationFailure() {
        var failure = assertThrows(IllegalStateException.class,
                () -> BackgroundRiskEvaluation.deserialize("{", Attempt.class));
        assertTrue(failure.getCause() instanceof IOException);
    }

    @Test
    void roundTripsTheAuthenticationNote() {
        var input = new Input("attempt", "realm", "client", "192.0.2.1", "browser", "os", "1", 1234);
        var result = new EvaluatorResult("check", Risk.invalid("unavailable"), 0.8, Duration.ofNanos(123));
        var attempt = new Attempt("root.tab.client", input, 500);
        var encoded = BackgroundRiskEvaluation.serialize(attempt);
        var restored = BackgroundRiskEvaluation.deserialize(encoded, Attempt.class);
        assertEquals(attempt, restored);
        var output = new Output(List.of(Evidence.from(result)), null, true, false);
        var decoded = BackgroundRiskEvaluation.deserialize(BackgroundRiskEvaluation.serialize(output), Output.class);
        assertEquals(output, decoded);
        var evidence = decoded.evidence().getFirst().restore();
        assertEquals(result.risk().getScore(), evidence.risk().getScore());
        assertEquals(result.risk().getReason(), evidence.risk().getReason());
        assertEquals(result.duration(), evidence.duration());
        assertEquals(result.trust(), evidence.trust());
        assertTrue(restored.input().expired());
    }
}
