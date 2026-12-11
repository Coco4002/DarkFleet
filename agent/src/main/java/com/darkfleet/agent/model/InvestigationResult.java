package com.darkfleet.agent.model;

import com.darkfleet.common.model.DetectionType;

/**
 * Outcome of investigating one detection and recording its single MCP action.
 */
public record InvestigationResult(
        String detectionId,
        String mmsi,
        DetectionType type,
        InvestigationDecision.Outcome outcome,
        InvestigationDecision.Category category,
        String requestId,
        int toolCallsUsed,
        Double confidence,
        String title,
        String rationale,
        boolean fallback
) {
}
