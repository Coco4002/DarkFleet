package com.darkfleet.agent;

import com.darkfleet.agent.core.CandidateRanker;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.common.model.DetectionStatus;
import com.darkfleet.common.model.DetectionType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CandidateRankerTest {

    private static final Instant NOW = Instant.parse("2026-12-11T06:00:00Z");
    private final CandidateRanker ranker = new CandidateRanker();

    @Test
    void ranksEncountersAndIdentityFirstThenRiskTankerAndDuration() {
        DetectionCandidate shortCargoGap = candidate("gap-cargo-short", DetectionType.UNEXPLAINED_GAP,
                DetectionStatus.CLOSED, 70, 90, false, false, false);
        DetectionCandidate longTankerGap = candidate("gap-tanker-long", DetectionType.UNEXPLAINED_GAP,
                DetectionStatus.OPEN, 80, 360, false, false, false);
        DetectionCandidate shortTankerGap = candidate("gap-tanker-short", DetectionType.UNEXPLAINED_GAP,
                DetectionStatus.OPEN, 80, 120, false, false, false);
        DetectionCandidate sanctionedGap = candidate("gap-sanctioned", DetectionType.UNEXPLAINED_GAP,
                DetectionStatus.CLOSED, 70, 60, true, false, false);
        DetectionCandidate watchlistedGap = candidate("gap-watchlisted", DetectionType.UNEXPLAINED_GAP,
                DetectionStatus.CLOSED, 70, 60, false, false, true);
        DetectionCandidate encounter = candidate("enc-1", DetectionType.POTENTIAL_ENCOUNTER,
                DetectionStatus.OPEN, 80, 180, false, false, false);
        DetectionCandidate sanctionedIdentity = candidate("id-1", DetectionType.IDENTITY_INCONSISTENCY,
                DetectionStatus.OPEN, 80, 30, true, false, false);

        List<DetectionCandidate> ranked = ranker.rank(List.of(
                shortCargoGap,
                shortTankerGap,
                watchlistedGap,
                longTankerGap,
                encounter,
                sanctionedGap,
                sanctionedIdentity
        ), NOW);

        assertEquals(
                List.of(
                        "id-1",
                        "enc-1",
                        "gap-sanctioned",
                        "gap-watchlisted",
                        "gap-tanker-long",
                        "gap-tanker-short",
                        "gap-cargo-short"
                ),
                ranked.stream().map(DetectionCandidate::detectionId).toList());
    }

    private static DetectionCandidate candidate(String id, DetectionType type, DetectionStatus status,
                                                int shipType, long durationMinutes,
                                                boolean sanctioned, boolean listed, boolean watchlisted) {
        JsonNode evidence = JsonSerde.mapper().valueToTree(Map.of(
                "shipType", shipType,
                "durationMinutes", durationMinutes
        ));
        Instant startedAt = NOW.minusSeconds(durationMinutes * 60);
        Instant endedAt = status == DetectionStatus.CLOSED ? NOW : null;
        return new DetectionCandidate(
                id, type, status, "273274080", null, startedAt, endedAt,
                59.9, 25.1, "86089b277ffffff", 1, evidence, sanctioned, listed, watchlisted);
    }
}
