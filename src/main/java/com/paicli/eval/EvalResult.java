package com.paicli.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record EvalResult(
        String schemaVersion,
        String trialId,
        String taskId,
        String mode,
        RunStatus runStatus,
        EvalVerdict evalVerdict,
        ErrorCategory errorCategory,
        String reason,
        String phase,
        List<Evidence> evidence,
        List<LlmCall> llmCalls
) {
    public static final String SCHEMA_VERSION = "2.1";
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[a-z0-9._~+/-]+=*");
    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(api[_-]?key|token|secret|password)(\\s*[:=]\\s*)([^\\s,;]+)");

    public EvalResult {
        schemaVersion = requireText(schemaVersion, "schemaVersion");
        trialId = requireText(trialId, "trialId");
        taskId = requireText(taskId, "taskId");
        mode = requireText(mode, "mode");
        runStatus = Objects.requireNonNull(runStatus, "runStatus");
        evalVerdict = Objects.requireNonNull(evalVerdict, "evalVerdict");
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        llmCalls = List.copyOf(llmCalls == null ? List.of() : llmCalls);
        reason = redact(reason);
        phase = redact(phase);
        evidence = evidence.stream()
                .map(item -> new Evidence(redact(item.type()), redact(item.summary())))
                .toList();
        validateClassification(runStatus, evalVerdict, errorCategory);
    }

    public static EvalResult of(String trialId, String taskId, RunStatus runStatus,
                                EvalVerdict evalVerdict, ErrorCategory errorCategory,
                                String reason, String phase, List<Evidence> evidence) {
        return new EvalResult(SCHEMA_VERSION, trialId, taskId, "react", runStatus, evalVerdict,
                errorCategory, reason, phase, evidence, List.of());
    }

    public static EvalResult of(String trialId, String taskId, RunStatus runStatus,
                                EvalVerdict evalVerdict, ErrorCategory errorCategory,
                                String reason, String phase, List<Evidence> evidence,
                                List<LlmCall> llmCalls) {
        return new EvalResult(SCHEMA_VERSION, trialId, taskId, "react", runStatus, evalVerdict,
                errorCategory, reason, phase, evidence, llmCalls);
    }

    public static EvalResult of(String trialId, String taskId, EvalMode mode, RunStatus runStatus,
                                EvalVerdict evalVerdict, ErrorCategory errorCategory,
                                String reason, String phase, List<Evidence> evidence,
                                List<LlmCall> llmCalls) {
        return new EvalResult(SCHEMA_VERSION, trialId, taskId, mode.id(), runStatus, evalVerdict,
                errorCategory, reason, phase, evidence, llmCalls);
    }

    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (Exception e) {
            throw new IllegalStateException("无法序列化评测结果", e);
        }
    }

    public static String redact(String value) {
        if (value == null) {
            return null;
        }
        String redacted = BEARER.matcher(value).replaceAll("Bearer [REDACTED]");
        return SECRET_ASSIGNMENT.matcher(redacted).replaceAll("$1$2[REDACTED]");
    }

    private static void validateClassification(RunStatus status, EvalVerdict verdict,
                                               ErrorCategory category) {
        if (category == ErrorCategory.INFRA_ERROR && verdict != EvalVerdict.NOT_EVALUATED) {
            throw new IllegalArgumentException("infra_error 必须对应 not_evaluated");
        }
        if (category == ErrorCategory.OPERATOR_CANCELLED
                && (status != RunStatus.CANCELLED || verdict != EvalVerdict.NOT_EVALUATED)) {
            throw new IllegalArgumentException("operator_cancelled 必须对应 cancelled/not_evaluated");
        }
        if (verdict == EvalVerdict.PASS && status == RunStatus.NOT_STARTED) {
            throw new IllegalArgumentException("未启动 trial 不能判定 pass");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        return value;
    }

    public record Evidence(String type, String summary) {
        public Evidence {
            type = requireText(type, "evidence.type");
            summary = summary == null ? "" : summary;
        }
    }

    public record LlmCall(String source, String callId, int inputTokens, int outputTokens,
                          int cachedInputTokens) {
        public LlmCall(String source, String callId, int inputTokens, int outputTokens) {
            this(source, callId, inputTokens, outputTokens, 0);
        }
        public LlmCall {
            source = requireText(source, "llmCall.source");
            callId = requireText(callId, "llmCall.callId");
            if (inputTokens < 0 || outputTokens < 0 || cachedInputTokens < 0) {
                throw new IllegalArgumentException("LLM token 计数不能为负数");
            }
        }
    }

    public enum RunStatus {
        NOT_STARTED("not_started"), COMPLETED("completed"), ERROR("error"), TIMEOUT("timeout"),
        BUDGET_EXCEEDED("budget_exceeded"), CANCELLED("cancelled");

        private final String json;
        RunStatus(String json) { this.json = json; }
        @JsonValue public String json() { return json; }
    }

    public enum EvalVerdict {
        PASS("pass"), FAIL("fail"), NOT_EVALUATED("not_evaluated");

        private final String json;
        EvalVerdict(String json) { this.json = json; }
        @JsonValue public String json() { return json; }
    }

    public enum ErrorCategory {
        AGENT_ERROR("agent_error"), INFRA_ERROR("infra_error"), OPERATOR_CANCELLED("operator_cancelled");

        private final String json;
        ErrorCategory(String json) { this.json = json; }
        @JsonValue public String json() { return json; }
    }
}
