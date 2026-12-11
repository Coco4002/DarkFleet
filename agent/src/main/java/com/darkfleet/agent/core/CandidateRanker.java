package com.darkfleet.agent.core;

import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.common.model.DetectionStatus;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * Ranks unhandled detections before slicing the daily Gemini budget:
 * <ol>
 *   <li>Encounters and identity inconsistencies always come first.</li>
 *   <li>Sanctioned, watchlisted, or otherwise listed vessels next.</li>
 *   <li>Tankers before cargo ships before other vessel types.</li>
 *   <li>Longest duration / gap first.</li>
 *   <li>Open detections before closed, then newest start time, then detectionId for determinism.</li>
 * </ol>
 */
@Component
public class CandidateRanker {

    public List<DetectionCandidate> rank(List<DetectionCandidate> candidates, Instant now) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Comparator<DetectionCandidate> comparator = Comparator
                .comparing(DetectionCandidate::isAlwaysInvestigated).reversed()
                .thenComparing(Comparator.comparingInt(CandidateRanker::riskTier).reversed())
                .thenComparing(Comparator.comparingInt(CandidateRanker::vesselTier).reversed())
                .thenComparing(Comparator.comparingLong((DetectionCandidate c) -> c.durationMinutes(now)).reversed())
                .thenComparing(c -> c.status() == DetectionStatus.OPEN ? 0 : 1)
                .thenComparing(DetectionCandidate::startedAt, Comparator.reverseOrder())
                .thenComparing(DetectionCandidate::detectionId);
        return candidates.stream().sorted(comparator).toList();
    }

    private static int riskTier(DetectionCandidate candidate) {
        if (candidate.sanctioned()) {
            return 3;
        }
        if (candidate.watchlisted()) {
            return 2;
        }
        if (candidate.listed()) {
            return 1;
        }
        return 0;
    }

    private static int vesselTier(DetectionCandidate candidate) {
        if (candidate.isTanker()) {
            return 2;
        }
        if (candidate.isCargo()) {
            return 1;
        }
        return 0;
    }
}
