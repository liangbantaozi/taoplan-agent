package com.paicli.agent;

import com.paicli.context.ContextProfile;
import com.paicli.llm.LlmClient;
import com.paicli.memory.MemoryEntry;
import com.paicli.memory.TokenBudget;

import java.util.ArrayList;
import java.util.List;

record StepHandoff(String userTask, List<AgentOrchestrator.ExecutionStep> dependencies) {
    private static final String MARKER = "\n[...中间内容已截断...]\n";
    private static final String EVIDENCE_END = "。Worker 结果：";

    static StepHandoff forStep(String userTask, List<AgentOrchestrator.ExecutionStep> steps,
                               AgentOrchestrator.ExecutionStep current) {
        List<AgentOrchestrator.ExecutionStep> dependencies = new ArrayList<>();
        for (String id : current.dependencies()) {
            steps.stream().filter(step -> id.equals(step.id())).findFirst().ifPresent(dependencies::add);
        }
        return new StepHandoff(userTask, List.copyOf(dependencies));
    }

    static int available(List<LlmClient.Message> history, List<LlmClient.Tool> tools, int window) {
        int inputLimit = Math.min(ContextProfile.custom(window, 1).compressionTriggerTokens(),
                window - Math.max(256, window / 4));
        int definitions = tools == null ? 0 : MemoryEntry.estimateTokens(tools.toString()) + 8 * tools.size();
        return inputLimit - TokenBudget.estimateMessagesTokens(history) - definitions - 8;
    }

    String render(String task, String feedback, List<LlmClient.Message> history,
                  List<LlmClient.Tool> tools, int window) {
        String prefix = "总任务上下文：\n用户原始任务与约束：" + userTask + "\n\n";
        String suffix = "\n\n当前任务：" + task;
        List<String> headers = new ArrayList<>();
        List<String> payloads = new ArrayList<>();
        for (AgentOrchestrator.ExecutionStep dependency : dependencies) {
            String header = "已完成的依赖步骤 [" + dependency.id() + "] 状态：" + dependency.status() + "\n";
            String result = dependency.result() == null ? "" : dependency.result();
            int evidence = result.indexOf(EVIDENCE_END);
            if (evidence >= 0) {
                header += "工具证据：" + result.substring(0, evidence) + "\n";
                result = result.substring(evidence + EVIDENCE_END.length());
            }
            headers.add(header + "结果：");
            payloads.add(result);
        }
        if (feedback != null && !feedback.isBlank()) {
            headers.add("之前的执行结果未通过，原因：\n");
            payloads.add(feedback);
        }
        int budget = available(history, tools, window);
        int remaining = budget - MemoryEntry.estimateTokens(prefix) - MemoryEntry.estimateTokens(suffix);
        for (String header : headers) remaining -= MemoryEntry.estimateTokens(header + "\n\n");
        int minimum = MemoryEntry.estimateTokens(MARKER) + 16;
        int reserved = payloads.stream().mapToInt(value -> Math.min(minimum, MemoryEntry.estimateTokens(value))).sum();
        if (remaining < reserved) throw new IllegalArgumentException("接收窗口无法容纳任务约束及依赖证据");
        // Small entries return their unused share to the larger ones.
        List<Integer> sizes = payloads.stream().map(MemoryEntry::estimateTokens).sorted().toList();
        int share = 0;
        for (int i = 0; i < sizes.size(); i++) {
            share = remaining / (sizes.size() - i);
            if (sizes.get(i) > share) break;
            remaining -= sizes.get(i);
        }
        StringBuilder rendered = new StringBuilder(prefix);
        for (int i = 0; i < payloads.size(); i++) {
            rendered.append(headers.get(i)).append(preview(payloads.get(i), share)).append("\n\n");
        }
        return rendered.append(suffix).toString();
    }

    static String preview(String value, int tokens) {
        if (MemoryEntry.estimateTokens(value) <= tokens) return value;
        if (tokens < MemoryEntry.estimateTokens(MARKER)) return "";
        int low = 0;
        int high = value.length() / 2;
        while (low < high) {
            int middle = low + (high - low + 1) / 2;
            if (MemoryEntry.estimateTokens(ends(value, middle)) <= tokens) low = middle;
            else high = middle - 1;
        }
        return ends(value, low);
    }

    private static String ends(String value, int chars) {
        int left = chars;
        int right = value.length() - chars;
        if (left > 0 && Character.isHighSurrogate(value.charAt(left - 1))) left--;
        if (right < value.length() && Character.isLowSurrogate(value.charAt(right))) right++;
        return value.substring(0, left) + MARKER + value.substring(right);
    }
}