package com.darkfleet.agent;

import com.darkfleet.agent.model.InvestigationDecision;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InvestigationDecisionTest {

    @Test
    void parsesMarkdownFencedCaseProposalAndTruncatesLongTitle() {
        String longTitle = "Unexplained gap south of Kotka " + "x".repeat(220);
        String raw = """
                ```json
                {
                  "outcome": "PROPOSE_CASE",
                  "category": "DELIBERATE_SHUTDOWN",
                  "title": "%s",
                  "watchlistAction": null,
                  "watchlistReason": null,
                  "rationale": "Strong coverage in adjacent cells with no receiver outage.",
                  "confidence": 0.82,
                  "evidence": { "centerCellPositions": 412 }
                }
                ```
                """.formatted(longTitle);

        InvestigationDecision decision = InvestigationDecision.parse(raw);
        assertEquals(Outcome.PROPOSE_CASE, decision.outcome());
        assertEquals(Category.DELIBERATE_SHUTDOWN, decision.category());
        assertEquals(200, decision.title().length());
        assertEquals(0.82, decision.confidence());
        assertEquals(412, decision.evidence().get("centerCellPositions"));
    }

    @Test
    void rejectsNoActionAssessmentWithDeliberateShutdown() {
        String raw = """
                {
                  "outcome": "RECORD_ASSESSMENT",
                  "category": "DELIBERATE_SHUTDOWN",
                  "rationale": "Looks deliberate"
                }
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> InvestigationDecision.parse(raw));
        assertTrue(ex.getMessage().contains("RECORD_ASSESSMENT"));
    }

    @Test
    void rejectsMissingRequiredFieldsPerOutcome() {
        assertThrows(IllegalArgumentException.class, () -> InvestigationDecision.parse("""
                {
                  "outcome": "PROPOSE_CASE",
                  "category": "DELIBERATE_SHUTDOWN",
                  "rationale": "Missing title"
                }
                """));

        assertThrows(IllegalArgumentException.class, () -> InvestigationDecision.parse("""
                {
                  "outcome": "PROPOSE_WATCHLIST_CHANGE",
                  "category": "DELIBERATE_SHUTDOWN",
                  "watchlistAction": "INVALID",
                  "watchlistReason": "Repeat gaps",
                  "rationale": "Invalid action"
                }
                """));
    }

    @Test
    void keepsWithinVisLimitsAndAcceptsNullEvidenceValues() {
        InvestigationDecision decision = InvestigationDecision.parse("""
                {"outcome": "RECORD_ASSESSMENT", "category": "RECEIVER_GAP", "rationale": "%s",
                 "evidence": {"impliedSpeedKnots": null}}
                """.formatted("x".repeat(5000)));
        assertEquals(4000, decision.rationale().length());
        assertTrue(decision.evidence().containsKey("impliedSpeedKnots"));
    }
}
