package com.darkfleet.mcp;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class McpPropertiesTest {

    static final String TOKEN = "0123456789abcdef0123456789abcdef";

    @Test
    void anUnsetVesselIntelligenceAddressStopsTheStart() {
        // "${DARKFLEET_INTELLIGENCE_URL}" is what Spring passes on when the variable isn't set
        for (String url : new String[] {"${DARKFLEET_INTELLIGENCE_URL}", "", "vessel-intelligence:8086", null}) {
            assertThrows(IllegalArgumentException.class, () -> properties(url), String.valueOf(url));
        }
        assertEquals("http://vessel-intelligence:8086", properties(" http://vessel-intelligence:8086 ").intelligenceUrl());
    }

    private static McpProperties properties(String url) {
        return new McpProperties(TOKEN, url, "key", Duration.ofSeconds(15));
    }
}
