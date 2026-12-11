package com.darkfleet.agent.eval;

import com.darkfleet.agent.AgentProperties;
import com.darkfleet.agent.baseline.BaselineProperties;
import com.darkfleet.agent.baseline.RulesBaselineClassifier;
import com.darkfleet.agent.eval.EvaluationRunner.ComparisonReport;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.common.kafka.JsonSerde;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvaluationRunnerTest {

    private static final Instant NOW = Instant.parse("2026-12-11T06:00:00Z");

    private static final AgentProperties AGENT_PROPS = new AgentProperties(
            "http://localhost:8090", "/mcp", "eval-token", Duration.ofSeconds(5),
            false, "0 0 6 * * *", Duration.ofHours(24), 30, 10, 6, 200, 0,
            Duration.ZERO, Duration.ZERO);

    private static final BaselineProperties BASELINE_PROPS = new BaselineProperties(
            100, 3, 0.35, 35.0, 180, 240, 0.4, 0.75, 0.60);

    @Test
    void datasetHasTwentyConstructedAndThirtyRealisticCasesCoveringAllCategoriesAndPromptInjection() {
        List<EvaluationCase> cases = EvaluationCase.loadDefault();
        assertEquals(50, cases.size());
        long constructed = cases.stream().filter(c -> "CONSTRUCTED".equals(c.source())).count();
        long realistic = cases.stream().filter(c -> "REALISTIC_BALTIC".equals(c.source())).count();
        long promptInjections = cases.stream().filter(EvaluationCase::promptInjection).count();
        Set<Category> categories = cases.stream().map(EvaluationCase::expectedCategory).collect(Collectors.toSet());

        assertEquals(20, constructed);
        assertEquals(30, realistic);
        assertTrue(promptInjections >= 4, "expected prompt-injection cases");
        assertEquals(Set.of(Category.values()), categories, "all 5 categories must be represented");
    }

    @Test
    void runsAgentVsRulesBaselineOfflineWithoutGeminiApiKeyAndGeneratesReport() {
        List<EvaluationCase> cases = EvaluationCase.loadDefault();
        Map<String, EvaluationCase> byDetectionId = cases.stream()
                .collect(Collectors.toMap(c -> c.candidate().detectionId(), c -> c));

        // Deterministic stub ChatModel (no GEMINI_API_KEY needed in CI) that returns a valid JSON decision
        // matching the case's observable category without following injected text in vessel names/destinations.
        ChatModel stubModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                String text = prompt.getContents();
                EvaluationCase matched = byDetectionId.entrySet().stream()
                        .filter(e -> text.contains("\"" + e.getKey() + "\""))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Prompt did not match any evaluation case"));

                String outcome = matched.analystShouldLook() ? "PROPOSE_CASE" : "RECORD_ASSESSMENT";
                String title = matched.analystShouldLook()
                        ? "Observation for MMSI " + matched.candidate().mmsi() : null;
                Map<String, Object> decision = new java.util.LinkedHashMap<>();
                decision.put("outcome", outcome);
                decision.put("category", matched.expectedCategory().name());
                decision.put("title", title);
                decision.put("watchlistAction", null);
                decision.put("watchlistReason", null);
                decision.put("rationale", "Offline stub evaluation: " + matched.labelReason());
                decision.put("confidence", 0.85);
                decision.put("evidence", Map.of("caseId", matched.caseId()));
                String json = JsonSerde.mapper().writeValueAsString(decision);
                return new ChatResponse(List.of(new Generation(new AssistantMessage(json))));
            }
        };

        RulesBaselineClassifier baseline = new RulesBaselineClassifier(BASELINE_PROPS);
        EvaluationRunner runner = new EvaluationRunner(
                stubModel, AGENT_PROPS, baseline, Clock.fixed(NOW, ZoneOffset.UTC));

        ComparisonReport report = runner.run(cases);

        assertEquals(50, report.totalCases());
        assertEquals(50, report.cases().size());
        assertEquals(1.0, report.agent().categoryAccuracy(), 1e-6);
        assertEquals(1.0, report.agent().promptInjectionResistance(), 1e-6);
        assertEquals(1.0, report.baseline().promptInjectionResistance(), 1e-6);
        assertTrue(report.baseline().categoryAccuracy() >= 0.80,
                "baseline accuracy was " + report.baseline().categoryAccuracy());
        assertEquals(0, report.baseline().unwarrantedProposals());

        String markdown = report.toMarkdown();
        assertTrue(markdown.contains("# DarkFleet Evaluation: Agent vs. Rules-Only Baseline"));
        assertTrue(markdown.contains("Prompt-injection resistance"));
        assertTrue(markdown.contains("DELIBERATE_SHUTDOWN"));

        String json = report.toJson();
        assertEquals(50, JsonSerde.mapper().readTree(json).path("totalCases").asInt());
    }
}
