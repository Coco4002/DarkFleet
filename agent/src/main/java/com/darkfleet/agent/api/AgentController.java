package com.darkfleet.agent.api;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.core.DailyInvestigationService;
import com.darkfleet.agent.model.DailyRunSummary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/**
 * Administrative endpoints for inspecting agent status and triggering an investigation run on demand.
 */
@RestController
@RequestMapping("/api/v1/agent")
@PreAuthorize("hasRole('ADMIN')")
public class AgentController {

    public record AgentStatus(
            boolean running,
            boolean scheduleEnabled,
            String dailyCron,
            int dailyBudget,
            DailyRunSummary lastRun
    ) {
    }

    private final DailyInvestigationService service;
    private final AgentProperties properties;

    public AgentController(DailyInvestigationService service, AgentProperties properties) {
        this.service = service;
        this.properties = properties;
    }

    @GetMapping("/status")
    public AgentStatus status() {
        return new AgentStatus(
                service.isRunning(),
                properties.scheduleEnabled(),
                properties.dailyCron(),
                properties.dailyBudget(),
                service.lastRun().orElse(null)
        );
    }

    @PostMapping("/runs")
    public ResponseEntity<DailyRunSummary> triggerRun() {
        Optional<DailyRunSummary> summary = service.triggerRun();
        return summary.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).build());
    }
}
