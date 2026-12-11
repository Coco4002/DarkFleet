package com.darkfleet.agent;

import com.darkfleet.agent.mcp.McpToolException;
import com.darkfleet.agent.mcp.StreamableMcpToolGateway;
import com.darkfleet.common.kafka.JsonSerde;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link StreamableMcpToolGateway} over real HTTP against an embedded Streamable HTTP
 * JSON-RPC MCP server: Bearer token auth, schema capability detection, JSON parsing, and tool errors.
 */
class StreamableMcpToolGatewayTest {

    private static final String TOKEN = "test-mcp-bearer-token-123456";
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void authenticatesDetectsCapabilitiesAndCallsTools() throws Exception {
        List<String> seenAuth = new CopyOnWriteArrayList<>();
        server = startStubMcpServer(seenAuth, true, true);

        AgentProperties props = new AgentProperties(
                "http://localhost:" + server.getAddress().getPort(),
                "/mcp",
                TOKEN,
                Duration.ofSeconds(10),
                false,
                "0 0 6 * * *",
                Duration.ofHours(24),
                30,
                5,
                6,
                100,
                1,
                Duration.ZERO,
                Duration.ZERO
        );

        try (StreamableMcpToolGateway gateway = new StreamableMcpToolGateway(props)) {
            assertTrue(gateway.supportsUnhandledFilter());
            assertTrue(gateway.hasTool("publish_daily_brief"));
            assertEquals(1, gateway.readTools().size());

            JsonNode result = gateway.callTool("list_events", Map.of("page", 0, "size", 10, "unhandled", true));
            assertEquals(0, result.path("totalElements").asInt());

            McpToolException err = assertThrows(McpToolException.class,
                    () -> gateway.callTool("failing_tool", Map.of()));
            assertFalse(err.isTransientFailure());
            assertTrue(err.getMessage().contains("invalid mmsi"));
        }

        assertFalse(seenAuth.isEmpty());
        assertTrue(seenAuth.stream().allMatch(h -> ("Bearer " + TOKEN).equals(h)));
    }

    private static HttpServer startStubMcpServer(List<String> seenAuth,
                                                 boolean includeUnhandledParam,
                                                 boolean includeBriefTool) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/mcp", exchange -> handleMcp(exchange, seenAuth, includeUnhandledParam, includeBriefTool));
        http.start();
        return http;
    }

    private static void handleMcp(HttpExchange exchange, List<String> seenAuth,
                                  boolean includeUnhandledParam, boolean includeBriefTool) throws IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth != null) {
            seenAuth.add(auth);
        }
        if (!("Bearer " + TOKEN).equals(auth)) {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
        }
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode req = JsonSerde.mapper().readTree(body);
        String method = req.path("method").asString();
        JsonNode id = req.get("id");

        if (id == null || id.isNull()) {
            // Notification (e.g. notifications/initialized)
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }

        Map<String, Object> result = switch (method) {
            case "initialize" -> Map.of(
                    "protocolVersion", "2025-03-26",
                    "capabilities", Map.of("tools", Map.of()),
                    "serverInfo", Map.of("name", "stub-mcp", "version", "1.0.0")
            );
            case "tools/list" -> Map.of("tools", stubTools(includeUnhandledParam, includeBriefTool));
            case "tools/call" -> handleToolCall(req.path("params"));
            default -> Map.of();
        };

        Map<String, Object> rpc = new LinkedHashMap<>();
        rpc.put("jsonrpc", "2.0");
        rpc.put("id", id);
        rpc.put("result", result);

        byte[] out = JsonSerde.mapper().writeValueAsBytes(rpc);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("Mcp-Session-Id", "test-session-1");
        exchange.sendResponseHeaders(200, out.length);
        exchange.getResponseBody().write(out);
        exchange.close();
    }

    private static List<Map<String, Object>> stubTools(boolean includeUnhandledParam, boolean includeBriefTool) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("page", Map.of("type", "integer"));
        if (includeUnhandledParam) {
            props.put("unhandled", Map.of("type", "boolean"));
        }
        Map<String, Object> listEvents = Map.of(
                "name", "list_events",
                "description", "List detections",
                "inputSchema", Map.of("type", "object", "properties", props),
                "annotations", Map.of("readOnlyHint", true)
        );
        if (!includeBriefTool) {
            return List.of(listEvents);
        }
        Map<String, Object> publishBrief = Map.of(
                "name", "publish_daily_brief",
                "description", "Publish brief",
                "inputSchema", Map.of("type", "object", "properties", Map.of())
        );
        return List.of(listEvents, publishBrief);
    }

    private static Map<String, Object> handleToolCall(JsonNode params) {
        String name = params.path("name").asString();
        if ("failing_tool".equals(name)) {
            return Map.of(
                    "isError", true,
                    "content", List.of(Map.of("type", "text", "text", "{\"error\":\"invalid mmsi\"}"))
            );
        }
        return Map.of(
                "isError", false,
                "content", List.of(Map.of("type", "text", "text", "{\"items\":[],\"totalElements\":0}"))
        );
    }
}
