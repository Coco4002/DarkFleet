package com.darkfleet.agent.baseline;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Thresholds for the deterministic rules-only baseline classifier. All values come from
 * {@code application.yml} under {@code darkfleet.agent.baseline.*}; there are no hidden defaults in code.
 */
@ConfigurationProperties("darkfleet.agent.baseline")
public record BaselineProperties(
        int thinCoveragePositions,
        int portStoppedVessels,
        double consistentSpeedToleranceRatio,
        double erraticSpeedMaxKnots,
        long escalateGapMinutes,
        long escalateLoiteringMinutes,
        double significantDraughtChangeMeters,
        double highRiskConfidence,
        double standardConfidence
) {

    public BaselineProperties {
        requirePositive(thinCoveragePositions, "darkfleet.agent.baseline.thin-coverage-positions");
        requirePositive(portStoppedVessels, "darkfleet.agent.baseline.port-stopped-vessels");
        requireFinitePositive(consistentSpeedToleranceRatio, "darkfleet.agent.baseline.consistent-speed-tolerance-ratio");
        requireFinitePositive(erraticSpeedMaxKnots, "darkfleet.agent.baseline.erratic-speed-max-knots");
        requirePositive(escalateGapMinutes, "darkfleet.agent.baseline.escalate-gap-minutes");
        requirePositive(escalateLoiteringMinutes, "darkfleet.agent.baseline.escalate-loitering-minutes");
        requireFinitePositive(significantDraughtChangeMeters, "darkfleet.agent.baseline.significant-draught-change-meters");
        requireProbability(highRiskConfidence, "darkfleet.agent.baseline.high-risk-confidence");
        requireProbability(standardConfidence, "darkfleet.agent.baseline.standard-confidence");
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireFinitePositive(double value, String name) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(name + " must be finite and positive");
        }
    }

    private static void requireProbability(double value, String name) {
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException(name + " must be between 0 and 1");
        }
    }
}
