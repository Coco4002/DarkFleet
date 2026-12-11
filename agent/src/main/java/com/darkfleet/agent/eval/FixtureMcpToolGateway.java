package com.darkfleet.agent.eval;

import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.common.kafka.JsonSerde;
import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Read-only in-memory {@link McpToolGateway} backed by one {@link EvaluationCase}'s fixture payloads.
 * Used by {@link EvaluationRunner} so {@code DetectionInvestigator.analyze(...)} runs offline with the
 * exact same MCP read tools it uses in production, without ever touching Vessel Intelligence.
 */
public final class FixtureMcpToolGateway implements McpToolGateway {

    private static final List<McpSchema.Tool> TOOLS = List.of(
            readTool("get_vessel_profile", "Returns vessel identity, sanctions listings, watchlist, and recent detections"),
            readTool("get_track", "Returns thinned track points and silences > 30 min"),
            readTool("get_coverage", "Returns H3 cell reception counts and stopped vessels around a position"),
            readTool("search_encounters", "Returns potential encounters for a vessel")
    );

    private final EvaluationCase evalCase;

    public FixtureMcpToolGateway(EvaluationCase evalCase) {
        this.evalCase = Objects.requireNonNull(evalCase, "evalCase");
    }

    @Override
    public List<McpSchema.Tool> listTools() {
        return TOOLS;
    }

    @Override
    public boolean hasTool(String name) {
        return TOOLS.stream().anyMatch(t -> t.name().equals(name));
    }

    @Override
    public boolean supportsUnhandledFilter() {
        return true;
    }

    @Override
    public JsonNode callTool(String name, Map<String, Object> arguments) {
        return switch (name) {
            case "get_vessel_profile" -> nonMissing(evalCase.vesselProfile());
            case "get_track" -> nonMissing(evalCase.track());
            case "get_coverage" -> nonMissing(evalCase.coverage());
            case "search_encounters" -> nonMissing(evalCase.encounters());
            default -> JsonSerde.mapper().createObjectNode();
        };
    }

    private static JsonNode nonMissing(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull()
                ? JsonSerde.mapper().createObjectNode() : node;
    }

    private static McpSchema.Tool readTool(String name, String description) {
        return McpSchema.Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(new McpSchema.JsonSchema("object", Map.of(), List.of(), null, null, null))
                .annotations(new McpSchema.ToolAnnotations(null, true, false, true, false, null))
                .build();
    }
}
