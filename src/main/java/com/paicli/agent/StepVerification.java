package com.paicli.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.hitl.HitlToolRegistry;
import com.paicli.tool.ToolAccessContext;
import com.paicli.tool.ToolPermissionPolicy;
import com.paicli.tool.ToolRegistry;
import com.paicli.tool.ToolRegistry.ToolExecutionResult;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一个 Team 步骤独占，跨 Worker / Reviewer 和重试保留未解决的失败。
 * 只识别内置工具的执行回执，不扫描文件正文、命令输出或模型回答。
 */
final class StepVerification {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern EXIT = Pattern.compile("命令执行完成 \\(exit code: (-?\\d{1,10})\\)(?:\\R|$)");
    private static final int MAX_FAILURES = 16;
    private static final int MAX_KEY_LENGTH = 4096;

    private record Failure(int batch, String exitCode) {}

    private final Map<String, Failure> failures = new LinkedHashMap<>();
    private final boolean argumentsMayChange;
    private int batch;
    private boolean commandExited;
    private boolean denied;
    private String unavailable;

    StepVerification(ToolRegistry registry) {
        // HITL 的回执只保留请求参数，无法证明实际执行的仍是原命令。
        argumentsMayChange = registry instanceof HitlToolRegistry;
    }

    void beginAttempt() {
        // 上一轮成功的命令不能证明这一轮结果已经复验，未解决的失败仍保留。
        commandExited = false;
    }

    void observeBatch(List<ToolExecutionResult> results) {
        batch++;
        for (ToolExecutionResult result : results) {
            if (unavailable != null) return;
            if (result.timedOut()) {
                unavailable = "工具执行超时";
                return;
            }
            boolean command = "execute_command".equals(result.name());
            if (!command && !"write_file".equals(result.name())) continue;
            String receipt = result.result() == null ? "" : result.result();
            if (receipt.startsWith("[HITL]") || receipt.startsWith("🛡️")) {
                denied = true;
            } else if (command) {
                observeCommand(result.argumentsJson(), receipt);
            } else if (receipt.startsWith("写入文件失败:") || receipt.startsWith("工具执行失败")
                    || receipt.startsWith("用户取消")) {
                unavailable = "文件写入失败，未自动重试";
            }
        }
    }

    private void observeCommand(String args, String receipt) {
        Matcher exit = EXIT.matcher(receipt);
        if (!exit.lookingAt()) {
            unavailable = "命令未返回有效退出码";
            return;
        }
        commandExited = true;
        String code = exit.group(1);
        if ("0".equals(code) && failures.isEmpty()) return;
        if (argumentsMayChange) {
            unavailable = "命令退出码 " + code + "，无法确认审批后的实参";
            return;
        }
        String command;
        try {
            command = MAPPER.readTree(args).path("command").textValue();
        } catch (IOException | IllegalArgumentException e) {
            command = null;
        }
        if (command == null || command.isBlank() || command.length() > MAX_KEY_LENGTH) {
            unavailable = "无法关联命令请求";
            return;
        }
        if ("0".equals(code)) {
            // 同批可能并发完成，列表顺序不能证明曾经修复并复验。
            Failure prior = failures.get(command);
            if (prior != null && prior.batch() < batch) failures.remove(command);
            return;
        }
        // 仅允许受限测试命令反馈给 Worker。这里不调用工具，也不执行或拼接命令。
        if (!command.matches("[a-zA-Z0-9_./=,: +@-]+")
                || !ToolPermissionPolicy.check(ToolAccessContext.role(AgentRole.REVIEWER.name()),
                        "execute_command", args, null).allowed()) {
            unavailable = "命令退出码 " + code + "，未自动重试";
        } else if (failures.size() >= MAX_FAILURES && !failures.containsKey(command)) {
            unavailable = "未解决的命令失败超过上限";
        } else {
            failures.put(command, new Failure(batch, code));
        }
    }

    boolean denied() {
        return denied;
    }

    String unavailable() {
        return unavailable;
    }

    String failure() {
        return failures.isEmpty() ? null : "命令退出码 " + failures.values().iterator().next().exitCode()
                + "。请检查失败原因，仅在授权范围内复验，禁止重放有副作用或已被拒绝的操作。";
    }

    String summary() {
        if (unavailable != null) return unavailable;
        if (!failures.isEmpty()) return failure();
        String status = commandExited ? "命令退出码为 0" : "无命令执行证据";
        return (denied ? "有操作被拒绝或跳过，" : "") + status + "，测试结果未核验";
    }
}
