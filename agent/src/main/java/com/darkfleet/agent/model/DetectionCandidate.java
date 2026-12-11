package com.darkfleet.agent.model;

import com.darkfleet.common.model.DetectionStatus;
import com.darkfleet.common.model.DetectionType;
import com.darkfleet.common.model.NormalizedAisMessage;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * One candidate detection returned by the MCP server's {@code list_events} tool.
 * Risk flags ({@code sanctioned}, {@code listed}, {@code watchlisted}) are populated when the server
 * provides them and default to {@code false} otherwise.
 */
public record DetectionCandidate(
        String detectionId,
        DetectionType type,
        DetectionStatus status,
        String mmsi,
        String otherMmsi,
        Instant startedAt,
        Instant endedAt,
        Double latitude,
        Double longitude,
        String h3Cell,
        int rulesVersion,
        JsonNode evidence,
        boolean sanctioned,
        boolean listed,
        boolean watchlisted
) {

    public DetectionCandidate {
        Objects.requireNonNull(detectionId, "detectionId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(mmsi, "mmsi");
        Objects.requireNonNull(startedAt, "startedAt");
    }

    /** Encounters and identity conflicts are always investigated ahead of gaps and loitering. */
    public boolean isAlwaysInvestigated() {
        return type == DetectionType.POTENTIAL_ENCOUNTER || type == DetectionType.IDENTITY_INCONSISTENCY;
    }

    public Integer shipType() {
        if (evidence == null || !evidence.isObject()) {
            return null;
        }
        JsonNode node = evidence.path("shipType");
        return node.isNumber() ? node.asInt() : null;
    }

    public boolean isTanker() {
        return NormalizedAisMessage.isTankerType(shipType());
    }

    public boolean isCargo() {
        Integer st = shipType();
        return st != null && st >= 70 && st <= 79;
    }

    public String imoNumber() {
        if (evidence == null || !evidence.isObject()) {
            return null;
        }
        JsonNode node = evidence.path("imoNumber");
        if (!node.isString()) {
            return null;
        }
        String text = node.asString().strip();
        return text.isEmpty() ? null : text;
    }

    /** Duration of the detection in minutes: from evidence when present, else from start/end (or now if OPEN). */
    public long durationMinutes(Instant now) {
        if (evidence != null && evidence.isObject()) {
            JsonNode dur = evidence.path("durationMinutes");
            if (dur.isNumber()) {
                return Math.max(0L, dur.asLong());
            }
        }
        Instant end = endedAt != null ? endedAt : now;
        if (end != null && end.isAfter(startedAt)) {
            return Duration.between(startedAt, end).toMinutes();
        }
        if (evidence != null && evidence.isObject()) {
            JsonNode gap = evidence.path("gapMinutes");
            if (gap.isNumber()) {
                return Math.max(0L, gap.asLong());
            }
        }
        return 0L;
    }

    /** Parses one item from {@code list_events}'s {@code items} array. */
    public static DetectionCandidate fromJson(JsonNode node) {
        return new DetectionCandidate(
                node.path("detectionId").asString(),
                DetectionType.valueOf(node.path("type").asString()),
                DetectionStatus.valueOf(node.path("status").asString()),
                node.path("mmsi").asString(),
                nullableString(node.path("otherMmsi")),
                Instant.parse(node.path("startedAt").asString()),
                nullableInstant(node.path("endedAt")),
                nullableDouble(node.path("latitude")),
                nullableDouble(node.path("longitude")),
                nullableString(node.path("h3Cell")),
                node.path("rulesVersion").asInt(0),
                node.path("evidence"),
                node.path("sanctioned").asBoolean(false),
                node.path("listed").asBoolean(false),
                node.path("watchlisted").asBoolean(false)
        );
    }

    private static String nullableString(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String text = node.asString();
        return text == null || text.isBlank() ? null : text;
    }

    private static Instant nullableInstant(JsonNode node) {
        String text = nullableString(node);
        return text == null ? null : Instant.parse(text);
    }

    private static Double nullableDouble(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isNumber()) {
            return null;
        }
        return node.asDouble();
    }
}
