package com.darkfleet.agent;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AgentPropertiesTest {

    static AgentProperties valid() {
        return new AgentProperties(
                "http://localhost:8090",
                "/mcp",
                "test-token",
                Duration.ofSeconds(10),
                false,
                "0 0 6 * * *",
                Duration.ofHours(24),
                30,
                10,
                6,
                200,
                2,
                Duration.ofMillis(10),
                Duration.ZERO
        );
    }

    @Test
    void acceptsValidProperties() {
        assertDoesNotThrow(AgentPropertiesTest::valid);
    }

    @Test
    void rejectsMissingOrInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "${DARKFLEET_MCP_URL}", "/mcp", "tok", Duration.ofSeconds(5), false, "0 0 6 * * *",
                Duration.ofHours(24), 30, 10, 6, 200, 1, Duration.ZERO, Duration.ZERO));

        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "http://localhost:8090", "/mcp", "${DARKFLEET_MCP_TOKEN}", Duration.ofSeconds(5), false, "0 0 6 * * *",
                Duration.ofHours(24), 30, 10, 6, 200, 1, Duration.ZERO, Duration.ZERO));

        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "http://localhost:8090", "/mcp", "tok", Duration.ZERO, false, "0 0 6 * * *",
                Duration.ofHours(24), 30, 10, 6, 200, 1, Duration.ZERO, Duration.ZERO));

        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "http://localhost:8090", "/mcp", "tok", Duration.ofSeconds(5), false, "0 0 6 * * *",
                Duration.ofHours(24), 0, 10, 6, 200, 1, Duration.ZERO, Duration.ZERO));

        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "http://localhost:8090", "/mcp", "tok", Duration.ofSeconds(5), false, "0 0 6 * * *",
                Duration.ofHours(24), 30, 10, 0, 200, 1, Duration.ZERO, Duration.ZERO));

        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "http://localhost:8090", "/mcp", "tok", Duration.ofSeconds(5), false, "0 0 6 * * *",
                Duration.ofHours(24), 30, 10, 6, 200, -1, Duration.ZERO, Duration.ZERO));

        assertThrows(IllegalArgumentException.class, () -> new AgentProperties(
                "http://localhost:8090", "/mcp", "tok", Duration.ofSeconds(5), false, "0 0 6 * * *",
                Duration.ofHours(24), 30, 10, 6, 200, 1, Duration.ofSeconds(-1), Duration.ZERO));
    }
}
