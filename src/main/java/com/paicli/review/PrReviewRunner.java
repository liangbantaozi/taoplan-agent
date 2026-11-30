package com.paicli.review;

import com.paicli.llm.LlmClient;
import com.paicli.prompt.ProjectMemoryLoader;
import com.paicli.prompt.PromptAssembler;
import com.paicli.prompt.PromptContext;
import com.paicli.prompt.PromptMode;
import com.paicli.runtime.CancellationContext;
import com.paicli.skill.SkillContextBuffer;
import com.paicli.skill.SkillIndexFormatter;
import com.paicli.skill.SkillRegistry;
import com.paicli.tool.ToolAccessContext;
import com.paicli.tool.ToolRegistry;
import com.paicli.tool.ToolRegistry.ToolExecutionResult;
import com.paicli.tool.ToolRegistry.ToolInvocation;
import com.paicli.trace.RunTraceCollector;
import com.paicli.util.AnsiStyle;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 本地 PR / 代码变更只读审查执行器。
 *
 * 复用 {@link PromptAssembler}（{@link PromptMode#PR_REVIEW}）、{@link ToolRegistry}（角色 {@code PR_REVIEWER}）
 * 与 {@link RunTraceCollector}（mode {@code "review"}），驱动最多 N 轮只读工具调用并产出结构化 {@link ReviewReport}。
 */
public class PrReviewRunner {
    public static final String ROLE_PR_REVIEWER = "PR_REVIEWER";
    public static final int DEFAULT_MAX_TOOL_ITERATIONS = 8;

    private static final ToolAccessContext REVIEWER_ACCESS = ToolAccessContext.role(ROLE_PR_REVIEWER);

    private final LlmClient llmClient;
    private final ToolRegistry toolRegistry;
    private final SkillRegistry skillRegistry;
    private final PrintStream out;
    private final int maxToolIterations;

    private PromptAssembler promptAssembler = PromptAssembler.createDefault();
    private Supplier<String> externalContextSupplier = () -> "";
    private SkillContextBuffer skillContextBuffer;
    private int maxDiffBytes = ReviewDiffCollector.DEFAULT_MAX_DIFF_BYTES;

    public PrReviewRunner(LlmClient llmClient,
                          ToolRegistry toolRegistry,
                          SkillRegistry skillRegistry,
                          PrintStream out) {
        this(llmClient, toolRegistry, skillRegistry, out, DEFAULT_MAX_TOOL_ITERATIONS);
    }

    public PrReviewRunner(LlmClient llmClient,
                          ToolRegistry toolRegistry,
                          SkillRegistry skillRegistry,
                          PrintStream out,
                          int maxToolIterations) {
        this.llmClient = Objects.requireNonNull(llmClient, "llmClient");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.skillRegistry = skillRegistry;
        this.out = out;
        if (maxToolIterations < 0) {
            throw new IllegalArgumentException("maxToolIterations must be >= 0");
        }
        this.maxToolIterations = maxToolIterations;
    }

    public void setExternalContextSupplier(Supplier<String> externalContextSupplier) {
        this.externalContextSupplier = externalContextSupplier == null ? () -> "" : externalContextSupplier;
    }

    public void setSkillContextBuffer(SkillContextBuffer skillContextBuffer) {
        this.skillContextBuffer = skillContextBuffer;
    }

    public void setPromptAssembler(PromptAssembler promptAssembler) {
        if (promptAssembler != null) {
            this.promptAssembler = promptAssembler;
        }
    }

    public void setMaxDiffBytes(int maxDiffBytes) {
        if (maxDiffBytes <= 0) {
            throw new IllegalArgumentException("maxDiffBytes must be positive");
        }
        this.maxDiffBytes = maxDiffBytes;
    }

    public RunOutcome run(ReviewOptions options) throws IOException {
        Objects.requireNonNull(options, "options");
        Path projectRoot = Path.of(toolRegistry.getProjectPath());
        ReviewDiffCollector collector = new ReviewDiffCollector(projectRoot, maxDiffBytes);
        ReviewDiffBundle bundle = collector.collect(options);
        return run(options, bundle);
    }

    public RunOutcome run(ReviewOptions options, ReviewDiffBundle bundle) throws IOException {
        Objects.requireNonNull(options, "options");
        if (bundle == null || bundle.isEmpty()) {
            String message = formatEmptyDiffNotice(options, bundle);
            return new RunOutcome(null, message, 0, 0, true, List.of());
        }

        RunTraceCollector trace = toolRegistry.getTraceCollector();
        String traceInput = buildTraceInput(options, bundle);
        if (trace != null) {
            trace.startRun("review", traceInput);
        }

        List<ToolExecutionResult> recordedToolResults = new ArrayList<>();
        int llmCalls = 0;
        int toolCalls = 0;
        boolean traceFinished = false;

        try {
            toolRegistry.setCurrentModel(llmClient.getProviderName(), llmClient.getModelName());

            List<LlmClient.Message> messages = new ArrayList<>();
            messages.add(LlmClient.Message.system(buildSystemPrompt()));
            messages.add(LlmClient.Message.user(buildUserPrompt(options, bundle)));

            List<LlmClient.Tool> allowedTools = llmClient.supportsTools()
                    ? toolRegistry.getToolDefinitions(REVIEWER_ACCESS)
                    : null;

            String finalRawContent = "";
            int toolRounds = 0;

            while (true) {
                if (CancellationContext.isCancelled()) {
                    if (trace != null) {
                        trace.finishRun(false, "用户取消了代码审查");
                        traceFinished = true;
                    }
                    ReviewReport cancelledReport = ReviewReport.normalized(
                            ReviewReport.Verdict.COMMENT,
                            "代码审查已取消。",
                            List.of(),
                            List.of("审查在完成前被用户取消。"),
                            true
                    );
                    return new RunOutcome(
                            cancelledReport,
                            "⏹️ 代码审查已取消。",
                            llmCalls,
                            toolCalls,
                            false,
                            recordedToolResults
                    );
                }

                boolean toolsAvailableThisRound = allowedTools != null
                        && !allowedTools.isEmpty()
                        && toolRounds < maxToolIterations;

                if (trace != null) {
                    trace.recordStep("review-round-" + (llmCalls + 1));
                }

                LlmClient.ChatResponse response = llmClient.chat(
                        messages,
                        toolsAvailableThisRound ? allowedTools : null,
                        LlmClient.StreamListener.NO_OP
                );
                llmCalls++;
                if (trace != null && response != null) {
                    trace.recordLlmCall(
                            ROLE_PR_REVIEWER,
                            response.inputTokens(),
                            response.outputTokens(),
                            response.cachedInputTokens()
                    );
                }

                if (response == null) {
                    finalRawContent = "";
                    break;
                }

                if (response.hasToolCalls() && toolsAvailableThisRound) {
                    toolRounds++;
                    printToolProgress(response.toolCalls());
                    messages.add(LlmClient.Message.assistant(
                            response.reasoningContent(),
                            response.content(),
                            response.toolCalls()
                    ));

                    List<ToolInvocation> invocations = new ArrayList<>();
                    for (LlmClient.ToolCall tc : response.toolCalls()) {
                        invocations.add(new ToolInvocation(
                                tc.id(),
                                tc.function().name(),
                                tc.function().arguments()
                        ));
                    }

                    List<ToolExecutionResult> batchResults = toolRegistry.executeTools(invocations, REVIEWER_ACCESS);
                    toolCalls += batchResults.size();
                    recordedToolResults.addAll(batchResults);

                    for (ToolExecutionResult result : batchResults) {
                        messages.add(LlmClient.Message.tool(result.id(), result.result()));
                    }
                    drainLoadedSkills(messages);

                    if (toolRounds >= maxToolIterations) {
                        messages.add(LlmClient.Message.user(
                                "只读探索轮次已达上限，请直接基于已获取的 diff 与只读代码证据输出最终 JSON 审查报告。"));
                    }
                    continue;
                }

                finalRawContent = response.content() == null ? "" : response.content();
                break;
            }

            ReviewReport report = ReviewReportParser.parse(finalRawContent);
            String markdown = ReviewReportFormatter.formatMarkdown(report, bundle);

            if (trace != null) {
                trace.finishRun(true, null);
                traceFinished = true;
            }
            return new RunOutcome(report, markdown, llmCalls, toolCalls, false, recordedToolResults);
        } catch (IOException | RuntimeException e) {
            if (trace != null && !traceFinished) {
                trace.finishRun(false, e.getMessage());
                traceFinished = true;
            }
            throw e;
        }
    }

    private String buildSystemPrompt() {
        return promptAssembler.assemble(PromptMode.PR_REVIEW, PromptContext.builder()
                .projectMemoryContext(buildProjectMemoryContext())
                .externalContext(buildExternalContext())
                .skillIndex(buildSkillIndex())
                .toolsEnabled(llmClient.supportsTools())
                .build());
    }

    private String buildUserPrompt(ReviewOptions options, ReviewDiffBundle bundle) {
        StringBuilder sb = new StringBuilder();
        sb.append("请对以下本地代码变更执行严格只读代码审查，并按系统提示要求的 JSON 格式输出结果。\n\n");
        sb.append("## 变更范围\n");
        sb.append("- 来源：").append(bundle.sourceDescription()).append('\n');
        sb.append("- 涉及文件（").append(bundle.changedFiles().size()).append(" 个）：\n");
        for (String file : bundle.changedFiles()) {
            sb.append("  - ").append(file).append('\n');
        }
        if (!bundle.skippedPaths().isEmpty()) {
            sb.append("- 已自动过滤的敏感/噪音/二进制路径（").append(bundle.skippedPaths().size()).append(" 个）：")
                    .append(String.join(", ", bundle.skippedPaths())).append('\n');
        }
        if (bundle.truncated()) {
            sb.append("- **注意**：原始 diff 共 ").append(bundle.totalRawBytes())
                    .append(" bytes，已按上限截断。请对关键变更文件调用 `read_file` 或 `grep_code` 补读上下文后再下结论。\n");
        }
        if (!options.focusPrompt().isEmpty()) {
            sb.append("\n## 重点关注\n").append(options.focusPrompt()).append('\n');
        }
        sb.append("\n## Unified Diff\n```diff\n")
                .append(bundle.diffText())
                .append("\n```\n");
        return sb.toString();
    }

    private void drainLoadedSkills(List<LlmClient.Message> messages) {
        if (skillContextBuffer == null || skillContextBuffer.isEmpty()) {
            return;
        }
        String drained = skillContextBuffer.drain();
        if (drained != null && !drained.isBlank()) {
            messages.add(LlmClient.Message.user(drained));
        }
    }

    private void printToolProgress(List<LlmClient.ToolCall> toolCalls) {
        if (out == null || toolCalls == null || toolCalls.isEmpty()) {
            return;
        }
        List<String> names = toolCalls.stream()
                .map(tc -> tc.function().name())
                .distinct()
                .toList();
        out.println(AnsiStyle.subtle("  🔎 [PR_REVIEWER] 只读核查: " + String.join(", ", names)));
    }

    private String buildProjectMemoryContext() {
        try {
            return ProjectMemoryLoader.createDefault(Path.of(toolRegistry.getProjectPath())).loadForPrompt();
        } catch (Exception e) {
            return "";
        }
    }

    private String buildExternalContext() {
        if (!toolRegistry.getContextProfile().mcpResourceIndexEnabled()) {
            return "";
        }
        try {
            String ctx = externalContextSupplier.get();
            return ctx == null ? "" : ctx.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private String buildSkillIndex() {
        if (skillRegistry == null) {
            return "";
        }
        try {
            return SkillIndexFormatter.format(skillRegistry.enabledSkills());
        } catch (Exception e) {
            return "";
        }
    }

    private static String buildTraceInput(ReviewOptions options, ReviewDiffBundle bundle) {
        StringBuilder sb = new StringBuilder("/review ");
        sb.append(options.mode().name().toLowerCase());
        if (options.baseRef() != null) {
            sb.append(' ').append(options.baseRef()).append("...").append(options.headRef());
        } else if (options.patchPath() != null) {
            sb.append(" --patch ").append(options.patchPath());
        }
        if (!options.focusPrompt().isEmpty()) {
            sb.append(' ').append(options.focusPrompt());
        }
        sb.append(" (files=").append(bundle.changedFiles().size()).append(')');
        return sb.toString();
    }

    private static String formatEmptyDiffNotice(ReviewOptions options, ReviewDiffBundle bundle) {
        String source = bundle == null || bundle.sourceDescription().isBlank()
                ? options.mode().name()
                : bundle.sourceDescription();
        StringBuilder sb = new StringBuilder();
        sb.append("📭 未检测到待审查的有效代码变更（").append(source).append("），已跳过模型调用。");
        if (bundle != null && !bundle.skippedPaths().isEmpty()) {
            sb.append("\n已过滤敏感/噪音/二进制路径：").append(String.join(", ", bundle.skippedPaths()));
        }
        return sb.toString();
    }

    public record RunOutcome(
            ReviewReport report,
            String formattedMarkdown,
            int llmCalls,
            int toolCalls,
            boolean emptyDiff,
            List<ToolExecutionResult> toolResults
    ) {
        public RunOutcome {
            formattedMarkdown = formattedMarkdown == null ? "" : formattedMarkdown;
            toolResults = toolResults == null ? List.of() : List.copyOf(toolResults);
        }

        public RunOutcome(ReviewReport report, String formattedMarkdown, int llmCalls, int toolCalls) {
            this(report, formattedMarkdown, llmCalls, toolCalls, report == null && llmCalls == 0, List.of());
        }
    }
}
