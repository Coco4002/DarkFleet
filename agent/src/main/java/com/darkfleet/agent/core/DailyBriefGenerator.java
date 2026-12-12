package com.darkfleet.agent.core;

import com.darkfleet.agent.mcp.McpToolException;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.agent.model.InvestigationResult;
import com.darkfleet.common.kafka.JsonSerde;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Synthesizes a concise, neutral daily brief from the day's investigation results and publishes it
 * via the MCP server's {@code publish_daily_brief} tool.
 */
@Component
public class DailyBriefGenerator {

    private static final Logger log = LoggerFactory.getLogger(DailyBriefGenerator.class);

    private static final String BRIEF_SYSTEM_PROMPT = """
            You write DarkFleet's daily Baltic Sea AIS operations brief for maritime analysts.
            Write 1 to 2 short, neutral paragraphs summarizing what was reviewed today, which detections were
            proposed for analyst review, and how many were assessed as routine or coverage-related.
            In the figures, "investigated" were examined by the agent, "baseline" by fixed rules, and "failed"
            are left for the next run.
            Never claim wrongdoing, sanctions evasion, or deliberate intent; treat all detections as
            observations for analyst review. Return plain text only (no markdown headings).
            """;

    private final ChatClient chatClient;
    private final McpToolGateway gateway;

    public DailyBriefGenerator(ChatModel chatModel, McpToolGateway gateway) {
        this.chatClient = ChatClient.builder(Objects.requireNonNull(chatModel, "chatModel")).build();
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    public boolean generateAndPublish(LocalDate runDate, Instant runStartedAt, List<InvestigationResult> results, int failed,
                                      RunBudget budget) {
        Map<String, Object> stats = buildStats(results, failed);
        List<Map<String, Object>> highlights = buildHighlights(results);
        String summary = synthesizeSummary(runDate, results, stats, highlights, budget);

        // one brief per run: a rerun adds a newer one for the date
        String requestId = runDate + "/daily-brief/" + runStartedAt;
        try {
            gateway.publishDailyBrief(runDate, summary, highlights, stats, requestId);
            log.info("Published daily brief for {} (requestId={})", runDate, requestId);
            return true;
        } catch (McpToolException e) {
            log.warn("Failed to publish daily brief for {}: {}", runDate, e.getMessage());
            return false;
        }
    }

    private String synthesizeSummary(LocalDate runDate, List<InvestigationResult> results, Map<String, Object> stats,
                                     List<Map<String, Object>> highlights, RunBudget budget) {
        if (results.isEmpty()) {
            return deterministicSummary(runDate, stats);
        }
        try {
            budget.paceModelCall();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("briefDate", runDate.toString());
            payload.put("stats", stats);
            payload.put("highlights", highlights);
            String response = DetectionInvestigator.text(chatClient.prompt()
                    .system(BRIEF_SYSTEM_PROMPT)
                    .user("Write the daily brief from these verified figures:\n"
                            + JsonSerde.mapper().writeValueAsString(payload))
                    .call()
                    .chatResponse());
            if (!response.isBlank()) {
                return response.strip();
            }
        } catch (RuntimeException e) {
            log.warn("Falling back to deterministic daily brief text for {}: {}", runDate, e.getMessage());
        }
        return deterministicSummary(runDate, stats);
    }

    private static String deterministicSummary(LocalDate runDate, Map<String, Object> stats) {
        return "Daily AIS review for " + runDate + ": "
                + stats.get("investigated") + " detection(s) investigated by the agent and "
                + stats.get("baseline") + " checked by fixed rules; "
                + stats.get("proposals") + " proposal(s) queued for analyst review, "
                + stats.get("assessments") + " recorded as needing no action, "
                + stats.get("failed") + " left for the next run.";
    }

    static Map<String, Object> buildStats(List<InvestigationResult> results, int failed) {
        int proposals = 0;
        int assessments = 0;
        int baseline = 0;
        Map<String, Integer> byType = new TreeMap<>();
        Map<String, Integer> byOutcome = new TreeMap<>();
        Map<String, Integer> byCategory = new TreeMap<>();
        for (InvestigationResult r : results) {
            if (r.outcome() == Outcome.RECORD_ASSESSMENT) {
                assessments++;
            } else {
                proposals++;
            }
            if (r.baseline()) {
                baseline++;
            }
            byType.merge(r.type().name(), 1, Integer::sum);
            byOutcome.merge(r.outcome().name(), 1, Integer::sum);
            byCategory.merge(r.category().name(), 1, Integer::sum);
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("investigated", results.size() - baseline);
        stats.put("baseline", baseline);
        stats.put("proposals", proposals);
        stats.put("assessments", assessments);
        stats.put("failed", failed);
        stats.put("byType", byType);
        stats.put("byOutcome", byOutcome);
        stats.put("byCategory", byCategory);
        return stats;
    }

    static List<Map<String, Object>> buildHighlights(List<InvestigationResult> results) {
        return results.stream()
                .filter(r -> r.outcome() != Outcome.RECORD_ASSESSMENT)
                .sorted(Comparator.comparing(InvestigationResult::baseline))
                .limit(10)
                .map(r -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("detectionId", r.detectionId());
                    item.put("mmsi", r.mmsi());
                    item.put("type", r.type().name());
                    item.put("outcome", r.outcome().name());
                    item.put("category", r.category().name());
                    if (r.title() != null) {
                        item.put("title", r.title());
                    }
                    item.put("rationale", r.rationale());
                    return item;
                })
                .toList();
    }
}
