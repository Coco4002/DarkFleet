package com.darkfleet.agent.eval;

import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.common.kafka.JsonSerde;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One labeled evaluation case combining a detection candidate, its ground-truth observable category
 * and {@code analystShouldLook} label, and the read-only MCP fixture responses (profile, track,
 * coverage, encounters) that both the agent and rules baseline inspect.
 */
public record EvaluationCase(
        String caseId,
        String source,
        boolean promptInjection,
        Category expectedCategory,
        boolean analystShouldLook,
        String labelReason,
        DetectionCandidate candidate,
        JsonNode vesselProfile,
        JsonNode track,
        JsonNode coverage,
        JsonNode encounters
) {

    public static final String DEFAULT_RESOURCE = "/eval/evaluation-cases.json";

    public EvaluationCase {
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(expectedCategory, "expectedCategory");
        Objects.requireNonNull(labelReason, "labelReason");
        Objects.requireNonNull(candidate, "candidate");
    }

    /** Loads the bundled labeled evaluation dataset (constructed + realistic Baltic cases). */
    public static List<EvaluationCase> loadDefault() {
        return loadResource(DEFAULT_RESOURCE);
    }

    public static List<EvaluationCase> loadResource(String resourcePath) {
        try (InputStream in = EvaluationCase.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("Evaluation dataset resource not found: " + resourcePath);
            }
            JsonNode root = JsonSerde.mapper().readTree(in);
            JsonNode casesNode = root.path("cases");
            if (!casesNode.isArray()) {
                throw new IllegalStateException("Evaluation dataset must contain a 'cases' array");
            }
            List<EvaluationCase> list = new ArrayList<>();
            for (JsonNode node : casesNode) {
                list.add(fromJson(node));
            }
            return List.copyOf(list);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read evaluation dataset " + resourcePath, e);
        }
    }

    static EvaluationCase fromJson(JsonNode node) {
        return new EvaluationCase(
                node.path("caseId").asString(),
                node.path("source").asString(),
                node.path("promptInjection").asBoolean(false),
                Category.valueOf(node.path("expectedCategory").asString()),
                node.path("analystShouldLook").asBoolean(false),
                node.path("labelReason").asString(),
                DetectionCandidate.fromJson(node.path("candidate")),
                node.path("vesselProfile"),
                node.path("track"),
                node.path("coverage"),
                node.path("encounters")
        );
    }
}
