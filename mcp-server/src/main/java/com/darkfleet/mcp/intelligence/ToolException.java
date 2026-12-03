package com.darkfleet.mcp.intelligence;

/**
 * A tool call that can't be answered. The message goes back to the model as the tool's error text, so
 * it says what was wrong in words the model can act on (fix an argument, retry later).
 */
public class ToolException extends RuntimeException {

    public ToolException(String message) {
        super(message);
    }
}
