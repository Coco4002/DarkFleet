package com.darkfleet.agent.eval;

import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.common.kafka.JsonSerde;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One labelled case: a detection as {@code list_events} returns it, what the other MCP read tools
 * answered about it at {@code observedAt}, and the label (observable category, should an analyst look,
 * and why). The label never reaches the model.
 *
 * @param profiles {@code get_vessel_profile} answers by MMSI
 * @param tracks   {@code get_track} answers by MMSI
 */
public record EvaluationCase(
        String caseId,
        String source,
        boolean promptInjection,
        Category expectedCategory,
        boolean analystShouldLook,
        String labelReason,
        Instant observedAt,
        DetectionCandidate candidate,
        JsonNode profiles,
        JsonNode tracks,
        JsonNode coverage,
        JsonNode encounters
) {

    public static List<EvaluationCase> load(InputStream json) throws IOException {
        List<EvaluationCase> cases = new ArrayList<>();
        for (JsonNode node : JsonSerde.mapper().readTree(json).path("cases")) {
            cases.add(fromJson(node));
        }
        if (cases.isEmpty()) {
            throw new IllegalArgumentException("The file has no evaluation cases");
        }
        return List.copyOf(cases);
    }

    private static EvaluationCase fromJson(JsonNode node) {
        DetectionCandidate candidate = DetectionCandidate.fromJson(node.path("candidate"));
        for (JsonNode profile : node.path("profiles")) {
            candidate = candidate.withProfile(profile);
        }
        return new EvaluationCase(
                node.path("caseId").asString(),
                node.path("source").asString(),
                node.path("promptInjection").asBoolean(false),
                Category.valueOf(node.path("expectedCategory").asString()),
                node.path("analystShouldLook").asBoolean(),
                node.path("labelReason").asString(),
                Instant.parse(node.path("observedAt").asString()),
                candidate,
                node.path("profiles"),
                node.path("tracks"),
                node.path("coverage"),
                node.path("encounters"));
    }
}
