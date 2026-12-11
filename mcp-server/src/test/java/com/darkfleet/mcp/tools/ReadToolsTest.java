package com.darkfleet.mcp.tools;

import com.darkfleet.common.kafka.JsonSerde;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Silences in a thinned track, with a fixed "now". */
class ReadToolsTest {

    static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    @Test
    void aSilenceIsLongerThanThirtyMinutes() {
        assertEquals(List.of(), silences("11:00", "12:00", "11:00", "11:30", "12:00"));
        assertEquals(List.of("11:00-11:31 null"), silences("11:00", "11:31", "11:00", "11:31"));
    }

    @Test
    void silencesAtTheWindowsEdgesStopAtNow() {
        assertEquals(List.of("10:00-11:00 START", "11:10-12:00 END"), silences("10:00", "13:00", "11:00", "11:10"));
        // a first point stamped a little ahead of now doesn't stretch the start past what was observed
        assertEquals(List.of(), silences("11:31", "13:00", "12:02"));
        assertEquals(List.of(), silences("11:30", "13:00", "11:31", "12:02"));
        assertEquals(List.of("10:00-12:00 WHOLE_WINDOW"), silences("10:00", "14:00"));
    }

    private static List<String> silences(String from, String to, String... points) {
        StringBuilder json = new StringBuilder("[");
        for (String p : points) {
            json.append(json.length() > 1 ? "," : "").append("{\"time\":\"").append(at(p)).append("\"}");
        }
        JsonNode track = JsonSerde.mapper().readTree(json.append("]").toString());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> silences = (List<Map<String, Object>>) ReadTools.thin("273274080", at(from), at(to),
                NOW, track, Duration.ofMinutes(10)).get("silences");
        return silences.stream().map(s -> hm(s.get("from")) + "-" + hm(s.get("to")) + " " + s.get("edge")).toList();
    }

    private static Instant at(String hhmm) {
        return Instant.parse("2026-12-01T" + hhmm + ":00Z");
    }

    private static String hm(Object instant) {
        return instant.toString().substring(11, 16);
    }
}
