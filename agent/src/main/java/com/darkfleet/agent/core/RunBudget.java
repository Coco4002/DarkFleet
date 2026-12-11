package com.darkfleet.agent.core;

import com.darkfleet.agent.AgentProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Enforces hard tool-call caps (per detection and across a full run) and minimum spacing between
 * Gemini calls so the agent stays inside free-tier rate limits.
 */
public class RunBudget {

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final int maxToolCallsPerDetection;
    private final int maxToolCallsPerRun;
    private final Duration minModelCallInterval;
    private final Clock clock;
    private final Sleeper sleeper;

    private final Map<String, Integer> perDetectionCalls = new HashMap<>();
    private int totalToolCalls;
    private Instant lastModelCallAt;

    public RunBudget(AgentProperties properties, Clock clock) {
        this(properties.maxToolCallsPerDetection(),
                properties.maxToolCallsPerRun(),
                properties.minModelCallInterval(),
                clock,
                duration -> Thread.sleep(duration.toMillis()));
    }

    public RunBudget(int maxToolCallsPerDetection, int maxToolCallsPerRun,
                     Duration minModelCallInterval, Clock clock, Sleeper sleeper) {
        this.maxToolCallsPerDetection = maxToolCallsPerDetection;
        this.maxToolCallsPerRun = maxToolCallsPerRun;
        this.minModelCallInterval = Objects.requireNonNull(minModelCallInterval, "minModelCallInterval");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public synchronized boolean tryConsumeToolCall(String detectionId) {
        int usedForDetection = perDetectionCalls.getOrDefault(detectionId, 0);
        if (totalToolCalls >= maxToolCallsPerRun || usedForDetection >= maxToolCallsPerDetection) {
            return false;
        }
        totalToolCalls++;
        perDetectionCalls.put(detectionId, usedForDetection + 1);
        return true;
    }

    public synchronized int toolCallsUsedFor(String detectionId) {
        return perDetectionCalls.getOrDefault(detectionId, 0);
    }

    public synchronized int totalToolCalls() {
        return totalToolCalls;
    }

    public synchronized boolean hasRunToolBudgetRemaining() {
        return totalToolCalls < maxToolCallsPerRun;
    }

    /** Waits if necessary so consecutive Gemini calls are at least {@code minModelCallInterval} apart. */
    public synchronized void paceModelCall() {
        if (!minModelCallInterval.isZero() && lastModelCallAt != null) {
            Instant now = clock.instant();
            Duration elapsed = Duration.between(lastModelCallAt, now);
            Duration remaining = minModelCallInterval.minus(elapsed);
            if (!remaining.isNegative() && !remaining.isZero()) {
                try {
                    sleeper.sleep(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while pacing model calls", e);
                }
            }
        }
        lastModelCallAt = clock.instant();
    }
}
