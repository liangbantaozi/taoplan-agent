package com.paicli.trace;

import com.paicli.plan.ExecutionPlan;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class RunTraceCollector {
    private ActiveRun current;
    private RunTraceSnapshot latest = RunTraceSnapshot.empty();

    public synchronized void startRun(String mode, String input) {
        current = new ActiveRun(mode, input);
    }

    public synchronized void recordStep(String label) {
        if (current != null) {
            current.stepCount++;
        }
    }

    public synchronized void recordLlmCall(String source, int inputTokens, int outputTokens, int cachedTokens) {
        if (current == null) {
            return;
        }
        current.llmCallCount++;
        current.inputTokens += Math.max(0, inputTokens);
        current.outputTokens += Math.max(0, outputTokens);
        current.cachedTokens += Math.max(0, cachedTokens);
        current.llmEvents.add(new LlmTraceEvent(
                normalize(source),
                "llm-" + current.llmCallCount,
                Math.max(0, inputTokens),
                Math.max(0, outputTokens),
                Math.max(0, cachedTokens)));
    }

    public synchronized void recordPlan(ExecutionPlan plan, ExecutionPlan.ValidationResult validation) {
        recordPlanMetrics(PlanTraceMetrics.from(plan, validation));
    }

    public synchronized void recordPlanMetrics(PlanTraceMetrics metrics) {
        if (current == null || metrics == null) {
            return;
        }
        current.planValid = metrics.planValid();
        current.taskCount = metrics.taskCount();
        current.dependencyCount = metrics.dependencyCount();
        current.parallelBatchCount = metrics.parallelBatchCount();
    }

    public synchronized void recordToolEvent(String toolName, String role, String permissionLevel,
                                             String outcome, long latencyMs, boolean timedOut) {
        if (current == null) {
            return;
        }
        current.toolCallCount++;
        current.toolEvents.add(new ToolTraceEvent(
                normalize(toolName),
                normalize(role),
                normalize(permissionLevel),
                normalize(outcome),
                Math.max(0, latencyMs),
                timedOut));
        if (timedOut || "error".equals(outcome)) {
            current.errors.add(normalize(toolName) + ": " + normalize(outcome));
        }
    }

    public synchronized void recordPolicyEvent(String type, String toolName, String role,
                                               String permissionLevel, String outcome,
                                               String reason, long latencyMs) {
        if (current == null) {
            return;
        }
        current.policyEvents.add(new PolicyTraceEvent(
                normalize(type),
                normalize(toolName),
                normalize(role),
                normalize(permissionLevel),
                normalize(outcome),
                normalize(reason),
                Math.max(0, latencyMs)));
        if ("deny".equals(outcome) || "error".equals(outcome)) {
            current.errors.add(normalize(type) + " " + normalize(toolName) + ": " + normalize(reason));
        }
    }

    public synchronized void finishRun(boolean success, String error) {
        if (current == null) {
            return;
        }
        latest = current.snapshot(success, error);
        current = null;
    }

    public synchronized RunTraceSnapshot latestSnapshot() {
        if (current != null) {
            return current.snapshot(false, "运行中");
        }
        return latest;
    }

    private static String normalize(String value) {
        return value == null ? "" : value;
    }

    private static String preview(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String singleLine = input.replace("\r\n", " ")
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
                .replaceAll(" {2,}", " ");
        return singleLine.length() <= 160 ? singleLine : singleLine.substring(0, 157) + "...";
    }

    private static final class ActiveRun {
        private final String runId = UUID.randomUUID().toString();
        private final String mode;
        private final String inputPreview;
        private final Instant startedAt = Instant.now();
        private int stepCount;
        private int toolCallCount;
        private int llmCallCount;
        private int inputTokens;
        private int outputTokens;
        private int cachedTokens;
        private Boolean planValid;
        private int taskCount;
        private int dependencyCount;
        private int parallelBatchCount;
        private final List<ToolTraceEvent> toolEvents = new ArrayList<>();
        private final List<LlmTraceEvent> llmEvents = new ArrayList<>();
        private final List<PolicyTraceEvent> policyEvents = new ArrayList<>();
        private final List<String> errors = new ArrayList<>();

        private ActiveRun(String mode, String input) {
            this.mode = normalize(mode);
            this.inputPreview = preview(input);
        }

        private RunTraceSnapshot snapshot(boolean success, String error) {
            Instant endedAt = Instant.now();
            List<String> snapshotErrors = new ArrayList<>(errors);
            String normalizedError = error == null ? "" : error.trim();
            if (!normalizedError.isEmpty() && !"运行中".equals(normalizedError)) {
                snapshotErrors.add(normalizedError);
            }
            return new RunTraceSnapshot(
                    runId,
                    mode,
                    inputPreview,
                    startedAt.toString(),
                    endedAt.toString(),
                    success,
                    stepCount,
                    toolCallCount,
                    llmCallCount,
                    inputTokens,
                    outputTokens,
                    cachedTokens,
                    Math.max(0, endedAt.toEpochMilli() - startedAt.toEpochMilli()),
                    normalizedError,
                    planValid,
                    taskCount,
                    dependencyCount,
                    parallelBatchCount,
                    llmEvents,
                    toolEvents,
                    policyEvents,
                    snapshotErrors);
        }
    }
}
