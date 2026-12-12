package com.darkfleet.intelligence;

import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.intelligence.ingest.TrackPartitions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The read API over seeded data: access rules, search, profile, track, detections, coverage. */
class ReadApiTest extends IntegrationTest {

    private static final String MMSI = "273000001";
    private static final String OTHER = "273000002";
    private static final String IMO = "9700001";
    private static final String CELL = "8611aa7a7ffffff";

    @Autowired
    private TrackPartitions partitions;

    @BeforeEach
    void seed() {
        Seed seed = new Seed(jdbc, partitions);
        seed.vessel(MMSI, IMO, "VOLGA STAR");
        seed.identity(MMSI, IMO, "VOLGA STAR", "2026-11-10T00:00:00Z", "2026-11-12T09:00:00Z");
        seed.identity(MMSI, IMO, "VOLGA", "2026-11-01T00:00:00Z", "2026-11-05T00:00:00Z");
        seed.identity(OTHER, IMO, "VOLGA STAR", "2026-11-11T00:00:00Z", "2026-11-11T06:00:00Z");
        seed.trackPoints(MMSI, CELL, Instant.parse("2026-11-12T10:00:00Z"), Instant.parse("2026-11-12T10:02:00Z"),
                Instant.parse("2026-11-12T10:10:00Z"), Instant.parse("2026-11-12T10:20:00Z"),
                Instant.parse("2026-11-12T10:30:00Z"));
        seed.keptTrackPoint(MMSI, Instant.parse("2026-10-20T00:00:00Z"));
        seed.detection("read:gap", "UNEXPLAINED_GAP", "OPEN", MMSI, null, "2026-11-12T11:00:00Z", null, 59.5, 24.0, CELL);
        seed.detection("read:encounter", "POTENTIAL_ENCOUNTER", "CLOSED", MMSI, OTHER, "2026-11-12T06:00:00Z",
                "2026-11-12T09:00:00Z", 59.6, 24.2, CELL);
        seed.detection("read:identity", "IDENTITY_INCONSISTENCY", "OPEN", MMSI, OTHER, "2026-11-11T06:00:00Z", null,
                null, null, null);
        seed.coverage(CELL, "2026-11-12T10:00:00Z");
        jdbc.update("""
                INSERT INTO sanction (id, name, imo, topics, url, import_id)
                VALUES ('read-test-listing', 'VOLGA STAR', ?, '{sanction}', 'https://example.org/x', 0)
                ON CONFLICT DO NOTHING""", IMO);
    }

