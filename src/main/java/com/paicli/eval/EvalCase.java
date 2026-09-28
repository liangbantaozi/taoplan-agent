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
        String mockScenario
) {
    private static final ObjectMapper JSON = new ObjectMapper();

    public EvalCase {
        allowedChanges = List.copyOf(allowedChanges == null ? List.of() : allowedChanges);
        protectedPaths = List.copyOf(protectedPaths == null ? List.of() : protectedPaths);
        mockScenario = mockScenario == null || mockScenario.isBlank() ? taskId : mockScenario;
    }

    public static EvalCase read(Path path) throws Exception {
        return JSON.readValue(path.toFile(), EvalCase.class);
    }
}
