package com.darkfleet.mcp;

import com.darkfleet.common.kafka.JsonSerde;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stands in for Vessel Intelligence: answers the endpoints the tools call with fixed data, and records
 * every request so a test can check what the MCP server sent.
 */
final class StubIntelligence implements AutoCloseable {

    record Request(String method, String path, String query, String apiKey, JsonNode body) {
    }

    static final String MMSI = "273274080";
    /** A vessel without any position in the window. */
    static final String QUIET_MMSI = "273000001";
    /** The resolution-6 cell containing 59.5 N, 24.0 E, the position the coverage test asks about. */
    static final String CENTER_CELL = cellOf(59.5, 24.0);

    final List<Request> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;

    StubIntelligence() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    Request last(String method, String path) {
        return requests.reversed().stream()
                .filter(r -> r.method().equals(method) && r.path().equals(path))
                .findFirst().orElseThrow(() -> new AssertionError("No " + method + " " + path));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getRawQuery();
        byte[] raw = exchange.getRequestBody().readAllBytes();
        JsonNode body = raw.length == 0 ? null : JsonSerde.mapper().readTree(raw);
        requests.add(new Request(method, path, query, exchange.getRequestHeaders().getFirst("X-Api-Key"), body));

        String key = method + " " + path;
        switch (key) {
            case "GET /api/v1/vessels/" + MMSI -> reply(exchange, 200, """
                    {"mmsi":"%s","data":{"name":"ATLANT","imo":"9412995","destination":"RUULU"},
                     "listings":[{"id":"x","topics":["sanction"]}]}""".formatted(MMSI));
            case "GET /api/v1/vessels/" + QUIET_MMSI + "/track" -> reply(exchange, 200, "[]");
            case "GET /api/v1/vessels/999999999" -> reply(exchange, 503, "{}");
            case "GET /api/v1/vessels/" + MMSI + "/track" -> reply(exchange, 200, """
                    [{"time":"2026-12-01T00:00:00Z","latitude":59.9,"longitude":26.0,"sogKnots":11.0,"source":"DIGITRAFFIC"},
                     {"time":"2026-12-01T00:01:00Z","latitude":59.9,"longitude":26.01,"sogKnots":11.0,"source":"DIGITRAFFIC"},
                     {"time":"2026-12-01T00:02:00Z","latitude":59.9,"longitude":26.02,"sogKnots":11.0,"source":"DIGITRAFFIC"},
                     {"time":"2026-12-01T00:11:00Z","latitude":59.9,"longitude":26.1,"sogKnots":11.0,"source":"DIGITRAFFIC"},
                     {"time":"2026-12-01T00:12:00Z","latitude":59.9,"longitude":26.11,"sogKnots":11.0,"source":"DIGITRAFFIC"},
                     {"time":"2026-12-01T02:30:00Z","latitude":59.8,"longitude":27.0,"sogKnots":10.0,"source":"AISSTREAM"},
                     {"time":"2026-12-01T02:31:00Z","latitude":59.8,"longitude":27.01,"sogKnots":10.0,"source":"AISSTREAM"}]""");
            case "GET /api/v1/coverage/latest" -> reply(exchange, 200, """
                    [{"h3Cell":"%s","hourStart":"2026-12-01T05:00:00Z","positionsBySource":{"DIGITRAFFIC":340},"vessels":4},
                     {"h3Cell":"86089a5b7ffffff","hourStart":"2026-12-01T05:00:00Z","positionsBySource":{"AISSTREAM":2},"vessels":1}]"""
                    .formatted(CENTER_CELL));
            case "GET /api/v1/rules/current" -> reply(exchange, 200, """
                    {"version":3,"approvedBy":"admin","rules":{"version":3,"gapMinutes":60,"coverageMinPositions":5,
                     "portMinStoppedVessels":5,"loiteringMaxSpeedKnots":3.0,"loiteringMinMinutes":120,
                     "encounterMaxDistanceMeters":500.0,"encounterMaxSpeedKnots":2.0,"encounterMinMinutes":120,
                     "identityWindowHours":24,"draughtChangeMeters":0.4}}""");
            case "GET /api/v1/detections" -> reply(exchange, 200, "{\"items\":[],\"page\":0,\"size\":50,\"hasMore\":false}");
            case "POST /api/v1/proposals" -> {
                if (body.path("payload").path("detectionIds").toString().contains("missing")) {
                    reply(exchange, 422, "{\"title\":\"Unprocessable Content\",\"status\":422,"
                            + "\"detail\":\"detection missing doesn't exist or isn't about vessel " + MMSI + "\"}");
                } else {
                    reply(exchange, 201, "{\"id\":\"8d7c1a52-2b7e-4a51-9d0e-0b3c5d2f1e11\",\"type\":\""
                            + body.path("type").asString() + "\",\"status\":\"PENDING\",\"proposedBy\":\"internal\"}");
                }
            }
            case "POST /api/v1/assessments" -> reply(exchange, 201,
                    "{\"id\":\"a1\",\"detectionId\":\"" + body.path("detectionId").asString() + "\",\"assessedBy\":\"internal\"}");
            case "POST /api/v1/briefs" -> reply(exchange, 201,
                    "{\"id\":\"b1\",\"briefDate\":\"" + body.path("briefDate").asString()
                            + "\",\"summary\":\"" + body.path("summary").asString()
                            + "\",\"requestId\":\"" + body.path("requestId").asString()
                            + "\",\"publishedBy\":\"internal\"}");
            default -> reply(exchange, 404, "{\"status\":404,\"detail\":\"No such thing\"}");
        }
    }

    private static String cellOf(double lat, double lon) {
        try {
            return com.uber.h3core.H3Core.newInstance().latLngToCellAddress(lat, lon, 6);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
