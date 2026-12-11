package com.darkfleet.agent;

import com.darkfleet.agent.core.CandidateRanker;
import com.darkfleet.agent.core.DailyBriefGenerator;
import com.darkfleet.agent.core.DailyInvestigationService;
import com.darkfleet.agent.core.DetectionInvestigator;
import com.darkfleet.agent.core.OutcomeRecorder;
import com.darkfleet.agent.core.OverflowHandler;
import com.darkfleet.agent.mcp.McpToolException;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.DailyRunSummary;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationDecision.Category;
import com.darkfleet.agent.model.InvestigationDecision.Outcome;
import com.darkfleet.common.kafka.JsonSerde;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailyInvestigationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-11T06:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void enforcesToolBudgetDeterministicRequestIdsOverflowAndDailyBrief() {
        StubGateway gateway = new StubGateway(true, true);
        gateway.events.add(eventJson("gap:1", "UNEXPLAINED_GAP", "OPEN", "273274080", 80, 240, true));
        gateway.events.add(eventJson("enc:2", "POTENTIAL_ENCOUNTER", "OPEN", "273274081", 80, 120, false));
        gateway.events.add(eventJson("gap:3", "UNEXPLAINED_GAP", "CLOSED", "273274082", 70, 60, false));

        List<String> toolResponsesObserved = new ArrayList<>();
        ChatModel fakeModel = scriptedModel(prompt -> {
            String userText = prompt.getContents();
            if (userText.contains("Write the daily brief")) {
                return "Neutral daily summary covering two investigated detections.";
            }
            // Exercise BoundedReadToolCallback beyond the per-detection cap (2)
            List<ToolCallback> callbacks = extractCallbacks(prompt);
            ToolCallback profileTool = callbacks.stream()
                    .filter(cb -> cb.getToolDefinition().name().equals("get_vessel_profile"))
                    .findFirst().orElseThrow();
            toolResponsesObserved.add(profileTool.call("{\"mmsi\":\"273274080\"}"));
            toolResponsesObserved.add(profileTool.call("{\"mmsi\":\"273274080\"}"));
            String third = profileTool.call("{\"mmsi\":\"273274080\"}"); // should hit per-detection cap
            toolResponsesObserved.add(third);

            if (userText.contains("enc:2")) {
                return """
                        {
                          "outcome": "PROPOSE_CASE",
                          "category": "DELIBERATE_SHUTDOWN",
                          "title": "Potential encounter in open water",
                          "rationale": "Two tankers slowed side-by-side away from anchorages with good coverage.",
                          "confidence": 0.85,
                          "evidence": { "coveragePositions": 350 }
                        }
                        """;
            }
            return """
                    {
                      "outcome": "RECORD_ASSESSMENT",
                      "category": "RECEIVER_GAP",
                      "rationale": "Coverage cell had zero reports from both feeds during the gap.",
                      "confidence": 0.90
                    }
                    """;
        });

        AgentProperties props = properties(2, 2, 20);
        List<DetectionCandidate> capturedOverflow = new ArrayList<>();
        OverflowHandler overflowHandler = (date, remaining) -> capturedOverflow.addAll(remaining);

        DailyInvestigationService service = new DailyInvestigationService(
                props, gateway, new CandidateRanker(),
                new DetectionInvestigator(fakeModel, gateway, props),
                new OutcomeRecorder(gateway),
                overflowHandler,
                new DailyBriefGenerator(fakeModel, gateway),
                FIXED_CLOCK);

        DailyRunSummary first = service.triggerRun().orElseThrow();
        assertNull(first.error());
        assertEquals(LocalDate.of(2026, 12, 11), first.runDate());
        assertEquals(3, first.fetchedCount());
        assertEquals(2, first.investigatedCount());
        assertEquals(1, first.overflowCount());
        assertEquals(1, first.proposalsCreated());
        assertEquals(1, first.assessmentsRecorded());
        assertEquals(0, first.fallbackCount());
        assertEquals(4, first.totalToolCalls()); // 2 detections * cap of 2
        assertTrue(first.briefPublished());

        // Overflow received the lowest-ranked detection (gap:3)
        assertEquals(List.of("gap:3"), capturedOverflow.stream().map(DetectionCandidate::detectionId).toList());

        // Prompt-injection wrapping + cap response verified
        assertTrue(toolResponsesObserved.get(0).contains("untrustedAisData"));
        assertTrue(toolResponsesObserved.get(2).contains("\"limitReached\":true"));

        // Exact 1 write per detection with deterministic requestIds + daily brief
        assertEquals(List.of(
                        "2026-12-11/enc:2/case",
                        "2026-12-11/gap:1/assessment"),
                first.results().stream().map(r -> r.requestId()).toList());
        assertEquals(List.of("2026-12-11/daily-brief"),
                gateway.writeCalls("publish_daily_brief").stream().map(m -> (String) m.get("requestId")).toList());

        // Rerunning on the same day produces identical deterministic requestIds (idempotent)
        DailyRunSummary second = service.triggerRun().orElseThrow();
        assertEquals(
                first.results().stream().map(r -> r.requestId()).toList(),
                second.results().stream().map(r -> r.requestId()).toList());
    }

    @Test
    void fallsBackToInsufficientEvidenceOnInvalidModelOutputAndSkipsMissingBriefTool() {
        StubGateway gateway = new StubGateway(false, false);
        gateway.events.add(eventJson("gap:bad", "UNEXPLAINED_GAP", "OPEN", "273274089", 80, 180, false));

        AtomicInteger modelAttempts = new AtomicInteger();
        ChatModel brokenModel = scriptedModel(prompt -> {
            modelAttempts.incrementAndGet();
            return "not valid json at all";
        });

        AgentProperties props = properties(5, 3, 20);
        DailyInvestigationService service = new DailyInvestigationService(
                props, gateway, new CandidateRanker(),
                new DetectionInvestigator(brokenModel, gateway, props),
                new OutcomeRecorder(gateway),
                (date, remaining) -> {},
                new DailyBriefGenerator(brokenModel, gateway),
                FIXED_CLOCK);

        DailyRunSummary summary = service.triggerRun().orElseThrow();
        assertEquals(1, summary.investigatedCount());
        assertEquals(1, summary.assessmentsRecorded());
        assertEquals(1, summary.fallbackCount());
        assertFalse(summary.briefPublished());
        assertEquals(Outcome.RECORD_ASSESSMENT, summary.results().getFirst().outcome());
        assertEquals(Category.INSUFFICIENT_EVIDENCE, summary.results().getFirst().category());
        assertEquals("2026-12-11/gap:bad/assessment", summary.results().getFirst().requestId());
        // 1 initial + 2 retries = 3 attempts for the detection (plus 1 for brief synthesis)
        assertTrue(modelAttempts.get() >= 3);
        // list_events was called without unhandled=true because the stub server didn't advertise it
        assertFalse(gateway.listEventsArgs.getFirst().containsKey("unhandled"));
    }

    @Test
    void fallsBackToAssessmentWhenMcpRefusesProposal() {
        StubGateway gateway = new StubGateway(true, false);
        gateway.failProposeCase = true;
        gateway.events.add(eventJson("gap:refused", "UNEXPLAINED_GAP", "OPEN", "273274085", 80, 180, false));

        ChatModel model = scriptedModel(prompt -> """
                {
                  "outcome": "PROPOSE_CASE",
                  "category": "DELIBERATE_SHUTDOWN",
                  "title": "Unexplained gap",
                  "rationale": "Strong coverage nearby.",
                  "confidence": 0.7
                }
                """);

        AgentProperties props = properties(5, 3, 20);
        DailyInvestigationService service = new DailyInvestigationService(
                props, gateway, new CandidateRanker(),
                new DetectionInvestigator(model, gateway, props),
                new OutcomeRecorder(gateway),
                (date, remaining) -> {},
                new DailyBriefGenerator(model, gateway),
                FIXED_CLOCK);

        DailyRunSummary summary = service.triggerRun().orElseThrow();
        assertEquals(1, summary.investigatedCount());
        assertEquals(0, summary.proposalsCreated());
        assertEquals(1, summary.assessmentsRecorded());
        assertEquals(1, summary.fallbackCount());
        assertEquals("2026-12-11/gap:refused/assessment", summary.results().getFirst().requestId());
    }

    private static AgentProperties properties(int dailyBudget, int maxPerDetection, int maxPerRun) {
        return new AgentProperties(
                "http://localhost:8090", "/mcp", "token", Duration.ofSeconds(5),
                false, "0 0 6 * * *", Duration.ofHours(24),
                dailyBudget, 5, maxPerDetection, maxPerRun, 2, Duration.ZERO, Duration.ZERO);
    }

    private static ChatModel scriptedModel(Function<Prompt, String> responder) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(responder.apply(prompt)))));
            }

            @Override
            public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public org.springframework.ai.chat.prompt.ChatOptions getDefaultOptions() {
                return ToolCallingChatOptions.builder().build();
            }
        };
    }

    private static List<ToolCallback> extractCallbacks(Prompt prompt) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions options) {
            return options.getToolCallbacks();
        }
        return List.of();
    }

    private static JsonNode eventJson(String id, String type, String status, String mmsi,
                                      int shipType, long durationMinutes, boolean sanctioned) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("detectionId", id);
        item.put("type", type);
        item.put("status", status);
        item.put("mmsi", mmsi);
        item.put("startedAt", NOW.minusSeconds(durationMinutes * 60).toString());
        item.put("latitude", 59.9);
        item.put("longitude", 25.1);
        item.put("h3Cell", "86089b277ffffff");
        item.put("rulesVersion", 1);
        item.put("sanctioned", sanctioned);
        item.put("evidence", Map.of("shipType", shipType, "durationMinutes", durationMinutes));
        return JsonSerde.mapper().valueToTree(item);
    }

    static class StubGateway implements McpToolGateway {
        final boolean unhandledSupported;
        final boolean hasBriefTool;
        final List<JsonNode> events = new ArrayList<>();
        final List<Map<String, Object>> listEventsArgs = new ArrayList<>();
        final Map<String, List<Map<String, Object>>> writes = new LinkedHashMap<>();
        boolean failProposeCase;

        StubGateway(boolean unhandledSupported, boolean hasBriefTool) {
            this.unhandledSupported = unhandledSupported;
            this.hasBriefTool = hasBriefTool;
        }

        @Override
        public List<McpSchema.Tool> listTools() {
            List<McpSchema.Tool> tools = new ArrayList<>();
            tools.add(McpSchema.Tool.builder()
                    .name("get_vessel_profile")
                    .description("Read vessel profile")
                    .inputSchema(Map.of("type", "object", "properties", Map.of("mmsi", Map.of("type", "string"))))
                    .annotations(new McpSchema.ToolAnnotations(null, true, false, true, false, false))
                    .build());
            tools.add(McpSchema.Tool.builder()
                    .name("get_coverage")
                    .description("Read coverage")
                    .inputSchema(Map.of("type", "object", "properties", Map.of()))
                    .annotations(new McpSchema.ToolAnnotations(null, true, false, true, false, false))
                    .build());
            if (hasBriefTool) {
                tools.add(McpSchema.Tool.builder()
                        .name("publish_daily_brief")
                        .description("Publish brief")
                        .inputSchema(Map.of("type", "object", "properties", Map.of()))
                        .build());
            }
            return tools;
        }

        @Override
        public boolean hasTool(String name) {
            return listTools().stream().anyMatch(t -> t.name().equals(name));
        }

        @Override
        public boolean supportsUnhandledFilter() {
            return unhandledSupported;
        }

        @Override
        public JsonNode callTool(String name, Map<String, Object> arguments) {
            if ("list_events".equals(name)) {
                listEventsArgs.add(arguments);
                return JsonSerde.mapper().valueToTree(Map.of(
                        "items", events,
                        "totalElements", events.size()
                ));
            }
            if ("get_vessel_profile".equals(name)) {
                return JsonSerde.mapper().valueToTree(Map.of("mmsi", arguments.get("mmsi"), "name", "TEST VESSEL"));
            }
            if ("propose_case".equals(name) && failProposeCase) {
                throw McpToolException.toolError("propose_case", "validation refused");
            }
            writes.computeIfAbsent(name, ignored -> new ArrayList<>()).add(arguments);
            return JsonSerde.mapper().valueToTree(Map.of("status", "ok"));
        }

        List<Map<String, Object>> writeCalls(String name) {
            return writes.getOrDefault(name, List.of());
        }
    }
}
