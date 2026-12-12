package com.darkfleet.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Configuration of the investigating agent. Every limit and connection parameter is required from
 * configuration ({@code application.yml} / {@code .env}); there are no hidden defaults in code.
 *
 * @param mcpUrl                   base URL of the DarkFleet MCP server (the agent never calls VI directly)
 * @param mcpEndpoint              Streamable HTTP endpoint path on the MCP server (normally {@code /mcp})
 * @param mcpToken                 bearer token sent to the MCP server ({@code DARKFLEET_MCP_TOKEN})
 * @param mcpTimeout               request timeout for each MCP call
 * @param scheduleEnabled          true to run the daily investigation on {@link #dailyCron}
 * @param dailyCron                UTC cron expression for the daily run (normally {@code 0 0 6 * * *})
 * @param lookback                 how far back each run fetches unhandled detections; longer than a day, because a detection
 *                                 appears an hour or more after it started, and failed ones are tried again
 * @param dailyBudget              maximum detections investigated by the LLM per run (rest go to the baseline)
 * @param maxPages                 maximum pages of {@code list_events} read per run
 * @param maxToolCallsPerDetection maximum MCP read tool calls allowed while investigating one detection
 * @param maxToolCallsPerRun       hard cap on total MCP read tool calls across an entire run
 * @param maxRetries               bounded retries on transient MCP or model failures
 * @param retryBackoff             initial wait before retrying a transient failure (doubles each attempt)
 * @param minModelCallInterval     minimum spacing between Gemini requests to stay within free-tier RPM limits
 */
@ConfigurationProperties("darkfleet.agent")
public record AgentProperties(
        String mcpUrl,
        String mcpEndpoint,
        String mcpToken,
        Duration mcpTimeout,
        boolean scheduleEnabled,
        String dailyCron,
        Duration lookback,
        int dailyBudget,
        int maxPages,
        int maxToolCallsPerDetection,
        int maxToolCallsPerRun,
        int maxRetries,
        Duration retryBackoff,
        Duration minModelCallInterval
) {

    public AgentProperties {
        requireHttpUrl(mcpUrl, "darkfleet.agent.mcp-url (DARKFLEET_MCP_URL)");
        requireText(mcpEndpoint, "darkfleet.agent.mcp-endpoint");
        requireText(mcpToken, "darkfleet.agent.mcp-token (DARKFLEET_MCP_TOKEN)");
        requirePositive(mcpTimeout, "darkfleet.agent.mcp-timeout");
        requireText(dailyCron, "darkfleet.agent.daily-cron");
        requirePositive(lookback, "darkfleet.agent.lookback");
        requirePositive(dailyBudget, "darkfleet.agent.daily-budget");
        requirePositive(maxPages, "darkfleet.agent.max-pages");
        requirePositive(maxToolCallsPerDetection, "darkfleet.agent.max-tool-calls-per-detection");
        requirePositive(maxToolCallsPerRun, "darkfleet.agent.max-tool-calls-per-run");
        if (maxRetries < 0) {
            throw new IllegalArgumentException("darkfleet.agent.max-retries must be 0 or more");
        }
        requireNonNegative(retryBackoff, "darkfleet.agent.retry-backoff");
        requireNonNegative(minModelCallInterval, "darkfleet.agent.min-model-call-interval");
    }

    private static void requireText(String value, String name) {
        // an unset ${VARIABLE} arrives as that literal text
        if (value == null || value.isBlank() || value.startsWith("${")) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    private static void requireHttpUrl(String value, String name) {
        requireText(value, name);
        URI url = URI.create(value);
        if (url.getHost() == null || !("http".equals(url.getScheme()) || "https".equals(url.getScheme()))) {
            throw new IllegalArgumentException(name + " must be an http(s) address such as http://mcp-server:8090");
        }
    }

    private static void requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name + " is required");
        if (value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireNonNegative(Duration value, String name) {
        Objects.requireNonNull(value, name + " is required");
        if (value.isNegative()) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
