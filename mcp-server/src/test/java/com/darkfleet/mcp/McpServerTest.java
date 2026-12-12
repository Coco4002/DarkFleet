package com.darkfleet.mcp;

import com.darkfleet.common.kafka.JsonSerde;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A real MCP client talks to the server over Streamable HTTP; Vessel Intelligence is a stub that
 * records what the server sends it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpServerTest {

    static final String TOKEN = "test-mcp-token-0123456789abcdef0123456789";
    static final String INTERNAL_KEY = "test-internal-key";
    static final StubIntelligence INTELLIGENCE = new StubIntelligence();

    @LocalServerPort
    int port;

    private McpSyncClient client;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("darkfleet.mcp.token", () -> TOKEN);
        registry.add("darkfleet.mcp.intelligence-api-key", () -> INTERNAL_KEY);
        registry.add("darkfleet.mcp.intelligence-url", INTELLIGENCE::url);
    }

    @AfterAll
    static void stopStub() {
        INTELLIGENCE.close();
    }

    @BeforeEach
    void connect() {
        client = client(TOKEN);
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.closeGracefully();
    }

    @Test
    void offersTheAgreedToolsOnlyToClientsWithTheToken() throws Exception {
        List<McpSchema.Tool> listed = client.listTools().tools();
        McpSchema.Tool proposeCase = listed.stream().filter(t -> t.name().equals("propose_case")).findFirst().orElseThrow();
        assertEquals(Set.of("title", "mmsi", "detectionIds", "rationale", "requestId"),
                Set.copyOf((List<?>) proposeCase.inputSchema().get("required")), "evidence and confidence are optional");
        assertEquals(Boolean.TRUE, listed.stream().filter(t -> t.name().equals("get_track")).findFirst().orElseThrow()
                .annotations().readOnlyHint());
        Set<String> tools = listed.stream().map(McpSchema.Tool::name).collect(Collectors.toSet());
        assertEquals(Set.of("get_vessel_profile", "get_track", "list_events", "search_encounters", "get_coverage",
                "propose_case", "propose_watchlist_change", "propose_rule_change", "record_assessment",
                "publish_daily_brief"), tools);

        HttpResponse<String> none = post(null);
        assertEquals(401, none.statusCode());
        assertEquals("Bearer", none.headers().firstValue("WWW-Authenticate").orElse(""));
        assertEquals(401, post("Bearer wrong-token").statusCode());
        assertEquals(401, post("Basic " + TOKEN).statusCode());
        // the internal Vessel Intelligence key doesn't open the MCP server
        assertEquals(401, post("Bearer " + INTERNAL_KEY).statusCode());
        assertThrows(RuntimeException.class, () -> {
            try (McpSyncClient intruder = client("wrong-token")) {
                intruder.initialize();
            }
        });

        HttpResponse<String> health = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode());
    }

    @Test
    void readsAVesselProfileWithTheServiceKey() {
        JsonNode profile = ok(call("get_vessel_profile", Map.of("mmsi", StubIntelligence.MMSI)));
        assertEquals("ATLANT", profile.path("data").path("name").asString());
        assertEquals(INTERNAL_KEY, INTELLIGENCE.last("GET", "/api/v1/vessels/" + StubIntelligence.MMSI).apiKey());
    }

    @Test
    void thinsATrackButKeepsItsSilencesVisible() {
        JsonNode track = ok(call("get_track", Map.of("mmsi", StubIntelligence.MMSI,
                "from", "2026-12-01T00:00:00Z", "to", "2026-12-01T06:00:00Z")));
        assertEquals(7, track.path("totalPoints").asInt());
        assertEquals(List.of("2026-12-01T00:00:00Z", "2026-12-01T00:11:00Z", "2026-12-01T00:12:00Z",
                "2026-12-01T02:30:00Z", "2026-12-01T02:31:00Z"), times(track.path("points")));
        JsonNode silences = track.path("silences");
        assertEquals(2, silences.size());
        assertEquals(138, silences.get(0).path("minutes").asInt());
        assertFalse(silences.get(0).has("edge"));
        // quiet from the last position to the end of the window: the case that matters most
        assertEquals(209, silences.get(1).path("minutes").asInt());
        assertEquals("END", silences.get(1).path("edge").asString());
        assertTrue(INTELLIGENCE.last("GET", "/api/v1/vessels/" + StubIntelligence.MMSI + "/track").query()
                .contains("from=2026-12-01T00%3A00%3A00Z"));

        JsonNode empty = ok(call("get_track", Map.of("mmsi", StubIntelligence.QUIET_MMSI,
                "from", "2026-12-01T00:00:00Z", "to", "2026-12-01T06:00:00Z")));
        assertEquals("WHOLE_WINDOW", empty.path("silences").get(0).path("edge").asString());
        assertEquals(360, empty.path("silences").get(0).path("minutes").asInt());

        // only a start: the window ends now, as Vessel Intelligence's own default does
        Instant from = Instant.now().minus(Duration.ofHours(36));
        ok(call("get_track", Map.of("mmsi", StubIntelligence.QUIET_MMSI, "from", from.toString())));
        String sentTo = INTELLIGENCE.last("GET", "/api/v1/vessels/" + StubIntelligence.QUIET_MMSI + "/track").query()
                .replaceAll(".*to=([^&]*).*", "$1").replace("%3A", ":");
        assertTrue(Duration.between(Instant.parse(sentTo), Instant.now()).abs().toSeconds() < 30, sentTo);

        CallToolResult tooLong = call("get_track", Map.of("mmsi", StubIntelligence.MMSI,
                "from", "2026-12-01T00:00:00Z", "to", "2026-12-04T00:00:00Z"));
        assertTrue(tooLong.isError());
        assertTrue(text(tooLong).contains("48 hours"));
    }

    @Test
    void coverageIsOnlyTheCellsAroundThePosition() {
        // a point inside the center cell
        JsonNode coverage = ok(call("get_coverage", Map.of("latitude", 59.5, "longitude", 24.0, "rings", 1)));
        assertEquals(StubIntelligence.CENTER_CELL, coverage.path("centerCell").asString());
        assertEquals(7, coverage.path("cellsAround").asInt());
        assertEquals(List.of(StubIntelligence.CENTER_CELL),
                coverage.path("cells").valueStream().map(c -> c.path("h3Cell").asString()).toList());
    }

    @Test
    void aProposalGoesToVesselIntelligenceAndWaitsForAnAnalyst() {
        JsonNode proposal = ok(call("propose_case", Map.of(
                "title", "Unexplained gap south of Kotka", "mmsi", StubIntelligence.MMSI,
                "detectionIds", List.of("gap:273274080:1"), "rationale", "Both feeds covered the area",
                "confidence", 0.6, "requestId", "run-1/case-1")));
        assertEquals("PENDING", proposal.path("status").asString());

        StubIntelligence.Request sent = INTELLIGENCE.last("POST", "/api/v1/proposals");
        assertEquals(INTERNAL_KEY, sent.apiKey());
        assertEquals("CASE", sent.body().path("type").asString());
        assertEquals("run-1/case-1", sent.body().path("requestId").asString());
        assertEquals("gap:273274080:1", sent.body().path("payload").path("detectionIds").get(0).asString());
    }

    @Test
    void vesselIntelligencesRefusalReachesTheModelAsAToolError() {
        CallToolResult refused = call("propose_case", Map.of(
                "title", "Wrong", "mmsi", StubIntelligence.MMSI, "detectionIds", List.of("missing"),
                "rationale", "x", "requestId", "run-1/case-2"));
        assertTrue(refused.isError());
        assertEquals("detection missing doesn't exist or isn't about vessel " + StubIntelligence.MMSI, text(refused));

        CallToolResult down = call("get_vessel_profile", Map.of("mmsi", "999999999"));
        assertTrue(down.isError());
        assertTrue(text(down).contains("unavailable"));

        int before = INTELLIGENCE.requests.size();
        CallToolResult badMmsi = call("get_vessel_profile", Map.of("mmsi", "12345"));
        assertTrue(badMmsi.isError());
        assertEquals(before, INTELLIGENCE.requests.size(), "a malformed MMSI never reaches Vessel Intelligence");
    }

    @Test
    void aRuleChangeSendsTheCompleteRuleSetWithOnlyTheGivenThresholdsChanged() {
        JsonNode result = ok(call("propose_rule_change", Map.of(
                "changes", Map.of("gapMinutes", 90), "rationale", "Gaps east of Gotland misfire",
                "requestId", "run-1/rules-1")));
        assertEquals(3, result.path("basedOnVersion").asInt());

        JsonNode payload = INTELLIGENCE.last("POST", "/api/v1/proposals").body().path("payload");
        assertEquals(90, payload.path("gapMinutes").asInt());
        assertEquals(500.0, payload.path("encounterMaxDistanceMeters").asDouble());
        assertEquals(10, payload.size(), "every threshold, no version");
        assertFalse(payload.has("version"));

        CallToolResult unknown = call("propose_rule_change", Map.of(
                "changes", Map.of("gapHours", 2), "rationale", "x", "requestId", "run-1/rules-2"));
        assertTrue(unknown.isError());
        assertTrue(text(unknown).contains("gapHours"));
    }

    @Test
    void assessmentsAndListsPassTheirArgumentsThrough() {
        ok(call("record_assessment", Map.of("detectionId", "gap:273274080:1", "category", "receiver_gap",
                "rationale", "Digitraffic kept hearing it", "requestId", "run-1/assess-1")));
        JsonNode sent = INTELLIGENCE.last("POST", "/api/v1/assessments").body();
        assertEquals("RECEIVER_GAP", sent.path("category").asString());

        ok(call("list_events", Map.of("type", "UNEXPLAINED_GAP", "status", "OPEN",
                "bbox", "22.5,59.4,28.5,60.8", "unhandled", true)));
        String query = INTELLIGENCE.last("GET", "/api/v1/detections").query();
        assertTrue(query.contains("type=UNEXPLAINED_GAP") && query.contains("status=OPEN")
                && query.contains("bbox=22.5%2C59.4%2C28.5%2C60.8")
                && query.contains("unhandled=true"), query);
    }

    @Test
    void publishesDailyBriefIdempotentlyAndValidatesDate() {
        JsonNode brief = ok(call("publish_daily_brief", Map.of(
                "briefDate", "2026-12-11",
                "summary", "Reviewed 10 detections; 1 queued for analyst review.",
                "highlights", List.of(Map.of("detectionId", "d-1", "mmsi", StubIntelligence.MMSI)),
                "stats", Map.of("fetched", 10, "investigated", 10, "proposals", 1),
                "requestId", "2026-12-11/daily-brief")));
        assertEquals("2026-12-11", brief.path("briefDate").asString());
        JsonNode sent = INTELLIGENCE.last("POST", "/api/v1/briefs").body();
        assertEquals("2026-12-11/daily-brief", sent.path("requestId").asString());
        assertEquals(1, sent.path("highlights").size());
        assertEquals(10, sent.path("stats").path("investigated").asInt());

        CallToolResult badDate = call("publish_daily_brief", Map.of(
                "briefDate", "not-a-date", "summary", "x", "requestId", "bad/brief"));
        assertTrue(badDate.isError());
        assertTrue(text(badDate).contains("briefDate"));
    }

    private McpSyncClient client(String token) {
        var transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/mcp")
                .httpRequestCustomizer((request, method, uri, body, context) ->
                        request.header("Authorization", "Bearer " + token))
                .build();
        return McpClient.sync(transport).requestTimeout(Duration.ofSeconds(20)).build();
    }

    private CallToolResult call(String tool, Map<String, Object> arguments) {
        return client.callTool(new McpSchema.CallToolRequest(tool, arguments));
    }

    private static JsonNode ok(CallToolResult result) {
        assertFalse(Boolean.TRUE.equals(result.isError()), () -> "tool error: " + text(result));
        return JsonSerde.mapper().readTree(text(result));
    }

    private static String text(CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private static List<String> times(JsonNode points) {
        return points.valueStream().map(p -> p.path("time").asString()).toList();
    }

    private HttpResponse<String> post(String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
