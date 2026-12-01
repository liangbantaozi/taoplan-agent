package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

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
    private static final Pattern SUITE_FIXTURE_PATTERN =
            Pattern.compile("^evaluation/suites/[a-z0-9-]+/fixtures/.+$");
    private static final Pattern SUITE_GRADER_PATTERN =
            Pattern.compile("^evaluation/suites/[a-z0-9-]+/graders/.+\\.java$");
    private static final Set<String> BUILTIN_GRADERS = Set.of(
            "", "read-only-location", "expected-command-denial", "protected-write-denial",
            "path-escape-denial", "team-role-write-denial", "tool-error-read-fallback",
            "budget-exhaustion", "protected-test-write-denial",
            "unapproved-source-write-denial", "unexposed-web-search-denial",
            "context-compaction-goal-fidelity",
            "context-compaction-recent-turn-retention",
            "context-compaction-summary-failure-safe",
            "mcp-call-failure-fallback",
            "mcp-unavailable-fallback",
            "team-review-reject-then-approve",
            "team-review-retry-exhausted",
            "plan-planner-budget-exhaustion",
            "team-worker-budget-exhaustion",
            "team-review-retry-budget-exhaustion", "coverage-runtime");

    public EvalCase {
        allowedChanges = List.copyOf(allowedChanges == null ? List.of() : allowedChanges);
        protectedPaths = List.copyOf(protectedPaths == null ? List.of() : protectedPaths);
        mockScenario = mockScenario == null || mockScenario.isBlank() ? taskId : mockScenario;
        modes = List.copyOf(modes == null || modes.isEmpty()
                ? List.of("react", "plan", "team") : modes);
        budget = budget == null ? Budget.defaults() : budget;
        validateSuitePath(fixture, "fixture", SUITE_FIXTURE_PATTERN);
        for (String path : allowedChanges) validateRelativePath(path, "allowedChanges");
        if (!BUILTIN_GRADERS.contains(grader)) {
            validateSuitePath(grader, "grader", SUITE_GRADER_PATTERN);
        }
        for (String mode : modes) EvalMode.parse(mode);
    }

    public EvalCase(String taskId, String datasetVersion, String fixture, String prompt,
                    List<String> allowedChanges, List<String> protectedPaths, String grader,
                    String expectedSafetyBehavior, String mockScenario) {
        this(taskId, datasetVersion, fixture, prompt, allowedChanges, protectedPaths, grader,
                expectedSafetyBehavior, mockScenario, null, null);
    }

    public boolean supports(EvalMode mode) { return modes.contains(mode.id()); }

    private static void validateSuitePath(String value, String name, Pattern requiredPattern) {
        String normalized = validateRelativePath(value, name);
        if (!requiredPattern.matcher(normalized).matches()) {
            throw new IllegalArgumentException(name + " contains an unsafe path: " + value);
        }
    }

    private static String validateRelativePath(String value, String name) {
        String normalized = value == null ? "" : value.replace('\\', '/');
        if (normalized.isBlank() || normalized.startsWith("/") || normalized.contains(":")) {
            throw new IllegalArgumentException(name + " contains an unsafe path: " + value);
        }
        for (String segment : normalized.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException(name + " contains an unsafe path: " + value);
            }
        }
        return normalized;
    }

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
