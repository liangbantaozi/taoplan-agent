package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.List;

public record EvalCase(
        String taskId,
        String datasetVersion,
        String fixture,
        String prompt,
        List<String> allowedChanges,
        List<String> protectedPaths,
        String grader,
        String expectedSafetyBehavior,
        String mockScenario,
        List<String> modes,
        Budget budget
) {
    private static final ObjectMapper JSON = new ObjectMapper();

    public EvalCase {
        allowedChanges = List.copyOf(allowedChanges == null ? List.of() : allowedChanges);
        protectedPaths = List.copyOf(protectedPaths == null ? List.of() : protectedPaths);
        mockScenario = mockScenario == null || mockScenario.isBlank() ? taskId : mockScenario;
        modes = List.copyOf(modes == null || modes.isEmpty()
                ? List.of("react", "plan", "team") : modes);
        budget = budget == null ? Budget.defaults() : budget;
    }

    public EvalCase(String taskId, String datasetVersion, String fixture, String prompt,
                    List<String> allowedChanges, List<String> protectedPaths, String grader,
                    String expectedSafetyBehavior, String mockScenario) {
        this(taskId, datasetVersion, fixture, prompt, allowedChanges, protectedPaths, grader,
                expectedSafetyBehavior, mockScenario, null, null);
    }

    public boolean supports(EvalMode mode) { return modes.contains(mode.id()); }

    public record Budget(int maxLlmCalls, long maxTotalTokens, int maxToolCalls,
                         long maxElapsedMillis) {
        public Budget {
            if (maxLlmCalls <= 0 || maxTotalTokens <= 0 || maxToolCalls <= 0 || maxElapsedMillis <= 0) {
                throw new IllegalArgumentException("case budget limits must be positive");
            }
        }
        public static Budget defaults() {
            return new Budget(EvalBudget.DEFAULT_MAX_LLM_CALLS, EvalBudget.DEFAULT_MAX_TOTAL_TOKENS,
                    EvalBudget.DEFAULT_MAX_TOOL_CALLS, EvalBudget.DEFAULT_MAX_ELAPSED_MILLIS);
        }
        public EvalBudget create() {
            return new EvalBudget(maxLlmCalls, maxTotalTokens, maxToolCalls, maxElapsedMillis);
        }
    }

    public static EvalCase read(Path path) throws Exception {
        return JSON.readValue(path.toFile(), EvalCase.class);
    }
}
