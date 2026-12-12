package com.darkfleet.agent.core;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.baseline.RulesBaselineClassifier;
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
 * investigates up to {@code dailyBudget} with Gemini, leaves the rest to the rules-only baseline,
 * records exactly one idempotent outcome per detection, and publishes the daily brief.
 *
 * <p>A detection whose investigation or write fails gets no outcome: it stays unhandled and the next
 * run, whose window overlaps this one, tries it again.
 */
@Service
public class DailyInvestigationService {

    private static final Logger log = LoggerFactory.getLogger(DailyInvestigationService.class);
    static final int PAGE_SIZE = 100;
    /** After this many failures in a row Gemini is down or out of quota; asking on is pointless. */
    static final int MAX_FAILURES_IN_A_ROW = 3;

    private final AgentProperties properties;
    private final McpToolGateway gateway;
    private final CandidateRanker ranker;
    private final DetectionInvestigator investigator;
    private final OutcomeRecorder outcomeRecorder;
    private final RulesBaselineClassifier baseline;
    private final DailyBriefGenerator briefGenerator;
    private final Clock clock;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<DailyRunSummary> lastRun = new AtomicReference<>();

    // shortcut: what today's runs decided, so a rerun's brief covers the whole day; lost on restart,
    // read it back from Vessel Intelligence if reruns after a restart start to matter
    private LocalDate resultsDate;
    private final List<InvestigationResult> dayResults = new ArrayList<>();

    public DailyInvestigationService(AgentProperties properties,
                                     McpToolGateway gateway,
                                     CandidateRanker ranker,
                                     DetectionInvestigator investigator,
                                     OutcomeRecorder outcomeRecorder,
                                     RulesBaselineClassifier baseline,
                                     DailyBriefGenerator briefGenerator,
                                     Clock clock) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.ranker = Objects.requireNonNull(ranker, "ranker");
        this.investigator = Objects.requireNonNull(investigator, "investigator");
        this.outcomeRecorder = Objects.requireNonNull(outcomeRecorder, "outcomeRecorder");
        this.baseline = Objects.requireNonNull(baseline, "baseline");
        this.briefGenerator = Objects.requireNonNull(briefGenerator, "briefGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Scheduled(cron = "${darkfleet.agent.daily-cron}", zone = "Europe/Bucharest")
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
        int failed = 0;
        boolean briefPublished = false;
        String runError = null;

        try {
            List<DetectionCandidate> fetched = fetchCandidates(from, startedAt);
            fetchedCount = fetched.size();
            List<DetectionCandidate> candidates = new ArrayList<>();
            for (DetectionCandidate candidate : fetched) {
                try {
                    candidates.add(withRiskFlags(candidate));
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("No vessel profile for {}: {}", candidate.detectionId(), e.toString());
                }
            }
            List<DetectionCandidate> ranked = ranker.rank(candidates, startedAt);

            int failuresInARow = 0;
            for (int i = 0; i < ranked.size(); i++) {
                DetectionCandidate candidate = ranked.get(i);
                boolean useModel = i < properties.dailyBudget();
                if (useModel && failuresInARow >= MAX_FAILURES_IN_A_ROW) {
                    failed++;
                    continue;
                }
                try {
                    DetectionInvestigator.Analysis analysis = useModel
                            ? investigator.analyze(candidate, budget)
                            : new DetectionInvestigator.Analysis(
                                    baseline.classify(candidate, startedAt, coverageAtStart(candidate)), 0, true);
                    results.add(outcomeRecorder.record(runDate, candidate, analysis));
                    failuresInARow = 0;
                } catch (RuntimeException e) {
                    failed++;
                    failuresInARow++;
                    log.warn("No outcome for {}, left for the next run: {}", candidate.detectionId(), e.toString());
                }
            }

            if (!runDate.equals(resultsDate)) {
                resultsDate = runDate;
                dayResults.clear();
            }
            dayResults.addAll(results);
            // with nothing to report, an empty brief would replace the day's real one
            briefPublished = (!dayResults.isEmpty() || failed > 0)
                    && briefGenerator.generateAndPublish(runDate, startedAt, List.copyOf(dayResults), failed, budget);
        } catch (RuntimeException e) {
            runError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.error("Daily investigation run for {} failed: {}", runDate, runError, e);
        }

        int byBaseline = (int) results.stream().filter(InvestigationResult::baseline).count();
        int proposals = (int) results.stream().filter(r -> r.outcome() != Outcome.RECORD_ASSESSMENT).count();
        DailyRunSummary summary = new DailyRunSummary(
                runDate,
                startedAt,
                clock.instant(),
                fetchedCount,
                results.size() - byBaseline,
                byBaseline,
                proposals,
                results.size() - proposals,
                failed,
                budget.totalToolCalls(),
                briefPublished,
                List.copyOf(results),
                runError);

        log.info("Finished daily run for {}: fetched={}, investigated={}, baseline={}, proposals={}, assessments={}, failed={}, toolCalls={}, briefPublished={}",
                runDate, fetchedCount, summary.investigatedCount(), byBaseline, proposals, summary.assessmentsRecorded(),
                failed, budget.totalToolCalls(), briefPublished);
        return summary;
    }

    private DetectionCandidate withRiskFlags(DetectionCandidate candidate) {
        DetectionCandidate flagged = candidate.withProfile(gateway.getVesselProfile(candidate.mmsi()));
        return candidate.otherMmsi() == null
                ? flagged : flagged.withProfile(gateway.getVesselProfile(candidate.otherMmsi()));
    }

    private JsonNode coverageAtStart(DetectionCandidate candidate) {
        return candidate.latitude() == null || candidate.longitude() == null
                ? null : gateway.getCoverage(candidate.latitude(), candidate.longitude(), candidate.startedAt());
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
            if (!response.path("hasMore").asBoolean()) {
                break;
            }
        }
        return new ArrayList<>(unique.values());
    }
}
