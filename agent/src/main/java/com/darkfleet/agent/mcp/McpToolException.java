package com.darkfleet.agent.mcp;

/**
 * Failure when invoking a tool on the DarkFleet MCP server.
 * Distinguishes application-level tool errors ({@code isError=true}, not retryable) from transport
 * or availability failures (retryable up to the configured limit).
 */
public class McpToolException extends RuntimeException {

    private final String toolName;
    private final boolean transientFailure;

    private McpToolException(String toolName, String message, boolean transientFailure, Throwable cause) {
        super(message, cause);
        this.toolName = toolName;
        this.transientFailure = transientFailure;
    }

    public static McpToolException toolError(String toolName, String message) {
        return new McpToolException(toolName, toolName + " failed: " + message, false, null);
    }

    public static McpToolException transientFailure(String toolName, String message, Throwable cause) {
        return new McpToolException(toolName, toolName + " transport failure: " + message, true, cause);
    }

    public String toolName() {
        return toolName;
    }

    public boolean isTransientFailure() {
        return transientFailure;
    }
}
