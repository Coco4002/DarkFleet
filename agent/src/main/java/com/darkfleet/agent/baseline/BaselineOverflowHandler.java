package com.darkfleet.agent.baseline;

import com.darkfleet.agent.core.DetectionInvestigator;
import com.darkfleet.agent.core.OutcomeRecorder;
import com.darkfleet.agent.core.OverflowHandler;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Handles detections that exceed the agent's daily Gemini budget by classifying them with the
 * deterministic {@link RulesBaselineClassifier} and recording each outcome idempotently via
 * {@link OutcomeRecorder}. Automatically replaces {@code AgentApplication}'s logging stub.
 */
@Component
public class BaselineOverflowHandler implements OverflowHandler {

    private static final Logger log = LoggerFactory.getLogger(BaselineOverflowHandler.class);

    private final RulesBaselineClassifier classifier;
    private final OutcomeRecorder outcomeRecorder;
    private final Clock clock;

    public BaselineOverflowHandler(RulesBaselineClassifier classifier, OutcomeRecorder outcomeRecorder, Clock clock) {
        this.classifier = Objects.requireNonNull(classifier, "classifier");
        this.outcomeRecorder = Objects.requireNonNull(outcomeRecorder, "outcomeRecorder");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void handleOverflow(LocalDate runDate, List<DetectionCandidate> remaining) {
        Objects.requireNonNull(runDate, "runDate");
        if (remaining == null || remaining.isEmpty()) {
            return;
        }
        int recorded = 0;
        int failed = 0;
        for (DetectionCandidate candidate : remaining) {
            try {
                InvestigationDecision decision = classifier.classify(candidate, clock.instant());
                outcomeRecorder.record(runDate, candidate, new DetectionInvestigator.Analysis(decision, 0, false));
                recorded++;
            } catch (RuntimeException e) {
                failed++;
                log.warn("Baseline overflow handling failed for {}: {}", candidate.detectionId(), e.getMessage());
            }
        }
        log.info("Baseline overflow handler processed {} detection(s) for {} ({} recorded, {} failed)",
                remaining.size(), runDate, recorded, failed);
    }
}
