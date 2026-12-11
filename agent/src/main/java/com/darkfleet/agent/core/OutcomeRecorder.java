package com.darkfleet.agent.core;

import com.darkfleet.agent.mcp.McpToolException;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.agent.model.InvestigationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(OutcomeRecorder.class);

    private final McpToolGateway gateway;

    public OutcomeRecorder(McpToolGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    public static String requestId(LocalDate runDate, String detectionId, Outcome outcome) {
        return runDate + "/" + detectionId + "/" + outcome.requestIdKind();
    }

    public InvestigationResult record(LocalDate runDate, DetectionCandidate candidate,
                                      DetectionInvestigator.Analysis analysis) {
        InvestigationDecision decision = analysis.decision();
        String reqId = requestId(runDate, candidate.detectionId(), decision.outcome());

        try {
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
                    analysis.fallback());
        } catch (McpToolException e) {
            if (decision.outcome() == Outcome.RECORD_ASSESSMENT || e.isTransientFailure()) {
                throw e;
            }
            // If VI refused a proposal (e.g. validation edge case), fall back to a recorded assessment
            // so the detection still ends in one explicit, idempotent outcome.
            log.warn("Proposal {} for {} was rejected by MCP ({}); recording INSUFFICIENT_EVIDENCE assessment instead",
                    decision.outcome(), candidate.detectionId(), e.getMessage());
            String fallbackReqId = requestId(runDate, candidate.detectionId(), Outcome.RECORD_ASSESSMENT);
            String fallbackRationale = "Proposed " + decision.outcome() + " was not accepted (" + e.getMessage()
                    + "). Original note: " + decision.rationale();
            gateway.recordAssessment(
                    candidate.detectionId(),
                    Category.INSUFFICIENT_EVIDENCE.name(),
                    fallbackRationale,
                    fallbackReqId);
            return new InvestigationResult(
                    candidate.detectionId(),
                    candidate.mmsi(),
                    candidate.type(),
                    Outcome.RECORD_ASSESSMENT,
                    Category.INSUFFICIENT_EVIDENCE,
                    fallbackReqId,
                    analysis.toolCallsUsed(),
                    null,
                    null,
                    fallbackRationale,
                    true);
        }
    }

    private static Map<String, Object> enrichedEvidence(DetectionCandidate candidate, InvestigationDecision decision) {
        Map<String, Object> merged = new LinkedHashMap<>(decision.evidence());
        merged.putIfAbsent("detectionId", candidate.detectionId());
        merged.putIfAbsent("detectionType", candidate.type().name());
        merged.putIfAbsent("category", decision.category().name());
        return merged;
    }
}
