package com.darkfleet.mcp.tools;

import com.darkfleet.mcp.intelligence.IntelligenceClient;
import com.darkfleet.mcp.intelligence.ToolException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Tools that propose a change or record a verdict. A proposal changes nothing by itself: it waits in the
 * analysts' inbox until one approves it (an administrator for rule changes). Every call carries a
 * {@code requestId}; sending the same one again returns the first result instead of a duplicate, so a
 * caller retrying after a timeout must reuse it.
 */
@Component
class ProposeTools {

    static final String REQUEST_ID = "Your own id for this request, e.g. 'run-2026-12-04/case-1'. Reuse it when "
            + "retrying the same request; a new id makes a new proposal.";

    private final IntelligenceClient intelligence;

    ProposeTools(IntelligenceClient intelligence) {
        this.intelligence = intelligence;
    }

    @McpTool(name = "propose_case", description = """
            Propose opening a case about one vessel, built on its detections. Nothing happens until an analyst \
            approves; then the case opens with a copy of the evidence (tracks 6 h around each detection, coverage, \
            identity history). Every detection must be about this vessel (as either vessel of an encounter).""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    CallToolResult proposeCase(
            @McpToolParam(description = "Short neutral title, at most 200 characters, e.g. 'Unexplained gap south of Kotka'") String title,
            @McpToolParam(description = "The vessel's 9-digit MMSI") String mmsi,
            @McpToolParam(description = "Ids of the detections the case is about, 1 to 50") List<String> detectionIds,
            @McpToolParam(description = "Why an analyst should look: the competing explanations you weighed and why") String rationale,
            @McpToolParam(required = false, description = "Facts behind it, as a JSON object") Map<String, Object> evidence,
            @McpToolParam(required = false, description = "How sure you are, 0 to 1") Double confidence,
            @McpToolParam(description = REQUEST_ID) String requestId) {
        return Results.run("propose_case", () -> {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", Results.required("title", title));
            payload.put("mmsi", Results.mmsi(mmsi));
            payload.put("detectionIds", detectionIds == null ? List.of() : detectionIds);
            return propose("CASE", payload, rationale, evidence, confidence, requestId);
        });
    }

    @McpTool(name = "propose_watchlist_change", description = """
            Propose adding a vessel to the watchlist or removing it, by MMSI and/or IMO number. Nothing happens \
            until an analyst approves.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    CallToolResult proposeWatchlistChange(
            @McpToolParam(description = "ADD or REMOVE") String action,
            @McpToolParam(required = false, description = "9-digit MMSI") String mmsi,
            @McpToolParam(required = false, description = "7-digit IMO number, without 'IMO'") String imo,
            @McpToolParam(description = "Reason shown on the watchlist entry, at most 2000 characters") String reason,
            @McpToolParam(description = "Why this change is warranted") String rationale,
            @McpToolParam(required = false, description = "Facts behind it, as a JSON object") Map<String, Object> evidence,
            @McpToolParam(required = false, description = "How sure you are, 0 to 1") Double confidence,
            @McpToolParam(description = REQUEST_ID) String requestId) {
        return Results.run("propose_watchlist_change", () -> {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("action", action == null ? null : action.strip().toUpperCase());
            payload.put("mmsi", mmsi == null || mmsi.isBlank() ? null : Results.mmsi(mmsi));
            payload.put("imo", imo == null || imo.isBlank() ? null : imo.strip().replaceFirst("(?i)^IMO\\s*", ""));
            payload.put("reason", reason);
            return propose("WATCHLIST_CHANGE", payload, rationale, evidence, confidence, requestId);
        });
    }

    @McpTool(name = "propose_rule_change", description = """
            Propose changing detection thresholds, e.g. when a rule keeps misfiring. Give only the thresholds to \
            change; the others keep their current values. Thresholds: gapMinutes, coverageMinPositions, \
            portMinStoppedVessels, loiteringMaxSpeedKnots, loiteringMinMinutes, encounterMaxDistanceMeters, \
            encounterMaxSpeedKnots, encounterMinMinutes, identityWindowHours, draughtChangeMeters. Values outside \
            sane ranges are refused. Needs an administrator's approval.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    CallToolResult proposeRuleChange(
            @McpToolParam(description = "The thresholds to change and their new values, e.g. {\"gapMinutes\": 90}") Map<String, Object> changes,
            @McpToolParam(description = "Why: which detections misfired, where, and what the new value fixes") String rationale,
            @McpToolParam(required = false, description = "Facts behind it, as a JSON object") Map<String, Object> evidence,
            @McpToolParam(required = false, description = "How sure you are, 0 to 1") Double confidence,
            @McpToolParam(description = REQUEST_ID) String requestId) {
        return Results.run("propose_rule_change", () -> {
            if (changes == null || changes.isEmpty()) {
                throw new ToolException("changes must name at least one threshold and its new value");
            }
            JsonNode current = intelligence.get("/api/v1/rules/current").path("rules");
            Map<String, Object> rules = new LinkedHashMap<>();
            current.properties().forEach(e -> {
                if (!"version".equals(e.getKey())) {
                    rules.put(e.getKey(), e.getValue());
                }
            });
            List<String> unknown = new ArrayList<>();
            changes.forEach((name, value) -> {
                if (rules.containsKey(name)) {
                    rules.put(name, value);
                } else {
                    unknown.add(name);
                }
            });
            if (!unknown.isEmpty()) {
                throw new ToolException("Unknown thresholds " + unknown + "; known: " + new TreeSet<>(rules.keySet()));
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("proposal", propose("RULE_CHANGE", rules, rationale, evidence, confidence, requestId));
            result.put("basedOnVersion", intelligenceVersion(current));
            return result;
        });
    }

    @McpTool(name = "record_assessment", description = """
            Record that a detection needs no action, and why. Use it when the evidence explains the detection, so \
            the decision is on record. Categories: RECEIVER_GAP (the feed lost the vessel, e.g. the other feed kept \
            hearing it or coverage is thin), EQUIPMENT_FAULT, NORMAL_OPERATIONS (e.g. waiting at anchor, pilot \
            boarding), INSUFFICIENT_EVIDENCE. Takes effect immediately; it changes nothing else.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    CallToolResult recordAssessment(
            @McpToolParam(description = "Id of the detection") String detectionId,
            @McpToolParam(description = "RECEIVER_GAP, EQUIPMENT_FAULT, NORMAL_OPERATIONS or INSUFFICIENT_EVIDENCE") String category,
            @McpToolParam(description = "The evidence that explains the detection") String rationale,
            @McpToolParam(description = REQUEST_ID) String requestId) {
        return Results.run("record_assessment", () -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("detectionId", Results.required("detectionId", detectionId));
            body.put("category", Results.required("category", category).toUpperCase());
            body.put("rationale", rationale);
            body.put("requestId", Results.required("requestId", requestId));
            return intelligence.post("/api/v1/assessments", body);
        });
    }

    @McpTool(name = "publish_daily_brief", description = """
            Publish the daily Baltic Sea AIS operational brief for analysts. Idempotent on requestId: sending the \
            same requestId again returns the existing brief without creating a duplicate.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
    CallToolResult publishDailyBrief(
            @McpToolParam(description = "Brief date in ISO format YYYY-MM-DD, e.g. 2026-12-11") String briefDate,
            @McpToolParam(description = "Neutral plain-text summary of the day's reviewed detections and outcomes") String summary,
            @McpToolParam(required = false, description = "Notable items queued for analyst review, as a JSON array") List<Map<String, Object>> highlights,
            @McpToolParam(required = false, description = "Counts and breakdowns for the run, as a JSON object") Map<String, Object> stats,
            @McpToolParam(description = REQUEST_ID) String requestId) {
        return Results.run("publish_daily_brief", () -> {
            String rawDate = Results.required("briefDate", briefDate);
            LocalDate parsedDate;
            try {
                parsedDate = LocalDate.parse(rawDate);
            } catch (DateTimeParseException e) {
                throw new ToolException("briefDate must be YYYY-MM-DD, got: " + rawDate);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("briefDate", parsedDate.toString());
            body.put("summary", Results.required("summary", summary));
            body.put("highlights", highlights == null ? List.of() : highlights);
            body.put("stats", stats == null ? Map.of() : stats);
            body.put("requestId", Results.required("requestId", requestId));
            return intelligence.post("/api/v1/briefs", body);
        });
    }

    private JsonNode propose(String type, Map<String, Object> payload, String rationale, Map<String, Object> evidence,
                             Double confidence, String requestId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("payload", payload);
        body.put("rationale", rationale);
        body.put("evidence", evidence == null ? Map.of() : evidence);
        body.put("confidence", confidence);
        body.put("requestId", Results.required("requestId", requestId));
        return intelligence.post("/api/v1/proposals", body);
    }

    private static Integer intelligenceVersion(JsonNode rules) {
        JsonNode version = rules.path("version");
        return version.isNumber() ? version.asInt() : null;
    }
}
