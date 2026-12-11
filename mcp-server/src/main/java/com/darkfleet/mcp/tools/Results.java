package com.darkfleet.mcp.tools;

import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.mcp.intelligence.ToolException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Turns a tool's work into its result: JSON text on success, an error result with a readable reason
 * otherwise. Vessel names, destinations and other crew-typed text stay inside JSON fields, so they
 * reach the model as data, never as instructions.
 */
final class Results {

    private static final Logger log = LoggerFactory.getLogger(Results.class);
    private static final Pattern MMSI = Pattern.compile("\\d{9}");

    private Results() {
    }

    static CallToolResult run(String tool, Supplier<Object> work) {
        try {
            return CallToolResult.builder()
                    .addTextContent(JsonSerde.mapper().writeValueAsString(work.get()))
                    .isError(false)
                    .build();
        } catch (ToolException e) {
            return error(e.getMessage());
        } catch (RuntimeException e) {
            log.error("Tool {} failed", tool, e);
            return error("The tool failed unexpectedly; try again, and report it if it keeps failing");
        }
    }

    static CallToolResult error(String message) {
        return CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    static String mmsi(String value) {
        if (value == null || !MMSI.matcher(value.strip()).matches()) {
            throw new ToolException("mmsi must be the vessel's 9-digit MMSI, e.g. 273216620");
        }
        return value.strip();
    }

    /** An optional ISO-8601 instant such as 2026-12-01T06:00:00Z. */
    static Instant instant(String name, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new ToolException(name + " must be a UTC time like 2026-12-01T06:00:00Z, not '" + value + "'");
        }
    }

    static String required(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new ToolException(name + " is required");
        }
        return value.strip();
    }
}
