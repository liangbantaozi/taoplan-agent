package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EvalContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void serializesIndependentRunVerdictAndErrorFields() throws Exception {
        EvalResult result = EvalResult.of("trial-1", "tiny-java-fix",
                EvalResult.RunStatus.ERROR, EvalResult.EvalVerdict.PASS,
                EvalResult.ErrorCategory.AGENT_ERROR,
                "expected robustness error", "grader",
                List.of(new EvalResult.Evidence("policy", "expected denial")),
                List.of(new EvalResult.LlmCall("mock-agent", "call-1", 7, 1)));

        JsonNode json = JSON.readTree(result.toJson());

        assertEquals("2.1", json.path("schemaVersion").asText());
        assertEquals(0, json.path("llmCalls").get(0).path("cachedInputTokens").asInt());
        assertEquals("react", json.path("mode").asText());
        assertEquals("error", json.path("runStatus").asText());
        assertEquals("pass", json.path("evalVerdict").asText());
        assertEquals("agent_error", json.path("errorCategory").asText());
        assertEquals("mock-agent", json.path("llmCalls").get(0).path("source").asText());
        assertEquals("call-1", json.path("llmCalls").get(0).path("callId").asText());
    }

    @Test
    void summaryUsesOnlyPassAndFailAsDenominator() {
        List<EvalResult> results = List.of(
                result("pass", EvalResult.RunStatus.COMPLETED, EvalResult.EvalVerdict.PASS, null),
                result("fail", EvalResult.RunStatus.COMPLETED, EvalResult.EvalVerdict.FAIL,
                        EvalResult.ErrorCategory.AGENT_ERROR),
                result("infra", EvalResult.RunStatus.ERROR, EvalResult.EvalVerdict.NOT_EVALUATED,
                        EvalResult.ErrorCategory.INFRA_ERROR),
                result("cancel", EvalResult.RunStatus.CANCELLED, EvalResult.EvalVerdict.NOT_EVALUATED,
                        EvalResult.ErrorCategory.OPERATOR_CANCELLED),
                result("review", EvalResult.RunStatus.ERROR, EvalResult.EvalVerdict.NOT_EVALUATED, null),
                result("waiting", EvalResult.RunStatus.NOT_STARTED,
                        EvalResult.EvalVerdict.NOT_EVALUATED, null));

        EvalSummary summary = EvalSummary.from(results);

        assertEquals(6, summary.totalTrials());
        assertEquals(5, summary.startedTrials());
        assertEquals(2, summary.validTrials());
        assertEquals(1, summary.passedTrials());
        assertEquals(1, summary.failedTrials());
        assertEquals(1, summary.infraErrorTrials());
        assertEquals(1, summary.operatorCancelledTrials());
        assertEquals(1, summary.unclassifiedTrials());
        assertEquals(1, summary.notStartedTrials());
        assertEquals(0.5, summary.passRate());
        assertNull(EvalSummary.from(List.of()).passRate());
    }

    @Test
    void enforcesClassificationRulesAndRedactsEvidence() {
        assertThrows(IllegalArgumentException.class, () -> result("bad",
                EvalResult.RunStatus.ERROR, EvalResult.EvalVerdict.PASS,
                EvalResult.ErrorCategory.INFRA_ERROR));

        EvalResult result = EvalResult.of("trial-secret", "task",
                EvalResult.RunStatus.COMPLETED, EvalResult.EvalVerdict.FAIL, null,
                "Authorization: Bearer abc.def and api_key=secret-value", "grader",
                List.of(new EvalResult.Evidence("log", "password: hunter2")));

        assertFalse(result.toJson().contains("abc.def"));
        assertFalse(result.toJson().contains("secret-value"));
        assertFalse(result.toJson().contains("hunter2"));
    }

    private EvalResult result(String id, EvalResult.RunStatus status,
                              EvalResult.EvalVerdict verdict, EvalResult.ErrorCategory category) {
        return EvalResult.of(id, "task", status, verdict, category, null, null, List.of());
    }
}
