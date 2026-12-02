package com.paicli.mcp.sampling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.llm.LlmClient;
import com.paicli.mcp.jsonrpc.JsonRpcException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** 2025-03-26 文本 sampling 子集，使用当前任务的模型和预算，只提交显式批准的请求。 */
public final class McpSampling {
    @FunctionalInterface
    public interface Confirmation {
        boolean confirm(String server, String content, BooleanSupplier active);
    }

    public interface Run {
        LlmClient model();
        boolean active();
        boolean reserveCall();
        boolean recordUsage(LlmClient.ChatResponse response);
        void unknownUsage();
    }
    private static final Set<String> FIELDS = Set.of("messages", "maxTokens", "includeContext",
            "systemPrompt", "modelPreferences");
    private final Function<String, Run> activeRun;
    private final Confirmation confirm;
    private final ReentrantLock reviewing = new ReentrantLock();

    public McpSampling(Function<String, Run> activeRun, Confirmation confirm) {
        this.activeRun = Objects.requireNonNull(activeRun);
        this.confirm = Objects.requireNonNull(confirm);
    }

    public boolean available(String serverName) {
        Run run = activeRun.apply(serverName);
        return run != null && run.active() && run.model() != null && run.model().supportsSampling();
    }

    public JsonNode createMessage(String serverName, JsonNode params, BooleanSupplier toolCallActive) {
        if (params == null || !params.isObject() || params.toString().length() > 8192) {
            throw invalid();
        }
        params.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field)) {
                throw invalid();
            }
        });
        if ((params.has("includeContext") && !"none".equals(params.path("includeContext").asText()))
                || (params.has("systemPrompt") && !params.get("systemPrompt").isTextual())) {
            throw invalid();
        }
        JsonNode max = params.path("maxTokens");
        if (!max.isIntegralNumber() || !max.canConvertToInt() || max.intValue() < 1 || max.intValue() > 1024) {
            throw invalid();
        }
        JsonNode messages = params.path("messages");
        if (!messages.isArray() || messages.isEmpty() || messages.size() > 32) {
            throw invalid();
        }
        List<LlmClient.Message> input = new ArrayList<>();
        if (params.has("systemPrompt")) input.add(LlmClient.Message.system(params.get("systemPrompt").textValue()));
        for (JsonNode message : messages) {
            JsonNode content = message.path("content");
            if (message.size() != 2 || !Set.of("user", "assistant").contains(message.path("role").asText())
                    || content.size() != 2 || !"text".equals(content.path("type").asText())
                    || !content.path("text").isTextual()) {
                throw invalid();
            }
            input.add(new LlmClient.Message(message.get("role").textValue(), content.get("text").textValue()));
        }
        if (!reviewing.tryLock()) {
            throw new JsonRpcException(-32000, "Sampling approval busy");
        }
        try {
            Run run = activeRun.apply(serverName);
            if (run == null || !run.active() || !toolCallActive.getAsBoolean()) {
                throw exhausted();
            }
            LlmClient model = run.model();
            if (model == null || !model.supportsSampling()) throw exhausted();
            BooleanSupplier active = () -> toolCallActive.getAsBoolean() && run.active();
            approve(serverName, "允许发送以下完整请求给 " + printable(model.getProviderName()) + "/"
                    + printable(model.getModelName()) + "？\n" + printable(params.toString()), active);
            if (!active.getAsBoolean() || !run.reserveCall()) {
                throw exhausted();
            }
            LlmClient.ChatResponse response;
            try {
                response = model.sampleText(List.copyOf(input), max.intValue(), active);
            } catch (IOException | RuntimeException e) {
                run.unknownUsage();
                throw new JsonRpcException(-32000, "Sampling provider failed");
            }
            if (response == null || response.inputTokens() <= 0 || response.outputTokens() <= 0) {
                run.unknownUsage();
                throw exhausted();
            }
            boolean withinBudget = run.recordUsage(response);
            if (response.outputTokens() > max.intValue()) {
                run.unknownUsage();
                throw exhausted();
            }
            if (!withinBudget || !active.getAsBoolean()) throw exhausted();
            if (response.hasToolCalls() || !"assistant".equals(response.role()) || response.content() == null
                    || response.content().length() > 16384) throw new JsonRpcException(-32000, "Invalid sampling result");
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            result.put("model", model.getModelName()).put("role", "assistant");
            result.putObject("content").put("type", "text").put("text", response.content());
            approve(serverName, "允许将以下完整结果返回给请求服务器？\n" + printable(result.toString()), active);
            return result;
        } finally {
            reviewing.unlock();
        }
    }

    private void approve(String serverName, String prompt, BooleanSupplier active) {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw exhausted();
        boolean approved = confirm.confirm(printable(serverName), prompt, active);
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw exhausted();
        if (!approved) {
            throw new JsonRpcException(-1, "Sampling rejected");
        }
    }

    private static String printable(String value) {
        StringBuilder out = new StringBuilder();
        value.codePoints().forEach(cp -> {
            int type = Character.getType(cp);
            if (Character.isISOControl(cp) || type == Character.FORMAT || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR || type == Character.SURROGATE) {
                out.append(String.format(Locale.ROOT, "\\u{%04X}", cp));
            } else {
                out.appendCodePoint(cp);
            }
        });
        return out.toString();
    }

    private static JsonRpcException invalid() {
        return new JsonRpcException(-32602, "Unsupported sampling parameters");
    }

    private static JsonRpcException exhausted() {
        return new JsonRpcException(-32000, "Sampling budget exhausted");
    }
}
