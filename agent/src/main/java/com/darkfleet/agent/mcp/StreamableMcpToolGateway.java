package com.darkfleet.agent.mcp;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.common.kafka.JsonSerde;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * MCP Streamable HTTP client authenticated with {@code Authorization: Bearer <DARKFLEET_MCP_TOKEN>}.
 * Connects lazily, caches the server's tool catalog on connect, and retries transient transport
 * failures with bounded exponential backoff.
 */
@Component
public class StreamableMcpToolGateway implements McpToolGateway, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(StreamableMcpToolGateway.class);

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final AgentProperties properties;
    private final Sleeper sleeper;

    private final Object lock = new Object();
    private McpSyncClient client;
    private List<McpSchema.Tool> cachedTools;
    private boolean unhandledSupported;

    @Autowired
    public StreamableMcpToolGateway(AgentProperties properties) {
        this(properties, duration -> Thread.sleep(duration.toMillis()));
    }

    StreamableMcpToolGateway(AgentProperties properties, Sleeper sleeper) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public List<McpSchema.Tool> listTools() {
        synchronized (lock) {
            ensureConnected();
            return cachedTools;
        }
    }

    @Override
    public boolean hasTool(String name) {
        return listTools().stream().anyMatch(tool -> tool.name().equals(name));
    }

    @Override
    public boolean supportsUnhandledFilter() {
        synchronized (lock) {
            ensureConnected();
            return unhandledSupported;
        }
    }

    @Override
    public JsonNode callTool(String name, Map<String, Object> arguments) {
        Objects.requireNonNull(name, "tool name");
        Map<String, Object> safeArgs = arguments == null ? Map.of() : arguments;
        return withRetry(name, () -> {
            synchronized (lock) {
                ensureConnected();
                CallToolResult result = client.callTool(new CallToolRequest(name, safeArgs));
                String text = extractText(result);
                if (Boolean.TRUE.equals(result.isError())) {
                    throw McpToolException.toolError(name, extractErrorMessage(text));
                }
                if (text == null || text.isBlank()) {
                    return JsonSerde.mapper().createObjectNode();
                }
                try {
                    return JsonSerde.mapper().readTree(text);
                } catch (JacksonException e) {
                    return JsonSerde.mapper().createObjectNode().put("raw", text);
                }
            }
        });
    }

    private void ensureConnected() {
        if (client != null && cachedTools != null) {
            return;
        }
        withRetry("mcp.connect", () -> {
            closeQuietly();
            var transport = HttpClientStreamableHttpTransport.builder(properties.mcpUrl())
                    .endpoint(properties.mcpEndpoint())
                    .httpRequestCustomizer((request, method, uri, body, context) ->
                            request.header("Authorization", "Bearer " + properties.mcpToken()))
                    .build();
            McpSyncClient created = McpClient.sync(transport)
                    .requestTimeout(properties.mcpTimeout())
                    .build();
            created.initialize();
            List<McpSchema.Tool> tools = List.copyOf(created.listTools().tools());
            this.client = created;
            this.cachedTools = tools;
            this.unhandledSupported = detectUnhandledSupport(tools);
            log.info("Connected to MCP server at {}{} ({} tools, unhandledFilter={})",
                    properties.mcpUrl(), properties.mcpEndpoint(), tools.size(), unhandledSupported);
            return tools;
        });
    }

    private <T> T withRetry(String operation, Supplier<T> action) {
        int maxAttempts = properties.maxRetries() + 1;
        Duration wait = properties.retryBackoff();
        RuntimeException lastFailure = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return action.get();
            } catch (McpToolException e) {
                if (!e.isTransientFailure()) {
                    throw e;
                }
                lastFailure = e;
            } catch (RuntimeException e) {
                lastFailure = McpToolException.transientFailure(operation, e.getMessage(), e);
            }
            // Drop the cached MCP session so the next attempt reconnects cleanly.
            synchronized (lock) {
                closeQuietly();
            }
            if (attempt < maxAttempts) {
                log.warn("MCP {} attempt {}/{} failed ({}); retrying in {} ms",
                        operation, attempt, maxAttempts, lastFailure.getMessage(), wait.toMillis());
                if (!wait.isZero()) {
                    try {
                        sleeper.sleep(wait);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw McpToolException.transientFailure(operation, "Interrupted while backing off", ie);
                    }
                    wait = wait.multipliedBy(2);
                }
            }
        }
        throw lastFailure;
    }

    private static boolean detectUnhandledSupport(List<McpSchema.Tool> tools) {
        return tools.stream()
                .filter(t -> "list_events".equals(t.name()))
                .findFirst()
                .map(McpSchema.Tool::inputSchema)
                .map(schema -> {
                    Object props = schema == null ? null : schema.get("properties");
                    return props instanceof Map<?, ?> map && map.containsKey("unhandled");
                })
                .orElse(false);
    }

    private static String extractText(CallToolResult result) {
        if (result == null || result.content() == null || result.content().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent text) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(text.text());
            }
        }
        return sb.toString();
    }

    private static String extractErrorMessage(String text) {
        if (text == null || text.isBlank()) {
            return "unknown MCP tool error";
        }
        try {
            JsonNode node = JsonSerde.mapper().readTree(text);
            JsonNode err = node.path("error");
            if (err.isString() && !err.asString().isBlank()) {
                return err.asString();
            }
        } catch (JacksonException ignored) {
            // Return raw text below.
        }
        return text;
    }

    private void closeQuietly() {
        McpSyncClient existing = this.client;
        this.client = null;
        this.cachedTools = null;
        this.unhandledSupported = false;
        if (existing != null) {
            try {
                existing.closeGracefully();
            } catch (RuntimeException e) {
                log.debug("Ignoring error while closing MCP client: {}", e.getMessage());
            }
        }
    }

    @Override
    @PreDestroy
    public void close() {
        synchronized (lock) {
            closeQuietly();
        }
    }
}
