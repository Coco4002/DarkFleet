package com.darkfleet.agent.core;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.core.Ordered;

/**
 * Spaces out every request to the model. It sits inside Spring AI's tool loop, so it also sees the
 * requests that follow each tool call, and ends the loop if the model never stops calling tools.
 */
class PacingAdvisor implements CallAdvisor {

    private final RunBudget budget;
    private final int maxRequests;
    private int requests;

    PacingAdvisor(RunBudget budget, int maxRequests) {
        this.budget = budget;
        this.maxRequests = maxRequests;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        if (++requests > maxRequests) {
            throw new IllegalStateException("The model kept calling tools after " + maxRequests + " requests");
        }
        budget.paceModelCall();
        return chain.nextCall(request);
    }

    @Override
    public String getName() {
        return "Model request pacing";
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 1;
    }
}
