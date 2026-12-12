package com.darkfleet.agent.mcp;

import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Gateway to the DarkFleet MCP server. Every read and write the agent performs goes through this
 * interface; the agent never talks to Vessel Intelligence, Postgres, or Kafka directly.
 */
public interface McpToolGateway {

    /** The read-only tools exposed to the LLM during an investigation. */
    Set<String> READ_ONLY_TOOLS = Set.of(
            "get_vessel_profile",
            "get_track",
            "list_events",
            "search_encounters",
            "get_coverage"
    );

    List<McpSchema.Tool> listTools();

    JsonNode callTool(String name, Map<String, Object> arguments);

    default List<McpSchema.Tool> readTools() {
        return listTools().stream()
                .filter(tool -> READ_ONLY_TOOLS.contains(tool.name()))
                .filter(tool -> tool.annotations() == null || !Boolean.FALSE.equals(tool.annotations().readOnlyHint()))
                .toList();
    }

    default JsonNode listEvents(Instant from, Instant to, int page, int size, boolean unhandled) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (from != null) {
            args.put("from", from.toString());
        }
        if (to != null) {
            args.put("to", to.toString());
        }
        args.put("page", page);
        args.put("size", size);
        if (unhandled) {
            args.put("unhandled", true);
        }
        return callTool("list_events", args);
    }

    /** Reception and stopped vessels in the cell around a position and its neighbours, in the given hour. */
    default JsonNode getCoverage(double latitude, double longitude, Instant hour) {
        return callTool("get_coverage", Map.of(
                "latitude", latitude, "longitude", longitude, "hour", hour.toString()));
    }

    default JsonNode getVesselProfile(String mmsi) {
        return callTool("get_vessel_profile", Map.of("mmsi", mmsi));
    }

    default JsonNode proposeCase(String title, String mmsi, List<String> detectionIds, String rationale,
                                 Map<String, Object> evidence, Double confidence, String requestId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("title", title);
        args.put("mmsi", mmsi);
        args.put("detectionIds", detectionIds);
        args.put("rationale", rationale);
        if (evidence != null && !evidence.isEmpty()) {
            args.put("evidence", evidence);
        }
        if (confidence != null) {
            args.put("confidence", confidence);
        }
        args.put("requestId", requestId);
        return callTool("propose_case", args);
    }

    default JsonNode proposeWatchlistChange(String action, String mmsi, String imo, String reason,
                                            String rationale, Map<String, Object> evidence,
                                            Double confidence, String requestId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        if (mmsi != null && !mmsi.isBlank()) {
            args.put("mmsi", mmsi);
        }
        if (imo != null && !imo.isBlank()) {
            args.put("imo", imo);
        }
        args.put("reason", reason);
        args.put("rationale", rationale);
        if (evidence != null && !evidence.isEmpty()) {
            args.put("evidence", evidence);
        }
        if (confidence != null) {
            args.put("confidence", confidence);
        }
        args.put("requestId", requestId);
        return callTool("propose_watchlist_change", args);
    }

    default JsonNode recordAssessment(String detectionId, String category, String rationale, String requestId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("detectionId", detectionId);
        args.put("category", category);
        args.put("rationale", rationale);
        args.put("requestId", requestId);
        return callTool("record_assessment", args);
    }

    default JsonNode publishDailyBrief(LocalDate briefDate, String summary,
                                       List<Map<String, Object>> highlights,
                                       Map<String, Object> stats, String requestId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("briefDate", briefDate.toString());
        args.put("summary", summary);
        args.put("highlights", highlights);
        args.put("stats", stats);
        args.put("requestId", requestId);
        return callTool("publish_daily_brief", args);
    }
}
