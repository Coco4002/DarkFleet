package com.darkfleet.intelligence.api;

import com.darkfleet.intelligence.decisions.DailyBriefs;
import com.darkfleet.intelligence.read.Views.DailyBriefView;
import com.darkfleet.intelligence.web.Caller;
import com.darkfleet.intelligence.web.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/briefs")
@Tag(name = "Daily Briefs")
class BriefController {

    private final DailyBriefs briefs;

    BriefController(DailyBriefs briefs) {
        this.briefs = briefs;
    }

    @PostMapping
    @PreAuthorize(Access.PROPOSE)
    @Operation(summary = "Publish a daily operational brief. 201 when created; 200 with the existing brief when "
            + "the same requestId was sent before.")
    ResponseEntity<DailyBriefView> publish(@RequestBody DailyBriefs.BriefRequest request,
                                           Authentication authentication) {
        DailyBriefs.Published result = briefs.publish(request, Caller.of(authentication).name());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.brief());
    }

    @GetMapping
    @PreAuthorize(Access.READ)
    @Operation(summary = "Daily briefs, newest first")
    PageResult<DailyBriefView> list(@RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size) {
        return briefs.list(page, size);
    }

    @GetMapping("/{date}")
    @PreAuthorize(Access.READ)
    @Operation(summary = "Latest daily brief for a date (YYYY-MM-DD)")
    DailyBriefView getByDate(@PathVariable LocalDate date) {
        return briefs.getByDate(date);
    }
}
