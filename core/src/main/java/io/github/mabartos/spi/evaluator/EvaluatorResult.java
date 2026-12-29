package io.github.mabartos.spi.evaluator;

import io.github.mabartos.spi.level.Risk;

import java.time.Duration;

/**
 * Snapshot of one evaluator's result, including the total duration of its attempts.
 * The evaluator ID is the registered Keycloak provider ID.
 */
public record EvaluatorResult(String evaluatorId, Risk risk, double trust, Duration duration) {
}
