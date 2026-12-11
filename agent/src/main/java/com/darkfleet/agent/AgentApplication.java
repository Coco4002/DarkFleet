package com.darkfleet.agent;

import com.darkfleet.agent.core.OverflowHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class AgentApplication {

    private static final Logger log = LoggerFactory.getLogger(AgentApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }

    /** The service's notion of now; tests replace it. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Default overflow handler until the rules-only baseline classifier is wired in as a bean.
     */
    @Bean
    @ConditionalOnMissingBean(OverflowHandler.class)
    OverflowHandler loggingOverflowHandler() {
        return (runDate, remaining) -> log.info(
                "Daily run {} left {} detection(s) beyond dailyBudget for the rules baseline",
                runDate, remaining.size());
    }
}
