package com.darkfleet.agent.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Summary of one daily investigation run (returned by the admin status/trigger API and logged).
 */
public record DailyRunSummary(
        LocalDate runDate,
        Instant startedAt,
        Instant finishedAt,
        int fetchedCount,
        int investigatedCount,
        int overflowCount,
        int proposalsCreated,
        int assessmentsRecorded,
        int fallbackCount,
        int totalToolCalls,
        boolean briefPublished,
        List<InvestigationResult> results,
        String error
) {
}