    @Test
    void everyEndpointNeedsAValidKey() throws Exception {
        mvc.perform(get(null, "/api/v1/vessels")).andExpect(status().isUnauthorized());
        mvc.perform(get("wrong-key", "/api/v1/vessels")).andExpect(status().isUnauthorized());
        mvc.perform(get(SERVICE_KEY, "/api/v1/vessels")).andExpect(status().isOk());
        mvc.perform(get(null, "/actuator/health")).andExpect(status().isOk());
        // the API description is public and spells out the three proposal payloads
        mvc.perform(get(null, "/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.ProposalRequest.properties.payload.oneOf.length()").value(3))
                .andExpect(jsonPath("$.components.schemas.RuleChangePayload.properties.gapMinutes").exists())
                // free-form JSON is any value (case evidence holds arrays), not Jackson's JsonNode getters
                .andExpect(jsonPath("$.components.schemas.JsonNode").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.EvidenceItem.properties.data.type", hasItem("array")));
    }

    @Test
    void servicesReadButDontWatchTheAnalystStreamAndOnlyAdminsSeeTheAuditLog() throws Exception {
        mvc.perform(get(SERVICE_KEY, "/api/v1/events")).andExpect(status().isForbidden());
        mvc.perform(get(ANALYST_KEY, "/api/v1/audit")).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN_KEY, "/api/v1/audit")).andExpect(status().isOk());
        mvc.perform(get(ANALYST_KEY, "/api/v1/events")).andExpect(request().asyncStarted());
    }

    @Test
    void gatewayKeyReadsOnlyTracksAndCoverage() throws Exception {
        mvc.perform(get(GATEWAY_KEY, "/api/v1/vessels/{mmsi}/track?from=2026-11-12T10:00:00Z&to=2026-11-12T11:00:00Z", MMSI))
                .andExpect(status().isOk());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/vessels/tracks?hour=2026-11-12T10:20:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hourStart").value("2026-11-12T10:00:00Z"))
                .andExpect(jsonPath("$.hourEnd").value("2026-11-12T11:00:00Z"))
                // 10:00 and 10:02 fall in the same 5-minute bucket; only the first is returned
                .andExpect(jsonPath("$.vessels[0].mmsi").value(MMSI))
                .andExpect(jsonPath("$.vessels[0].name").value("VOLGA STAR"))
                .andExpect(jsonPath("$.vessels[0].points[*].time",
                        contains("2026-11-12T10:00:00Z", "2026-11-12T10:10:00Z", "2026-11-12T10:20:00Z", "2026-11-12T10:30:00Z")));
        // points kept around a detection (2026-10-20, its day dropped) never reach the public slider or public ship track
        mvc.perform(get(GATEWAY_KEY, "/api/v1/vessels/tracks?hour=2026-10-20T00:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vessels").isEmpty());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/vessels/{mmsi}/track?from=2026-10-19T12:00:00Z&to=2026-10-20T12:00:00Z", MMSI))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/coverage?hour=2026-11-12T10:20:00Z"))
                .andExpect(status().isOk());

        // analyst-only and proposal endpoints are forbidden to the public gateway key
        mvc.perform(get(GATEWAY_KEY, "/api/v1/vessels")).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/vessels/{mmsi}", MMSI)).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/detections")).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/cases")).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/proposals")).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/watchlist")).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/events")).andExpect(status().isForbidden());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/briefs")).andExpect(status().isForbidden());
        mvc.perform(post(GATEWAY_KEY, "/api/v1/briefs", java.util.Map.of())).andExpect(status().isForbidden());
        mvc.perform(post(GATEWAY_KEY, "/api/v1/assessments", java.util.Map.of())).andExpect(status().isForbidden());
    }

    @Test
    void searchFindsByNameImoAndMmsiPrefix() throws Exception {
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels?q=volga"))
                .andExpect(jsonPath("$.items[*].mmsi", hasItem(MMSI)));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels?q=IMO" + IMO))
                .andExpect(jsonPath("$.items[*].mmsi", contains(MMSI)));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels?q=2730000"))
                .andExpect(jsonPath("$.items[*].mmsi", hasItem(MMSI)));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels?q=volga&sanctioned=true"))
                .andExpect(jsonPath("$.items[?(@.mmsi == '" + MMSI + "')].sanctioned", contains(true)));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels?q=100%25_"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels?size=0")).andExpect(status().isBadRequest());
    }

    @Test
    void profileBringsEverythingAboutTheVesselTogether() throws Exception {
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}", MMSI))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("VOLGA STAR"))
                .andExpect(jsonPath("$.lastPosition.time").value("2026-11-12T10:30:00Z"))
                .andExpect(jsonPath("$.identities[*].name", contains("VOLGA STAR", "VOLGA")))
                .andExpect(jsonPath("$.otherMmsisWithSameImo", contains(OTHER)))
                .andExpect(jsonPath("$.listings[*].id", hasItem("read-test-listing")))
                .andExpect(jsonPath("$.recentDetections[*].detectionId",
                        containsInAnyOrder("read:gap", "read:encounter", "read:identity")))
                .andExpect(jsonPath("$.recentDetections[?(@.detectionId == 'read:gap')].evidence.note", contains("seeded")));

        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}", "999999999")).andExpect(status().isNotFound());
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}", "12345")).andExpect(status().isBadRequest());
    }

    @Test
    void trackComesFromTheDailyPartitionsAndTheKeptPoints() throws Exception {
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}/track?from=2026-11-12T10:05:00Z&to=2026-11-12T10:30:00Z", MMSI))
                .andExpect(jsonPath("$[*].time", contains("2026-11-12T10:10:00Z", "2026-11-12T10:20:00Z")))
                .andExpect(jsonPath("$[0].latitude").value(59.5));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}/track?from=2026-10-19T12:00:00Z&to=2026-10-20T12:00:00Z", MMSI))
                .andExpect(jsonPath("$[*].time", contains("2026-10-20T00:00:00Z")));
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}/track?from=2026-11-10T00:00:00Z&to=2026-11-12T00:00:01Z", MMSI))
                .andExpect(status().isBadRequest());
        mvc.perform(get(ANALYST_KEY, "/api/v1/vessels/{mmsi}/track?from=not-a-time", MMSI))
                .andExpect(status().isBadRequest());
    }

    @Test
    void detectionsFilterByTypeVesselTimeAndArea() throws Exception {
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections?type=POTENTIAL_ENCOUNTER&mmsi=" + OTHER))
                .andExpect(jsonPath("$.items[*].detectionId", contains("read:encounter")));
        mvc.perform(get(ANALYST_KEY, "/api/v1/encounters?mmsi=" + MMSI))
                .andExpect(jsonPath("$.items[*].detectionId", contains("read:encounter")));
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections?mmsi=" + MMSI + "&bbox=23.9,59.4,24.1,59.55"))
                .andExpect(jsonPath("$.items[*].detectionId", contains("read:gap")));
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections?mmsi=" + MMSI
                        + "&from=2026-11-12T00:00:00Z&to=2026-11-13T00:00:00Z&status=OPEN"))
                .andExpect(jsonPath("$.items[*].detectionId", contains("read:gap")));
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections?mmsi=" + MMSI + "&size=1"))
                .andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.hasMore").value(true));

        mvc.perform(get(ANALYST_KEY, "/api/v1/detections?bbox=1,2,3")).andExpect(status().isBadRequest());
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections?type=GUILTY")).andExpect(status().isBadRequest());
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections/{id}", "read:gap"))
                .andExpect(jsonPath("$.detection.latitude").value(59.5))
                .andExpect(jsonPath("$.assessments").isArray());
        mvc.perform(get(ANALYST_KEY, "/api/v1/detections/{id}", "nope")).andExpect(status().isNotFound());
    }

    @Test
    void unhandledDetectionsExcludeAssessedCasedAndPendingOrApprovedCaseProposals() throws Exception {
        Seed seed = new Seed(jdbc, partitions);
        String unhandledMmsi = "273000099";
        seed.vessel(unhandledMmsi, "9700099", "UNHANDLED TEST");
        String dOpen = "unhandled:open";
        String dAssessed = "unhandled:assessed";
        String dPendingCase = "unhandled:pending-case";
        String dApprovedCase = "unhandled:approved-case";
        String dRejectedCase = "unhandled:rejected-case";
        String dWatchlist = "unhandled:watchlist";
        seed.detection(dOpen, "UNEXPLAINED_GAP", "OPEN", unhandledMmsi, null, "2026-11-12T12:00:00Z", null, 59.5, 24.0, CELL);
        seed.detection(dAssessed, "UNEXPLAINED_GAP", "OPEN", unhandledMmsi, null, "2026-11-12T12:01:00Z", null, 59.5, 24.0, CELL);
        seed.detection(dPendingCase, "UNEXPLAINED_GAP", "OPEN", unhandledMmsi, null, "2026-11-12T12:02:00Z", null, 59.5, 24.0, CELL);
        seed.detection(dApprovedCase, "UNEXPLAINED_GAP", "OPEN", unhandledMmsi, null, "2026-11-12T12:03:00Z", null, 59.5, 24.0, CELL);
        seed.detection(dRejectedCase, "UNEXPLAINED_GAP", "OPEN", unhandledMmsi, null, "2026-11-12T12:04:00Z", null, 59.5, 24.0, CELL);

        seed.detection(dWatchlist, "UNEXPLAINED_GAP", "OPEN", unhandledMmsi, null, "2026-11-12T12:05:00Z", null, 59.5, 24.0, CELL);

        // 0. A pending watchlist proposal that names dWatchlist in its evidence handles it
        mvc.perform(post(SERVICE_KEY, "/api/v1/proposals", java.util.Map.of(
                "type", "WATCHLIST_CHANGE",
                "payload", java.util.Map.of("action", "ADD", "mmsi", unhandledMmsi, "reason", "Repeated gaps"),
                "rationale", "Needs watching",
                "evidence", java.util.Map.of("detectionId", dWatchlist),
                "requestId", "unhandled-test-watchlist"))).andExpect(status().isCreated());

        // 1. Assessment handles dAssessed
        mvc.perform(post(SERVICE_KEY, "/api/v1/assessments", java.util.Map.of(
                "detectionId", dAssessed,
                "category", "RECEIVER_GAP",
                "rationale", "Thin coverage on one feed",
                "requestId", "unhandled-test-assess"))).andExpect(status().isCreated());

        // 2. Pending CASE proposal handles dPendingCase
        mvc.perform(post(SERVICE_KEY, "/api/v1/proposals", java.util.Map.of(
                "type", "CASE",
                "payload", java.util.Map.of("title", "Pending review", "mmsi", unhandledMmsi, "detectionIds", java.util.List.of(dPendingCase)),
                "rationale", "Needs analyst review",
                "evidence", java.util.Map.of(),
                "requestId", "unhandled-test-pending"))).andExpect(status().isCreated());

        // 3. Approved CASE proposal (which also creates a case) handles dApprovedCase
        String approvedId = JsonSerde.mapper().readTree(mvc.perform(post(SERVICE_KEY, "/api/v1/proposals", java.util.Map.of(
                "type", "CASE",
                "payload", java.util.Map.of("title", "Approved review", "mmsi", unhandledMmsi, "detectionIds", java.util.List.of(dApprovedCase)),
                "rationale", "Needs analyst review",
                "evidence", java.util.Map.of(),
                "requestId", "unhandled-test-approved"))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).path("id").asString();
        mvc.perform(post(ANALYST_KEY, "/api/v1/proposals/" + approvedId + "/approve",
                java.util.Map.of("note", "Opening case"))).andExpect(status().isOk());

        // 4. Rejected CASE proposal leaves dRejectedCase unhandled
        String rejectedId = JsonSerde.mapper().readTree(mvc.perform(post(SERVICE_KEY, "/api/v1/proposals", java.util.Map.of(
                "type", "CASE",
                "payload", java.util.Map.of("title", "Rejected review", "mmsi", unhandledMmsi, "detectionIds", java.util.List.of(dRejectedCase)),
                "rationale", "Needs analyst review",
                "evidence", java.util.Map.of(),
                "requestId", "unhandled-test-rejected"))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).path("id").asString();
        mvc.perform(post(ANALYST_KEY, "/api/v1/proposals/" + rejectedId + "/reject",
                java.util.Map.of("note", "Not enough evidence"))).andExpect(status().isOk());

        mvc.perform(get(SERVICE_KEY, "/api/v1/detections?mmsi=" + unhandledMmsi
                        + "&from=2026-11-12T12:00:00Z&to=2026-11-12T13:00:00Z&unhandled=true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].detectionId", containsInAnyOrder(dOpen, dRejectedCase)));

        // Without unhandled=true, all six are returned
        mvc.perform(get(SERVICE_KEY, "/api/v1/detections?mmsi=" + unhandledMmsi
                        + "&from=2026-11-12T12:00:00Z&to=2026-11-12T13:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(6)));
    }

    @Test
    void coverageForAnHour() throws Exception {
        mvc.perform(get(ANALYST_KEY, "/api/v1/coverage?hour=2026-11-12T10:20:00Z"))
                .andExpect(jsonPath("$[?(@.h3Cell == '" + CELL + "')].positionsBySource.DIGITRAFFIC", contains(340)));
        mvc.perform(get(ANALYST_KEY, "/api/v1/coverage?hour=2026-11-12T11:00:00Z"))
                .andExpect(jsonPath("$[*].h3Cell", not(hasItem(CELL))));
        // the newest published hour, whatever other tests seeded: one hour, at least as new as ours
        mvc.perform(get(GATEWAY_KEY, "/api/v1/coverage/latest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isNotEmpty())
                .andExpect(jsonPath("$[*].hourStart",
                        everyItem(greaterThanOrEqualTo("2026-11-12T10:00:00Z"))));
    }
}
