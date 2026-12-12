package com.darkfleet.agent.api;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.core.DailyInvestigationService;
import com.darkfleet.agent.model.DailyRunSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Investigating agent", description = "Status of the daily investigation and a run on demand (admin, X-Api-Key)")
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

    @Operation(summary = "Schedule, daily budget and the result of the last run")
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

    @Operation(summary = "Run the daily investigation now; answers when the run has finished")
    @ApiResponse(responseCode = "200", description = "The finished run")
    @ApiResponse(responseCode = "409", description = "A run is already in progress")
    @PostMapping("/runs")
    public ResponseEntity<DailyRunSummary> triggerRun() {
        Optional<DailyRunSummary> summary = service.triggerRun();
        return summary.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).build());
    }
}
