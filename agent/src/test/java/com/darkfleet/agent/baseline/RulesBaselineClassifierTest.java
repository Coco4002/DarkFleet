package com.darkfleet.agent.baseline;

import com.darkfleet.agent.core.OutcomeRecorder;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.common.model.DetectionStatus;
import com.darkfleet.common.model.DetectionType;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void classifiesThinCoverageAndConsistentSpeedGapsAsReceiverGap() {
        DetectionCandidate candidate = candidate("gap-thin", DetectionType.UNEXPLAINED_GAP, false, false, false,
                """
                {"shipType":70,"durationMinutes":90,"lastSogKnots":11.0,"impliedSpeedKnots":10.5,"coveragePositions":18}
                """);
        InvestigationDecision decision = classifier.classify(candidate, NOW);
        assertEquals(Outcome.RECORD_ASSESSMENT, decision.outcome());
        assertEquals(Category.RECEIVER_GAP, decision.category());
    }

    @Test
    void classifiesImplausibleImpliedSpeedAsEquipmentFault() {
        DetectionCandidate candidate = candidate("gap-jump", DetectionType.UNEXPLAINED_GAP, false, false, false,
                """
                {"shipType":80,"durationMinutes":75,"lastSogKnots":12.0,"impliedSpeedKnots":52.0,"coveragePositions":400}
                """);
        InvestigationDecision decision = classifier.classify(candidate, NOW);
        assertEquals(Outcome.RECORD_ASSESSMENT, decision.outcome());
        assertEquals(Category.EQUIPMENT_FAULT, decision.category());
    }

    @Test
    void classifiesPortAnchorageLoiteringAsNormalOperations() {
        DetectionCandidate candidate = candidate("loiter-port", DetectionType.LOITERING, false, false, false,
                """
                {"shipType":80,"durationMinutes":300,"stoppedVessels":6}
                """);
        InvestigationDecision decision = classifier.classify(candidate, NOW);
        assertEquals(Outcome.RECORD_ASSESSMENT, decision.outcome());
        assertEquals(Category.NORMAL_OPERATIONS, decision.category());
    }

    @Test
    void escalatesSanctionedTankerGapInCoveredWaters() {
        DetectionCandidate candidate = candidate("gap-risk", DetectionType.UNEXPLAINED_GAP, true, true, true,
                """
                {"shipType":80,"durationMinutes":240,"coveragePositions":600}
                """);
        InvestigationDecision decision = classifier.classify(candidate, NOW);
        assertEquals(Outcome.PROPOSE_CASE, decision.outcome());
        assertEquals(Category.DELIBERATE_SHUTDOWN, decision.category());
    }

    @Test
    void escalatesOpenWaterEncounterWithDraughtChange() {
        DetectionCandidate candidate = candidate("enc-1", DetectionType.POTENTIAL_ENCOUNTER, false, false, false,
                """
                {"shipType":80,"durationMinutes":180,"draughtChangeMeters":1.2,"coveragePositions":350,"stoppedVessels":0}
                """);
        InvestigationDecision decision = classifier.classify(candidate, NOW);
        assertEquals(Outcome.PROPOSE_CASE, decision.outcome());
        assertEquals(Category.DELIBERATE_SHUTDOWN, decision.category());
    }

    @Test
    void overflowHandlerRecordsEveryRemainingCandidateWithDeterministicRequestIds() {
        List<Map<String, Object>> calls = new ArrayList<>();
        McpToolGateway stubGateway = new McpToolGateway() {
            @Override public List<McpSchema.Tool> listTools() { return List.of(); }
            @Override public boolean hasTool(String name) { return false; }
            @Override public boolean supportsUnhandledFilter() { return true; }
            @Override public JsonNode callTool(String name, Map<String, Object> arguments) {
                calls.add(Map.of("tool", name, "args", arguments));
                return JsonSerde.mapper().createObjectNode();
            }
        };
        OutcomeRecorder recorder = new OutcomeRecorder(stubGateway);
        BaselineOverflowHandler handler = new BaselineOverflowHandler(
                classifier, recorder, Clock.fixed(NOW, ZoneOffset.UTC));

        DetectionCandidate benign = candidate("ov-1", DetectionType.UNEXPLAINED_GAP, false, false, false,
                """
                {"shipType":70,"durationMinutes":80,"coveragePositions":12}
                """);
        DetectionCandidate risky = candidate("ov-2", DetectionType.UNEXPLAINED_GAP, true, true, true,
                """
                {"shipType":80,"durationMinutes":250,"coveragePositions":500}
                """);

        handler.handleOverflow(LocalDate.of(2026, 12, 11), List.of(benign, risky));

        assertEquals(2, calls.size());
        assertEquals("record_assessment", calls.get(0).get("tool"));
        @SuppressWarnings("unchecked")
        Map<String, Object> args0 = (Map<String, Object>) calls.get(0).get("args");
        assertEquals("2026-12-11/ov-1/assessment", args0.get("requestId"));

        assertEquals("propose_case", calls.get(1).get("tool"));
        @SuppressWarnings("unchecked")
        Map<String, Object> args1 = (Map<String, Object>) calls.get(1).get("args");
        assertEquals("2026-12-11/ov-2/case", args1.get("requestId"));
        assertTrue(args1.get("title").toString().contains("273000001"));
    }

    private static DetectionCandidate candidate(String id, DetectionType type, boolean sanctioned, boolean listed,
                                                boolean watchlisted, String evidenceJson) {
        return new DetectionCandidate(
                id, type, DetectionStatus.OPEN, "273000001", null,
                NOW.minusSeconds(3600), null, 59.5, 24.5, "8611aa7a7ffffff", 1,
                JsonSerde.mapper().readTree(evidenceJson), sanctioned, listed, watchlisted);
    }
}
