package com.darkfleet.agent.baseline;

import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.common.model.DetectionStatus;
import com.darkfleet.common.model.DetectionType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RulesBaselineClassifierTest {

    private static final Instant NOW = Instant.parse("2026-12-11T06:00:00Z");
    private static final BaselineProperties PROPS = new BaselineProperties(
            100, 3, 0.35, 35.0, 180, 240, 0.4, 0.75, 0.60);

    private final RulesBaselineClassifier classifier = new RulesBaselineClassifier(PROPS);

    @Test
    void validatesBaselineProperties() {
        assertThrows(IllegalArgumentException.class, () ->
                new BaselineProperties(0, 3, 0.35, 35.0, 180, 240, 0.4, 0.75, 0.60));
        assertThrows(IllegalArgumentException.class, () ->
                new BaselineProperties(100, 3, 0.35, 35.0, 180, 240, 0.4, 1.5, 0.60));
    }

    @Test
    void thinCoverageOrSteadySpeedIsAReceiverGap() {
        DetectionCandidate thin = candidate(DetectionType.UNEXPLAINED_GAP, false,
                "{\"shipType\":70,\"durationMinutes\":90}");
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.RECEIVER_GAP, classifier.classify(thin, NOW, coverage(18, 0)));

        DetectionCandidate steady = candidate(DetectionType.UNEXPLAINED_GAP, false,
                "{\"shipType\":80,\"durationMinutes\":400,\"lastSpeedKnots\":11.0,\"impliedSpeedKnots\":10.5}");
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.RECEIVER_GAP, classifier.classify(steady, NOW, coverage(600, 0)));
    }

    @Test
    void aLongTankerGapInCoveredWatersIsNeverDismissed() {
        DetectionCandidate gap = candidate(DetectionType.UNEXPLAINED_GAP, false,
                "{\"shipType\":80,\"durationMinutes\":360,\"lastSpeedKnots\":11.0,\"impliedSpeedKnots\":2.0}");
        assertOutcome(Outcome.PROPOSE_CASE, Category.DELIBERATE_SHUTDOWN, classifier.classify(gap, NOW, coverage(600, 0)));
    }

    @Test
    void withoutCoverageAGapIsInsufficientEvidenceNotReceptionLoss() {
        DetectionCandidate gap = candidate(DetectionType.UNEXPLAINED_GAP, false,
                "{\"shipType\":80,\"durationMinutes\":360}");
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.INSUFFICIENT_EVIDENCE, classifier.classify(gap, NOW, null));
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.INSUFFICIENT_EVIDENCE,
                classifier.classify(gap, NOW, JsonSerde.mapper().readTree("{\"cells\":[]}")));
    }

    @Test
    void implausibleSpeedIsAnEquipmentFault() {
        DetectionCandidate jump = candidate(DetectionType.UNEXPLAINED_GAP, false,
                "{\"shipType\":80,\"durationMinutes\":75,\"lastSpeedKnots\":12.0,\"impliedSpeedKnots\":52.0}");
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.EQUIPMENT_FAULT, classifier.classify(jump, NOW, coverage(400, 0)));
    }

    @Test
    void loiteringInAnAnchorageIsNormalOperations() {
        DetectionCandidate loitering = candidate(DetectionType.LOITERING, false,
                "{\"shipType\":80,\"durationMinutes\":300}");
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.NORMAL_OPERATIONS,
                classifier.classify(loitering, NOW, coverage(400, 6)));
    }

    @Test
    void aListedVesselsGapAndADraughtChangeAreEscalated() {
        DetectionCandidate listed = candidate(DetectionType.UNEXPLAINED_GAP, true,
                "{\"shipType\":80,\"durationMinutes\":240}");
        assertOutcome(Outcome.PROPOSE_CASE, Category.DELIBERATE_SHUTDOWN, classifier.classify(listed, NOW, coverage(600, 0)));

        InvestigationDecision encounter = classifier.classify(candidate(DetectionType.POTENTIAL_ENCOUNTER, false,
                "{\"durationMinutes\":180,\"draughtChangeAMeters\":0.0,\"draughtChangeBMeters\":-1.2}"), NOW, coverage(350, 0));
        assertOutcome(Outcome.PROPOSE_CASE, Category.DELIBERATE_SHUTDOWN, encounter);
        assertEquals(-1.2, encounter.evidence().get("draughtChangeMeters"));
    }

    @Test
    void anEncounterWithAWatchlistedOtherVesselIsEscalatedEvenWithoutCoverage() {
        DetectionCandidate encounter = candidate(DetectionType.POTENTIAL_ENCOUNTER, false, "{\"shipType\":70}");
        assertOutcome(Outcome.RECORD_ASSESSMENT, Category.INSUFFICIENT_EVIDENCE, classifier.classify(encounter, NOW, null));
        DetectionCandidate flagged = encounter.withProfile(JsonSerde.mapper().readTree(
                "{\"mmsi\":\"999999999\",\"watchlist\":[{\"active\":true}]}"));
        assertOutcome(Outcome.PROPOSE_CASE, Category.DELIBERATE_SHUTDOWN, classifier.classify(flagged, NOW, null));
    }

    private static void assertOutcome(Outcome outcome, Category category, InvestigationDecision decision) {
        assertEquals(outcome, decision.outcome());
        assertEquals(category, decision.category());
    }

    private static JsonNode coverage(int positions, int stopped) {
        return JsonSerde.mapper().readTree(("{\"centerCell\":\"a\",\"cells\":[{\"h3Cell\":\"a\",\"windowPositionsBySource\":{\"AISSTREAM\":%d},"
                + "\"windowMaxStoppedVessels\":0},{\"h3Cell\":\"b\",\"windowMaxStoppedVessels\":%d}]}").formatted(positions, stopped));
    }

    private static DetectionCandidate candidate(DetectionType type, boolean flagged, String evidenceJson) {
        return new DetectionCandidate(
                "d-1", type, DetectionStatus.OPEN, "273000001", null,
                NOW.minusSeconds(3600), null, 59.5, 24.5, "8611aa7a7ffffff", 1,
                JsonSerde.mapper().readTree(evidenceJson), flagged, flagged, flagged);
    }
}
