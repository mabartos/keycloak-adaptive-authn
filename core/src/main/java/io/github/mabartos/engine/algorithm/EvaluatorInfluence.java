package io.github.mabartos.engine.algorithm;

import io.github.mabartos.spi.engine.StoredRiskProvider;
import io.github.mabartos.spi.evaluator.RiskEvaluator.EvaluationPhase;

import java.util.Arrays;

/** Scales positive evidence from a login evaluator during log-odds scoring. */
public enum EvaluatorInfluence {
    REDUCED(0.75),
    DEFAULT(1.0),
    INCREASED(1.25);

    private static final String PREFIX = "adaptive.influence.";
    private final double multiplier;

    EvaluatorInfluence(double multiplier) {
        this.multiplier = multiplier;
    }

    /** Resolves a configured level by name, falling back to {@link #DEFAULT}. */
    public static EvaluatorInfluence fromName(String value) {
        return Arrays.stream(values())
                .filter(level -> level.name().equalsIgnoreCase(value))
                .findFirst().orElse(DEFAULT);
    }

    /** Replaces any earlier adjustment for the evaluator in this login. */
    public void store(StoredRiskProvider storage, String evaluatorId) {
        storage.storeAdditionalData(PREFIX + evaluatorId, name());
    }

    static double adjust(StoredRiskProvider storage, EvaluationPhase phase, String evaluatorId, double evidence) {
        if (phase == EvaluationPhase.CONTINUOUS || evidence <= 0) {
            return evidence;
        }
        var influence = storage.getAdditionalData(PREFIX + evaluatorId)
                .map(EvaluatorInfluence::fromName).orElse(DEFAULT);
        return evidence * influence.multiplier;
    }
}
