package io.github.mabartos.level;

import io.github.mabartos.spi.level.ResultRisk;
import io.github.mabartos.spi.level.RiskLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.mabartos.level.RiskLevelCondition.selectFallback;
import static io.github.mabartos.spi.level.SimpleRiskLevels.HIGH;
import static io.github.mabartos.spi.level.SimpleRiskLevels.LOW;
import static io.github.mabartos.spi.level.SimpleRiskLevels.MEDIUM;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RiskLevelTimeoutTest {
    private final List<RiskLevel> levels = List.of(
            new RiskLevel(LOW, 0, 0.33),
            new RiskLevel(MEDIUM, 0.33, 0.66),
            new RiskLevel(HIGH, 0.66, 1));

    @Test
    void missingOrLowerScoresUseTheConfiguredFallback() {
        assertEquals(MEDIUM, selectFallback(levels, MEDIUM, ResultRisk.invalid()));
        assertEquals(MEDIUM, selectFallback(levels, MEDIUM, ResultRisk.of(0.1)));
        assertEquals(HIGH, selectFallback(levels, HIGH, ResultRisk.of(0.66)));
    }

    @Test
    void timeoutPreservesHigherRisk() {
        assertEquals(HIGH, selectFallback(levels, MEDIUM, ResultRisk.of(0.8)));
    }
}
