package com.darkfleet.agent;

import com.darkfleet.agent.mcp.McpToolGateway;
import com.darkfleet.common.kafka.JsonSerde;
import com.darkfleet.security.ApiKeyAuthenticationFilter;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.ai.google.genai.api-key=test-gemini-key",
        "darkfleet.agent.mcp-url=http://localhost:8090",
        "darkfleet.agent.mcp-token=test-mcp-token",
        "darkfleet.agent.schedule-enabled=false",
        "darkfleet.agent.retry-backoff=0s",
        "darkfleet.agent.min-model-call-interval=0s",
        "darkfleet.security.api-clients[0].name=admin",
        "darkfleet.security.api-clients[0].key=test-admin-key",
        "darkfleet.security.api-clients[0].roles[0]=ADMIN",
        "darkfleet.security.api-clients[1].name=internal",
        "darkfleet.security.api-clients[1].key=test-service-key",
        "darkfleet.security.api-clients[1].roles[0]=SERVICE"
})
@AutoConfigureMockMvc
class AgentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private McpToolGateway gateway;

    @Test
    void theApiIsDescribedInOpenApi() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/agent/runs'].post.responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/agent/status'].get").exists());
    }

    @Test
    void healthIsPublicAndAdminEndpointsRequireAdminRole() throws Exception {
        when(gateway.listEvents(any(), any(), anyInt(), anyInt(), anyBoolean()))
                .thenReturn(JsonSerde.mapper().valueToTree(Map.of("items", List.of(), "hasMore", false)));
        when(chatModel.call(any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("No detections.")))));

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/agent/status"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/agent/status")
                        .header(ApiKeyAuthenticationFilter.HEADER, "test-service-key"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/agent/status")
                        .header(ApiKeyAuthenticationFilter.HEADER, "test-admin-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running").value(false))
                .andExpect(jsonPath("$.dailyBudget").value(30));

        mockMvc.perform(post("/api/v1/agent/runs")
                        .header(ApiKeyAuthenticationFilter.HEADER, "test-service-key"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/agent/runs")
                        .header(ApiKeyAuthenticationFilter.HEADER, "test-admin-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fetchedCount").value(0))
                .andExpect(jsonPath("$.investigatedCount").value(0));
    }
}
