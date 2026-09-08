package com.paicli.trace;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TraceMarkdownReporter {
    public String render(RunTraceSnapshot trace) {
        RunTraceSnapshot snapshot = trace == null ? RunTraceSnapshot.empty() : trace;
        StringBuilder md = new StringBuilder();
        md.append("# TaoPlan Run Trace Debug Report\n\n");
        md.append("> Trace 是轻量调试报告，用于复盘一次运行的关键路径；它不是完整评测平台或 Better Harness。\n\n");
        md.append("**导出时间**: ")
                .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                .append("\n\n");

        appendRunSummary(md, snapshot);
        appendStats(md, snapshot);
        appendToolSummary(md, snapshot.toolEvents());
        appendPolicySummary(md, snapshot.policyEvents());
        appendErrors(md, snapshot);
        appendReviewQuestions(md);
        return md.toString();
    }

    private void appendRunSummary(StringBuilder md, RunTraceSnapshot trace) {
        md.append("## 运行概要\n\n");
        md.append("| 字段 | 值 |\n");
        md.append("|---|---|\n");
        appendRow(md, "run_id", trace.runId());
        appendRow(md, "mode", trace.mode());
        appendRow(md, "task_success", String.valueOf(trace.taskSuccess()));
        appendRow(md, "latency_ms", String.valueOf(trace.latencyMs()));
        appendRow(md, "started_at", trace.startedAt());
        appendRow(md, "ended_at", trace.endedAt());
        appendRow(md, "input_preview", trace.inputPreview());
        appendRow(md, "error", blankAsNone(trace.error()));
        md.append("\n");
    }

    private void appendStats(StringBuilder md, RunTraceSnapshot trace) {
        md.append("## LLM / 工具 / 计划统计\n\n");
        md.append("| 指标 | 值 |\n");
        md.append("|---|---:|\n");
        appendRow(md, "llm_call_count", String.valueOf(trace.llmCallCount()));
        appendRow(md, "input_tokens", String.valueOf(trace.inputTokens()));
        appendRow(md, "output_tokens", String.valueOf(trace.outputTokens()));
        appendRow(md, "cached_tokens", String.valueOf(trace.cachedTokens()));
        appendRow(md, "tool_call_count", String.valueOf(trace.toolCallCount()));
        appendRow(md, "step_count", String.valueOf(trace.stepCount()));
        appendRow(md, "plan_valid", trace.planValid() == null ? "n/a" : String.valueOf(trace.planValid()));
        appendRow(md, "task_count", String.valueOf(trace.taskCount()));
        appendRow(md, "dependency_count", String.valueOf(trace.dependencyCount()));
        appendRow(md, "parallel_batch_count", String.valueOf(trace.parallelBatchCount()));
        md.append("\n");
    }

    private void appendToolSummary(StringBuilder md, List<ToolTraceEvent> events) {
        md.append("## 工具调用摘要\n\n");
        if (events == null || events.isEmpty()) {
            md.append("无工具调用。\n\n");
            return;
        }
        md.append("| tool | role | permission | outcome | latency_ms |\n");
        md.append("|---|---|---|---|---:|\n");
        for (ToolTraceEvent event : events) {
            appendRow(md,
                    event.toolName(),
                    blankAsNone(event.role()),
                    blankAsNone(event.permissionLevel()),
                    event.timedOut() ? event.outcome() + " timeout" : event.outcome(),
                    String.valueOf(event.latencyMs()));
        }
        md.append("\n");
    }

    private void appendPolicySummary(StringBuilder md, List<PolicyTraceEvent> events) {
        md.append("## HITL / Policy 拦截摘要\n\n");
        if (events == null || events.isEmpty()) {
            md.append("无 HITL / Policy 拦截或审批事件。\n\n");
            return;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (PolicyTraceEvent event : events) {
            String key = event.type() + "/" + event.outcome();
            counts.put(key, counts.getOrDefault(key, 0) + 1);
        }
        md.append("| 类型 | 次数 |\n");
        md.append("|---|---:|\n");
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            appendRow(md, entry.getKey(), String.valueOf(entry.getValue()));
        }
        md.append("\n");
        md.append("| type | tool | role | permission | outcome | reason |\n");
        md.append("|---|---|---|---|---|---|\n");
        for (PolicyTraceEvent event : events) {
            appendRow(md,
                    event.type(),
                    event.toolName(),
                    blankAsNone(event.role()),
                    blankAsNone(event.permissionLevel()),
                    event.outcome(),
                    blankAsNone(event.reason()));
        }
        md.append("\n");
    }

    private void appendErrors(StringBuilder md, RunTraceSnapshot trace) {
        md.append("## 错误列表\n\n");
        if (trace.errors().isEmpty()) {
            md.append("未记录错误。\n\n");
            return;
        }
        for (String error : trace.errors()) {
            md.append("- ").append(escape(error)).append("\n");
        }
        md.append("\n");
    }

    private void appendReviewQuestions(StringBuilder md) {
        md.append("## 建议复盘问题\n\n");
        md.append("- 失败或低质量结果是否发生在计划拆解、工具权限、HITL 决策还是 LLM 输出阶段？\n");
        md.append("- token 和工具调用次数是否显著高于任务复杂度？\n");
        md.append("- 被 Policy/HITL 拦截的工具是否应调整角色权限、命令白名单或任务拆解方式？\n");
        md.append("- Plan DAG 的依赖与并行批次是否符合实际执行顺序？\n");
    }

    private void appendRow(StringBuilder md, String... cells) {
        md.append("| ");
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                md.append(" | ");
            }
            md.append(escape(cells[i]));
        }
        md.append(" |\n");
    }

    private String blankAsNone(String value) {
        return value == null || value.isBlank() ? "无" : value;
    }

    private String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", " ")
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace("|", "\\|");
    }
}
