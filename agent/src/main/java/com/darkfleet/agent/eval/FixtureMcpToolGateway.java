package com.darkfleet.agent.eval;

import com.darkfleet.agent.mcp.McpToolException;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.common.kafka.JsonSerde;
import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Answers the read tools from one recorded {@link EvaluationCase}, so an evaluation never touches
 * Vessel Intelligence. Names, descriptions and arguments are the MCP server's own (read-tools.json is
 * its {@code tools/list} answer), and a vessel that wasn't recorded is an error, as on the server.
 */
public final class FixtureMcpToolGateway implements McpToolGateway {

    private static final List<McpSchema.Tool> TOOLS = loadTools();

    private final EvaluationCase evalCase;

    public FixtureMcpToolGateway(EvaluationCase evalCase) {
        this.evalCase = evalCase;
    }

    @Override
    public List<McpSchema.Tool> listTools() {
        return TOOLS;
    }

    @Override
    public JsonNode callTool(String name, Map<String, Object> arguments) {
        return switch (name) {
            case "get_vessel_profile" -> recorded(name, evalCase.profiles(), arguments);
            case "get_track" -> recorded(name, evalCase.tracks(), arguments);
            case "get_coverage" -> evalCase.coverage();
            case "search_encounters" -> evalCase.encounters();
            default -> throw McpToolException.toolError(name, "not available in an evaluation");
        };
    }

    private static JsonNode recorded(String tool, JsonNode byMmsi, Map<String, Object> arguments) {
        JsonNode answer = byMmsi.path(String.valueOf(arguments.get("mmsi")));
        if (answer.isMissingNode()) {
            throw McpToolException.toolError(tool, "No vessel " + arguments.get("mmsi"));
        }
        return answer;
    }

    private static List<McpSchema.Tool> loadTools() {
        try (InputStream in = FixtureMcpToolGateway.class.getResourceAsStream("/eval/read-tools.json")) {
            List<McpSchema.Tool> tools = new ArrayList<>();
            for (JsonNode tool : JsonSerde.mapper().readTree(in)) {
                tools.add(McpSchema.Tool.builder()
                        .name(tool.path("name").asString())
                        .description(tool.path("description").asString())
                        .inputSchema(JsonSerde.mapper().convertValue(tool.path("inputSchema"),
                                new TypeReference<Map<String, Object>>() { }))
                        .build());
            }
            return List.copyOf(tools);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
