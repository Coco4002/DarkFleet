package com.darkfleet.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

/**
 * @param token               the bearer token MCP clients must send; at least 32 characters
 * @param intelligenceUrl     base URL of Vessel Intelligence
 * @param intelligenceApiKey  the internal service key (role SERVICE: read and propose, never approve)
 * @param intelligenceTimeout connect and request timeout for each call to Vessel Intelligence
 */
@ConfigurationProperties("darkfleet.mcp")
public record McpProperties(String token, String intelligenceUrl, String intelligenceApiKey,
                            Duration intelligenceTimeout) {

    static final int MIN_TOKEN_LENGTH = 32;

    public McpProperties {
        if (token == null || token.isBlank() || token.strip().length() < MIN_TOKEN_LENGTH) {
            throw new IllegalArgumentException("darkfleet.mcp.token (DARKFLEET_MCP_TOKEN) is required, at least "
                    + MIN_TOKEN_LENGTH + " characters; generate one with: openssl rand -hex 32");
        }
        if (intelligenceApiKey == null || intelligenceApiKey.isBlank()) {
            throw new IllegalArgumentException(
                    "darkfleet.mcp.intelligence-api-key (DARKFLEET_INTERNAL_API_KEY) is required");
        }
        Objects.requireNonNull(intelligenceUrl, "darkfleet.mcp.intelligence-url is required");
        Objects.requireNonNull(intelligenceTimeout, "darkfleet.mcp.intelligence-timeout is required");
        token = token.strip();
    }

    /** Never print the secrets. */
    @Override
    public String toString() {
        return "McpProperties[intelligenceUrl=" + intelligenceUrl + ", intelligenceTimeout=" + intelligenceTimeout + "]";
    }
}
