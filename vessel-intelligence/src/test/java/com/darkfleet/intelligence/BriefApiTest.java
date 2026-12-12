package com.darkfleet.intelligence;

import com.darkfleet.common.kafka.JsonSerde;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Daily briefs API: publish idempotently with SERVICE key, read with ANALYST/ADMIN keys. */
class BriefApiTest extends IntegrationTest {

    @Test
    void publishIsIdempotentAndReadableByDateAndList() throws Exception {
        Map<String, Object> body = Map.of(
                "briefDate", "2026-12-11",
                "summary", "Reviewed 12 detections in the Baltic; 2 queued for analyst review.",
                "highlights", List.of(Map.of(
                        "detectionId", "det-1",
                        "mmsi", "273000001",
                        "type", "UNEXPLAINED_GAP",
                        "outcome", "PROPOSE_CASE",
                        "title", "Unexplained gap south of Kotka")),
                "stats", Map.of("fetched", 15, "investigated", 12, "proposals", 2, "assessments", 10, "overflow", 3),
                "requestId", "2026-12-11/daily-brief"
        );

        String id = JsonSerde.mapper().readTree(mvc.perform(post(SERVICE_KEY, "/api/v1/briefs", body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.briefDate").value("2026-12-11"))
                .andExpect(jsonPath("$.summary").value("Reviewed 12 detections in the Baltic; 2 queued for analyst review."))
                .andExpect(jsonPath("$.highlights[0].detectionId").value("det-1"))
                .andExpect(jsonPath("$.stats.investigated").value(12))
                .andExpect(jsonPath("$.publishedBy").value("mcp"))
                .andReturn().getResponse().getContentAsString())
                .path("id").asString();

        // Retrying the same requestId returns 200 with the original brief
        mvc.perform(post(SERVICE_KEY, "/api/v1/briefs", body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));

        // Analysts and admins can read the list and by-date endpoint
        mvc.perform(get(ANALYST_KEY, "/api/v1/briefs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem(id)));

        mvc.perform(get(ADMIN_KEY, "/api/v1/briefs/2026-12-11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.stats.proposals").value(2));

        mvc.perform(get(ANALYST_KEY, "/api/v1/briefs/2020-01-01"))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsMissingFieldsOrWrongJsonShapes() throws Exception {
        mvc.perform(post(SERVICE_KEY, "/api/v1/briefs", Map.of(
                "briefDate", "2026-12-10",
                "summary", "   ",
                "requestId", "bad-1"))).andExpect(status().isBadRequest());

        mvc.perform(post(SERVICE_KEY, "/api/v1/briefs", Map.of(
                "briefDate", "2026-12-10",
                "summary", "Valid summary",
                "highlights", Map.of("not", "an-array"),
                "requestId", "bad-2"))).andExpect(status().isBadRequest());

        mvc.perform(post(SERVICE_KEY, "/api/v1/briefs", Map.of(
                "briefDate", "2026-12-10",
                "summary", "Valid summary",
                "stats", List.of("not-an-object"),
                "requestId", "bad-3"))).andExpect(status().isBadRequest());

        mvc.perform(get(null, "/api/v1/briefs")).andExpect(status().isUnauthorized());
        mvc.perform(get(GATEWAY_KEY, "/api/v1/briefs")).andExpect(status().isForbidden());
    }
}
