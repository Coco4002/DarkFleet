package com.darkfleet.mcp.intelligence;

import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.mcp.McpProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * HTTP client to Vessel Intelligence with the internal service key (role SERVICE: reads and proposes,
 * never approves). Every failure becomes a {@link ToolException}: VI's own explanation for a request it
 * refuses (400, 404, 409, 422), or "unavailable" when it can't be reached. Never an empty result.
 */
@Component
public class IntelligenceClient {

    private static final Logger log = LoggerFactory.getLogger(IntelligenceClient.class);
    private static final String API_KEY_HEADER = "X-Api-Key";

    private final McpProperties properties;
    private final HttpClient http;

    public IntelligenceClient(McpProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(properties.intelligenceTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** GET with query parameters; null values are left out. */
    public JsonNode get(String path, Map<String, ?> query) {
        return send("GET " + path, request(path + queryString(query)).GET().build());
    }

    public JsonNode get(String path) {
        return get(path, Map.of());
    }

    public JsonNode post(String path, Object body) {
        byte[] json = JsonSerde.mapper().writeValueAsBytes(body);
        return send("POST " + path, request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json)).build());
    }

    /** A map that keeps insertion order and accepts nulls, for optional query parameters. */
    public static Map<String, Object> query() {
        return new LinkedHashMap<>();
    }

    private HttpRequest.Builder request(String pathAndQuery) {
        String base = properties.intelligenceUrl().replaceAll("/+$", "");
        return HttpRequest.newBuilder(URI.create(base + pathAndQuery))
                .timeout(properties.intelligenceTimeout())
                .header("Accept", "application/json")
                .header(API_KEY_HEADER, properties.intelligenceApiKey());
    }

    private JsonNode send(String what, HttpRequest request) {
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            log.warn("{} failed: {}", what, e.toString());
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return JsonSerde.mapper().readTree(response.body());
        }
        String detail = detail(response.body());
        switch (status) {
            case 400, 404, 409, 422 -> throw new ToolException(detail != null ? detail : "Request refused (HTTP " + status + ")");
            case 401, 403 -> {
                // the MCP server's own key is wrong or lacks the role: a deployment problem, not the model's
                log.error("Vessel Intelligence refused the MCP server's key for {} (HTTP {})", what, status);
                throw new ToolException("The MCP server is not allowed to do this; tell an administrator");
            }
            default -> {
                log.warn("{} returned HTTP {}", what, status);
                throw unavailable();
            }
        }
    }

    private static ToolException unavailable() {
        return new ToolException("Vessel Intelligence is unavailable right now; try again in a minute");
    }

    /** The {@code detail} of a problem-details answer, if there is one. */
    private static String detail(byte[] body) {
        try {
            JsonNode detail = JsonSerde.mapper().readTree(body).path("detail");
            return detail.isString() && !detail.asString().isBlank() ? detail.asString() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String queryString(Map<String, ?> query) {
        StringJoiner joiner = new StringJoiner("&", "?", "").setEmptyValue("");
        query.forEach((name, value) -> {
            if (value != null && !value.toString().isBlank()) {
                joiner.add(encode(name) + "=" + encode(value.toString()));
            }
        });
        return joiner.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
