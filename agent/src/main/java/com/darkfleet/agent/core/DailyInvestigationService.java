package com.darkfleet.agent.core;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.DailyRunSummary;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.agent.model.InvestigationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Orchestrates the daily investigation run: fetches unhandled detections over MCP, ranks them,
 * investigates up to {@code dailyBudget} with Gemini, records exactly one idempotent outcome per
 * detection, hands the overflow to {@link OverflowHandler}, and publishes the daily brief.
 */
@Service
public class DailyInvestigationService {

    private static final Logger log = LoggerFactory.getLogger(DailyInvestigationService.class);
    static final int PAGE_SIZE = 100;

    private final AgentProperties properties;
    private final McpToolGateway gateway;
    private final CandidateRanker ranker;
    private final DetectionInvestigator investigator;
    private final OutcomeRecorder outcomeRecorder;
    private final OverflowHandler overflowHandler;
    private final DailyBriefGenerator briefGenerator;
    private final Clock clock;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<DailyRunSummary> lastRun = new AtomicReference<>();

    public DailyInvestigationService(AgentProperties properties,
                                     McpToolGateway gateway,
                                     CandidateRanker ranker,
                                     DetectionInvestigator investigator,
                                     OutcomeRecorder outcomeRecorder,
                                     OverflowHandler overflowHandler,
                                     DailyBriefGenerator briefGenerator,
                                     Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.ranker = Objects.requireNonNull(ranker, "ranker");
        this.investigator = Objects.requireNonNull(investigator, "investigator");
        this.outcomeRecorder = Objects.requireNonNull(outcomeRecorder, "outcomeRecorder");
        this.overflowHandler = Objects.requireNonNull(overflowHandler, "overflowHandler");
        this.briefGenerator = Objects.requireNonNull(briefGenerator, "briefGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Scheduled(cron = "${darkfleet.agent.daily-cron}", zone = "UTC")
    public void scheduledRun() {
        if (!properties.scheduleEnabled()) {
            return;
        }
        if (triggerRun().isEmpty()) {
            log.warn("Skipping scheduled daily run because a previous run is still active");
        }
    }

    /** Triggers a run now if none is active; returns empty if another run is already in progress. */
    public Optional<DailyRunSummary> triggerRun() {
        if (!running.compareAndSet(false, true)) {
            return Optional.empty();
        }
        try {
            LocalDate runDate = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
            DailyRunSummary summary = executeRun(runDate, new RunBudget(properties, clock));
            lastRun.set(summary);
            return Optional.of(summary);
        } finally {
            running.set(false);
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public Optional<DailyRunSummary> lastRun() {
        return Optional.ofNullable(lastRun.get());
    }

    DailyRunSummary executeRun(LocalDate runDate, RunBudget budget) {
        Instant startedAt = clock.instant();
        Instant from = startedAt.minus(properties.lookback());
        log.info("Starting daily investigation run for {} (lookback {}..{}, budget={})",
                runDate, from, startedAt, properties.dailyBudget());

        List<InvestigationResult> results = new ArrayList<>();
        int fetchedCount = 0;
        int overflowCount = 0;
        boolean briefPublished = false;
        String runError = null;

        try {
            List<DetectionCandidate> fetched = fetchCandidates(from, startedAt);
            fetchedCount = fetched.size();
            List<DetectionCandidate> ranked = ranker.rank(fetched, startedAt);

            int investigateLimit = Math.min(properties.dailyBudget(), ranked.size());
            List<DetectionCandidate> toInvestigate = ranked.subList(0, investigateLimit);
            List<DetectionCandidate> overflow = ranked.subList(investigateLimit, ranked.size());
            overflowCount = overflow.size();

            for (DetectionCandidate candidate : toInvestigate) {
                DetectionInvestigator.Analysis analysis = investigator.analyze(candidate, budget);
                InvestigationResult recorded = outcomeRecorder.record(runDate, candidate, analysis);
                results.add(recorded);
            }

            if (!overflow.isEmpty()) {
                overflowHandler.handleOverflow(runDate, List.copyOf(overflow));
            }

            briefPublished = briefGenerator.generateAndPublish(runDate, fetchedCount, overflowCount, results, budget);
        } catch (RuntimeException e) {
            runError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.error("Daily investigation run for {} failed: {}", runDate, runError, e);
        }

        int proposals = (int) results.stream().filter(r -> r.outcome() != Outcome.RECORD_ASSESSMENT).count();
        int assessments = results.size() - proposals;
        int fallbacks = (int) results.stream().filter(InvestigationResult::fallback).count();
        Instant finishedAt = clock.instant();

        DailyRunSummary summary = new DailyRunSummary(
                runDate,
                startedAt,
                finishedAt,
                fetchedCount,
                results.size(),
                overflowCount,
                proposals,
                assessments,
                fallbacks,
                budget.totalToolCalls(),
                briefPublished,
                List.copyOf(results),
                runError);

        log.info("Finished daily run for {}: fetched={}, investigated={}, overflow={}, proposals={}, assessments={}, fallbacks={}, toolCalls={}, briefPublished={}",
                runDate, fetchedCount, results.size(), overflowCount, proposals, assessments, fallbacks,
                budget.totalToolCalls(), briefPublished);
        return summary;
    }

    private List<DetectionCandidate> fetchCandidates(Instant from, Instant to) {
        Map<String, DetectionCandidate> unique = new LinkedHashMap<>();
        for (int page = 0; page < properties.maxPages(); page++) {
            JsonNode response = gateway.listEvents(from, to, page, PAGE_SIZE, true);
            JsonNode items = response.path("items");
            if (!items.isArray() || items.isEmpty()) {
                break;
            }
            for (JsonNode item : items) {
                DetectionCandidate candidate = DetectionCandidate.fromJson(item);
                unique.putIfAbsent(candidate.detectionId(), candidate);
            }
            int returned = items.size();
            long totalElements = response.path("totalElements").asLong(-1L);
            if (returned < PAGE_SIZE || (totalElements >= 0 && (long) (page + 1) * PAGE_SIZE >= totalElements)) {
                break;
            }
        }
        return new ArrayList<>(unique.values());
    }
}
