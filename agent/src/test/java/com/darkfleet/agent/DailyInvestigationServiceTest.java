package com.darkfleet.agent;

import com.darkfleet.agent.baseline.BaselineProperties;
import com.darkfleet.agent.baseline.RulesBaselineClassifier;
import com.darkfleet.agent.core.CandidateRanker;
import com.darkfleet.agent.core.DailyBriefGenerator;
import com.darkfleet.agent.core.DailyInvestigationService;
import com.darkfleet.agent.core.DetectionInvestigator;
import com.darkfleet.agent.core.OutcomeRecorder;
import com.darkfleet.agent.core.RunBudget;
import com.darkfleet.agent.mcp.McpToolException;
import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.agent.model.DailyRunSummary;
import com.darkfleet.agent.model.DetectionCandidate;
import com.darkfleet.agent.model.InvestigationResult;
import com.darkfleet.common.kafka.JsonSerde;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DailyInvestigationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-11T06:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void investigatesTheMostImportantWithinBudgetAndLeavesTheRestToTheRules() {
        StubGateway gateway = new StubGateway();
        gateway.events.add(eventJson("gap:long", "UNEXPLAINED_GAP", "273274080", 80, 300));
        gateway.events.add(eventJson("gap:sanctioned", "UNEXPLAINED_GAP", "273274081", 70, 90));
        gateway.events.add(eventJson("gap:short", "UNEXPLAINED_GAP", "273274082", 70, 80));
        gateway.sanctionedMmsi = "273274081";

        ChatModel model = scriptedModel(prompt -> prompt.getContents().contains("gap:sanctioned") ? CASE : ASSESSMENT);
        DailyRunSummary run = service(gateway, model, 2, 6).triggerRun().orElseThrow();

        assertNull(run.error());
        assertEquals(List.of("2026-12-11/gap:sanctioned/case", "2026-12-11/gap:long/assessment",
                "2026-12-11/gap:short/assessment"), run.results().stream().map(InvestigationResult::requestId).toList());
        assertEquals(List.of(false, false, true), run.results().stream().map(InvestigationResult::baseline).toList());
        assertEquals(2, run.investigatedCount());
        assertEquals(1, run.baselineCount());
        assertEquals(true, gateway.listEventsArgs.getFirst().get("unhandled"));

        Map<String, Object> brief = gateway.writeCalls("publish_daily_brief").getFirst();
        assertEquals("2026-12-11/daily-brief/2026-12-11T06:00:00Z", brief.get("requestId"));
        Map<?, ?> stats = (Map<?, ?>) brief.get("stats");
        assertEquals(1, stats.get("proposals"));
        assertEquals(2, stats.get("assessments"));
        assertEquals(1, stats.get("baseline"));
    }

    @Test
    void aFailedWriteLeavesOnlyThatDetectionForTheNextRun() {
        StubGateway gateway = new StubGateway();
        gateway.events.add(eventJson("gap:1", "UNEXPLAINED_GAP", "273274080", 80, 300));
        gateway.events.add(eventJson("gap:2", "UNEXPLAINED_GAP", "273274082", 70, 90));
        gateway.failProposeCase = true;

        ChatModel model = scriptedModel(prompt -> prompt.getContents().contains("gap:1") ? CASE : ASSESSMENT);
        DailyRunSummary run = service(gateway, model, 5, 6).triggerRun().orElseThrow();

        assertNull(run.error());
        assertEquals(1, run.failedCount());
        assertEquals(List.of("gap:2"), run.results().stream().map(InvestigationResult::detectionId).toList());
        assertEquals(List.of("gap:2"), gateway.writeCalls("record_assessment").stream().map(a -> a.get("detectionId")).toList());
        assertTrue(run.briefPublished());
    }

    @Test
    void whenTheModelIsDownNothingIsDismissedAndItIsNotAskedForEveryDetection() {
        StubGateway gateway = new StubGateway();
        for (int i = 0; i < 6; i++) {
            gateway.events.add(eventJson("gap:" + i, "UNEXPLAINED_GAP", "27327408" + i, 80, 180));
        }
        AtomicInteger requests = new AtomicInteger();
        ChatModel down = scriptedModel(prompt -> {
            requests.incrementAndGet();
            throw new IllegalStateException("429 quota exceeded");
        });
        DailyRunSummary run = service(gateway, down, 5, 6).triggerRun().orElseThrow();

        assertEquals(5, run.failedCount());
        assertEquals(1, run.baselineCount()); // beyond the budget, as on any day
        assertEquals(1, gateway.writeCalls("record_assessment").size());
        assertEquals(3 * 3 + 1, requests.get()); // three detections, three attempts each, and the brief
    }

    @Test
    void theToolLoopIsPacedCappedAndGetsToolDataMarkedAsUntrusted() {
        StubGateway gateway = new StubGateway();
        List<Duration> waits = new ArrayList<>();
        AgentProperties props = properties(1, 2);
        RunBudget budget = new RunBudget(2, 20, Duration.ofSeconds(5), FIXED_CLOCK, waits::add);
        List<String> toolAnswers = new ArrayList<>();
        ChatModel model = scriptedChat(prompt -> {
            prompt.getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                    .map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream())
                    .forEach(r -> toolAnswers.add(r.responseData()));
            return toolAnswers.stream().anyMatch(a -> a.contains("limitReached"))
                    ? new AssistantMessage(ASSESSMENT) : askForProfile();
        });

        DetectionCandidate candidate = DetectionCandidate.fromJson(
                eventJson("gap:1", "UNEXPLAINED_GAP", "273274080", 80, 300));
        DetectionInvestigator.Analysis analysis = new DetectionInvestigator(model, gateway, props).analyze(candidate, budget);

        assertEquals(2, analysis.toolCallsUsed());
        assertTrue(toolAnswers.getFirst().contains("untrustedAisData"));
        assertEquals(3, waits.size()); // four requests: one per tool round and the answer

        ChatModel neverAnswers = scriptedChat(prompt -> askForProfile());
        assertThrows(IllegalStateException.class, () -> new DetectionInvestigator(neverAnswers, gateway, props)
                .analyze(candidate, new RunBudget(2, 20, Duration.ZERO, FIXED_CLOCK, waits::add)));
    }

    @Test
    void theOtherVesselsWatchlistEntryIsNotTakenForTheDetectionsOwn() {
        DetectionCandidate candidate = DetectionCandidate.fromJson(
                eventJson("enc:1", "POTENTIAL_ENCOUNTER", "273274080", 80, 300));
        String profile = "{\"mmsi\":\"%s\",\"watchlist\":[{\"active\":true}]}";
        assertTrue(candidate.withProfile(JsonSerde.mapper().readTree(profile.formatted("273274080"))).watchlisted());
        DetectionCandidate other = candidate.withProfile(JsonSerde.mapper().readTree(profile.formatted("273274099")));
        assertFalse(other.watchlisted());
        assertTrue(other.listed());
    }

    @Test
    void aRunWithNothingToReportPublishesNoBrief() {
        StubGateway gateway = new StubGateway();
        DailyRunSummary run = service(gateway, mock(ChatModel.class), 5, 6).triggerRun().orElseThrow();
        assertNull(run.error());
        assertFalse(run.briefPublished());
    }

    @Test
    void joinsAnAnswerSentInSeveralParts() {
        ChatResponse parts = new ChatResponse(List.of(
                new Generation(new AssistantMessage(ASSESSMENT.substring(0, 40))),
                new Generation(new AssistantMessage(ASSESSMENT.substring(40)))));
        ChatModel model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(model.getDefaultOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenReturn(parts);

        StubGateway gateway = new StubGateway();
        gateway.events.add(eventJson("gap:1", "UNEXPLAINED_GAP", "273274080", 80, 300));
        DailyRunSummary run = service(gateway, model, 5, 6).triggerRun().orElseThrow();
        assertEquals(0, run.failedCount());
        assertEquals("Thin coverage.", run.results().getFirst().rationale());
    }

    private static final String CASE = """
            {"outcome": "PROPOSE_CASE", "category": "DELIBERATE_SHUTDOWN", "title": "Unexplained gap",
             "rationale": "Strong coverage nearby.", "confidence": 0.7}""";
    private static final String ASSESSMENT = """
            {"outcome": "RECORD_ASSESSMENT", "category": "RECEIVER_GAP", "rationale": "Thin coverage."}""";

    private static AssistantMessage askForProfile() {
        return AssistantMessage.builder().toolCalls(List.of(new AssistantMessage.ToolCall(
                "call-1", "function", "get_vessel_profile", "{\"mmsi\":\"273274080\"}"))).build();
    }

    private static DailyInvestigationService service(StubGateway gateway, ChatModel model, int dailyBudget, int maxPerDetection) {
        AgentProperties props = properties(dailyBudget, maxPerDetection);
        return new DailyInvestigationService(props, gateway, new CandidateRanker(),
                new DetectionInvestigator(model, gateway, props), new OutcomeRecorder(gateway),
                new RulesBaselineClassifier(new BaselineProperties(100, 3, 0.35, 35.0, 180, 240, 0.4, 0.75, 0.60)),
                new DailyBriefGenerator(model, gateway), FIXED_CLOCK);
    }

    private static AgentProperties properties(int dailyBudget, int maxPerDetection) {
        return new AgentProperties(
                "http://localhost:8090", "/mcp", "token", Duration.ofSeconds(5),
                false, "0 0 6 * * *", Duration.ofHours(48),
                dailyBudget, 5, maxPerDetection, 100, 2, Duration.ZERO, Duration.ZERO);
    }

    private static ChatModel scriptedModel(Function<Prompt, String> responder) {
        return scriptedChat(prompt -> new AssistantMessage(responder.apply(prompt)));
    }

    private static ChatModel scriptedChat(Function<Prompt, AssistantMessage> responder) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(responder.apply(prompt))));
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

    private static JsonNode eventJson(String id, String type, String mmsi, int shipType, long durationMinutes) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("detectionId", id);
        item.put("type", type);
        item.put("status", "OPEN");
        item.put("mmsi", mmsi);
        item.put("startedAt", NOW.minusSeconds(durationMinutes * 60).toString());
        item.put("latitude", 59.9);
        item.put("longitude", 25.1);
        item.put("h3Cell", "86089b277ffffff");
        item.put("rulesVersion", 1);
        item.put("evidence", Map.of("shipType", shipType, "durationMinutes", durationMinutes));
        return JsonSerde.mapper().valueToTree(item);
    }

    static class StubGateway implements McpToolGateway {
        final List<JsonNode> events = new ArrayList<>();
        final List<Map<String, Object>> listEventsArgs = new ArrayList<>();
        final Map<String, List<Map<String, Object>>> writes = new LinkedHashMap<>();
        boolean failProposeCase;
        String sanctionedMmsi;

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
            return tools;
        }

        @Override
        public JsonNode callTool(String name, Map<String, Object> arguments) {
            if ("list_events".equals(name)) {
                listEventsArgs.add(arguments);
                return JsonSerde.mapper().valueToTree(Map.of(
                        "items", events,
                        "hasMore", false
                ));
            }
            if ("get_vessel_profile".equals(name)) {
                return JsonSerde.mapper().valueToTree(Map.of("mmsi", arguments.get("mmsi"), "listings",
                        arguments.get("mmsi").equals(sanctionedMmsi) ? List.of(Map.of("topics", List.of("sanction"))) : List.of()));
            }
            if ("get_coverage".equals(name)) {
                return JsonSerde.mapper().readTree("{\"centerCell\":\"a\",\"cells\":[{\"h3Cell\":\"a\",\"windowPositionsBySource\":{\"AISSTREAM\":20}}]}");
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
