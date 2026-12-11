package com.darkfleet.agent.model;

import com.darkfleet.common.kafka.JsonSerde;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The structured conclusion the LLM reaches after inspecting a detection via MCP read tools.
 * Validated before any MCP write tool is called so every investigated detection ends in exactly one
 * valid, idempotent outcome.
 */
public record InvestigationDecision(
        Outcome outcome,
        Category category,
        String title,
        String watchlistAction,
        String watchlistReason,
        String rationale,
        Double confidence,
        Map<String, Object> evidence
) {

    public enum Outcome {
        PROPOSE_CASE("case"),
        PROPOSE_WATCHLIST_CHANGE("watchlist"),
        RECORD_ASSESSMENT("assessment");

        private final String requestIdKind;

        Outcome(String requestIdKind) {
            this.requestIdKind = requestIdKind;
        }

        /** Short kind suffix for deterministic requestIds: {@code <run date>/<detectionId>/<kind>}. */
        public String requestIdKind() {
            return requestIdKind;
        }
    }

    /**
     * Observable explanation categories. The first four match Vessel Intelligence's
     * {@code assessment.category} enum; {@link #DELIBERATE_SHUTDOWN} always warrants analyst review
     * (a case or watchlist proposal, never a no-action assessment).
     */
    public enum Category {
        RECEIVER_GAP,
        EQUIPMENT_FAULT,
        NORMAL_OPERATIONS,
        INSUFFICIENT_EVIDENCE,
        DELIBERATE_SHUTDOWN;

        public boolean isNoActionAssessmentCategory() {
            return this != DELIBERATE_SHUTDOWN;
        }
    }

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_REASON_LENGTH = 2000;

    public InvestigationDecision {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(category, "category");
        if (rationale == null || rationale.isBlank()) {
            throw new IllegalArgumentException("rationale is required");
        }
        rationale = rationale.strip();
        if (confidence != null && (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0)) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
        if (outcome == Outcome.PROPOSE_CASE) {
            if (title == null || title.isBlank()) {
                throw new IllegalArgumentException("title is required for PROPOSE_CASE");
            }
            title = truncate(title.strip(), MAX_TITLE_LENGTH);
        }
        if (outcome == Outcome.PROPOSE_WATCHLIST_CHANGE) {
            if (watchlistAction == null) {
                throw new IllegalArgumentException("watchlistAction (ADD or REMOVE) is required for PROPOSE_WATCHLIST_CHANGE");
            }
            String action = watchlistAction.strip().toUpperCase(Locale.ROOT);
            if (!"ADD".equals(action) && !"REMOVE".equals(action)) {
                throw new IllegalArgumentException("watchlistAction must be ADD or REMOVE, got: " + watchlistAction);
            }
            watchlistAction = action;
            if (watchlistReason == null || watchlistReason.isBlank()) {
                throw new IllegalArgumentException("watchlistReason is required for PROPOSE_WATCHLIST_CHANGE");
            }
            watchlistReason = truncate(watchlistReason.strip(), MAX_REASON_LENGTH);
        }
        if (outcome == Outcome.RECORD_ASSESSMENT && !category.isNoActionAssessmentCategory()) {
            throw new IllegalArgumentException(
                    "RECORD_ASSESSMENT cannot use category " + category + "; propose a case or watchlist change instead");
        }
        evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
    }

    /** Parses the model's final text (plain JSON or inside a ```json fence) into a validated decision. */
    public static InvestigationDecision parse(String rawModelOutput) {
        if (rawModelOutput == null || rawModelOutput.isBlank()) {
            throw new IllegalArgumentException("Model returned an empty response");
        }
        String json = extractJsonObject(rawModelOutput);
        JsonNode root;
        try {
            root = JsonSerde.mapper().readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Model did not return valid JSON: " + e.getOriginalMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Model response must be a JSON object");
        }
        Outcome outcome = parseEnum(Outcome.class, root.path("outcome"), "outcome");
        Category category = parseEnum(Category.class, root.path("category"), "category");
        String title = nullableString(root.path("title"));
        String watchlistAction = nullableString(root.path("watchlistAction"));
        String watchlistReason = nullableString(root.path("watchlistReason"));
        String rationale = nullableString(root.path("rationale"));
        Double confidence = root.path("confidence").isNumber() ? root.path("confidence").asDouble() : null;
        Map<String, Object> evidence = Map.of();
        JsonNode evidenceNode = root.path("evidence");
        if (evidenceNode.isObject()) {
            evidence = JsonSerde.mapper().convertValue(evidenceNode, MAP_TYPE);
        }
        return new InvestigationDecision(outcome, category, title, watchlistAction, watchlistReason,
                rationale, confidence, evidence);
    }

    /** Fallback when the model fails or exhausts retries: records insufficient evidence without guessing. */
    public static InvestigationDecision fallback(String reason) {
        return new InvestigationDecision(
                Outcome.RECORD_ASSESSMENT,
                Category.INSUFFICIENT_EVIDENCE,
                null,
                null,
                null,
                reason,
                null,
                Map.of("fallback", true)
        );
    }

    /** Extracts the outermost JSON object from plain text or a markdown code fence. */
    static String extractJsonObject(String text) {
        String trimmed = text.strip();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int closingFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && closingFence > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, closingFence).strip();
            }
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> enumType, JsonNode node, String field) {
        String raw = nullableString(node);
        if (raw == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        try {
            return Enum.valueOf(enumType, raw.strip().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid " + field + " '" + raw + "'; expected one of "
                    + List.of(enumType.getEnumConstants()));
        }
    }

    private static String nullableString(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isString()) {
            return null;
        }
        String text = node.asString().strip();
        return text.isEmpty() ? null : text;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
