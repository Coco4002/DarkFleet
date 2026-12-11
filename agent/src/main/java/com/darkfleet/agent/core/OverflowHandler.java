package com.darkfleet.agent.core;

import com.darkfleet.agent.model.DetectionCandidate;

import java.time.LocalDate;
import java.util.List;

/**
 * Extension point for unhandled detections beyond the agent's daily Gemini budget.
 * By default logs the overflow count; the rules-only baseline classifier plugs in here when added.
 */
@FunctionalInterface
public interface OverflowHandler {

    void handleOverflow(LocalDate runDate, List<DetectionCandidate> remaining);
}
