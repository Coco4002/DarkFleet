package com.darkfleet.mcp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/**
 * DarkFleet's remote MCP server: tools for the investigating agent to read what Vessel Intelligence
 * knows and to propose changes an analyst then approves. It holds no data and calls no language model;
 * every tool is a call to Vessel Intelligence's REST API.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class McpServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpServerApplication.class, args);
    }

    /** The server's notion of now (default track window); tests replace it. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
