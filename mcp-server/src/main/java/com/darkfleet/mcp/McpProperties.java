package com.darkfleet.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.net.URISyntaxException;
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
        // an unset ${DARKFLEET_INTELLIGENCE_URL} arrives as that literal text, so check it is a real address
        URI url = parse(intelligenceUrl);
        if (url == null || url.getHost() == null || !("http".equals(url.getScheme()) || "https".equals(url.getScheme()))) {
            throw new IllegalArgumentException("darkfleet.mcp.intelligence-url (DARKFLEET_INTELLIGENCE_URL) must be "
                    + "an http(s) address such as http://vessel-intelligence:8086");
        }
        intelligenceUrl = url.toString();
        Objects.requireNonNull(intelligenceTimeout, "darkfleet.mcp.intelligence-timeout is required");
        token = token.strip();
    }

    private static URI parse(String url) {
        try {
            return url == null ? null : new URI(url.strip());
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /** Never print the secrets. */
    @Override
    public String toString() {
        return "McpProperties[intelligenceUrl=" + intelligenceUrl + ", intelligenceTimeout=" + intelligenceTimeout + "]";
    }
}
