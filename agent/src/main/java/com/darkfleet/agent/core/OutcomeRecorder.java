package com.darkfleet.agent.core;

import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.agent.model.InvestigationResult;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Executes the single idempotent MCP write call for an investigated detection, using deterministic
 * request IDs ({@code <run date>/<detectionId>/<kind>}) so rerunning the same day creates no duplicates.
 */
@Component
public class OutcomeRecorder {

    private final McpToolGateway gateway;

    public OutcomeRecorder(McpToolGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    public static String requestId(LocalDate runDate, String detectionId, Outcome outcome) {
        return runDate + "/" + detectionId + "/" + outcome.requestIdKind();
    }

    /**
     * Any failure is left to the caller and nothing else is written: the write may have reached Vessel
     * Intelligence even if its answer was lost, so a different outcome could contradict it.
     */
    public InvestigationResult record(LocalDate runDate, DetectionCandidate candidate,
                                      DetectionInvestigator.Analysis analysis) {
        InvestigationDecision decision = analysis.decision();
        String reqId = requestId(runDate, candidate.detectionId(), decision.outcome());

        switch (decision.outcome()) {
            case PROPOSE_CASE -> gateway.proposeCase(
                    decision.title(),
                    candidate.mmsi(),
                    List.of(candidate.detectionId()),
                    decision.rationale(),
                    enrichedEvidence(candidate, decision),
                    decision.confidence(),
                    reqId);
            case PROPOSE_WATCHLIST_CHANGE -> gateway.proposeWatchlistChange(
                    decision.watchlistAction(),
                    candidate.mmsi(),
                    candidate.imoNumber(),
                    decision.watchlistReason(),
                    decision.rationale(),
                    enrichedEvidence(candidate, decision),
                    decision.confidence(),
                    reqId);
            case RECORD_ASSESSMENT -> gateway.recordAssessment(
                    candidate.detectionId(),
                    decision.category().name(),
                    decision.rationale(),
                    reqId);
        }
        return new InvestigationResult(
                candidate.detectionId(),
                candidate.mmsi(),
                candidate.type(),
                decision.outcome(),
                decision.category(),
                reqId,
                analysis.toolCallsUsed(),
                decision.confidence(),
                decision.title(),
                decision.rationale(),
                analysis.baseline());
    }

    private static Map<String, Object> enrichedEvidence(DetectionCandidate candidate, InvestigationDecision decision) {
        Map<String, Object> merged = new LinkedHashMap<>(decision.evidence());
        // Vessel Intelligence uses it to see that a watchlist proposal handled this detection
        merged.put("detectionId", candidate.detectionId());
        merged.putIfAbsent("detectionType", candidate.type().name());
        merged.putIfAbsent("category", decision.category().name());
        return merged;
    }
}
