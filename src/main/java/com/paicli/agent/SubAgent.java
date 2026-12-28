package com.paicli.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.llm.LlmClient;
import com.paicli.llm.LlmTraceLogger;
import com.paicli.lsp.LspDiagnosticReport;
import com.paicli.memory.ConversationHistoryCompactor;
import com.paicli.context.ContextProfile;
import com.paicli.prompt.PromptAssembler;
import com.paicli.prompt.PromptContext;
import com.paicli.prompt.PromptMode;
import com.paicli.prompt.ProjectMemoryLoader;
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
import com.paicli.util.TerminalMarkdownRenderer;
import com.paicli.image.ImageReferenceParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 子代理 - 可配置角色的轻量 Agent
 *
 * 每个 SubAgent 有独立的角色、系统提示词和对话历史，
 * 但共享 LLM 客户端和工具注册表。
 */
public class SubAgent {
    private static final Logger log = LoggerFactory.getLogger(SubAgent.class);
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private final String name;
    private final AgentRole role;
    private final LlmClient llmClient;
    private final ToolRegistry toolRegistry;
    private final ToolAccessContext toolAccessContext;
    private final List<LlmClient.Message> conversationHistory;
    private Supplier<String> externalContextSupplier = () -> "";
    private SkillRegistry skillRegistry;
    private SkillContextBuffer skillContextBuffer;
    private final ConversationHistoryCompactor historyCompactor;
    private final PromptAssembler promptAssembler = PromptAssembler.createDefault();
    private TeamRunBudget teamRunBudget;
    static final String ROUTED_HANDOFF_TOO_LARGE = "接收窗口无法容纳交接及工具定义";
    private TeamRunBudget.ModelIdentity routedModel;
    private String plannerInstructions = "";
    private boolean finalReview;
    private String savedProjectContext = "";
    private final java.util.Set<Path> checkpointFiles;
    private boolean narrowedTools;

    void setSavedProjectContext(String context) {
        savedProjectContext = context;
    }

    private ToolAccessContext accessContext() {
        if (checkpointFiles != null) return ToolAccessContext.role("PR_REVIEWER");
        return routedModel == null ? toolAccessContext
                : toolAccessContext.withModel(routedModel.provider(), routedModel.model(), true);
    }

    private List<LlmClient.Tool> visibleTools() {
        if (finalReview || !llmClient.supportsTools()) return null;
        List<LlmClient.Tool> tools = toolRegistry.getToolDefinitions(accessContext());
        return checkpointFiles == null ? tools : tools.stream()
                .filter(tool -> "read_file".equals(tool.name())).toList();
    }

    public SubAgent(String name, AgentRole role, LlmClient llmClient, ToolRegistry toolRegistry) {
        this(name, role, llmClient, toolRegistry, null);
    }

    SubAgent(String name, AgentRole role, LlmClient llmClient, ToolRegistry toolRegistry,
             java.util.Set<Path> checkpointFiles) {
        this.name = name;
        this.role = role;
        this.llmClient = llmClient;
        this.toolRegistry = toolRegistry;
        this.toolAccessContext = ToolAccessContext.role(role.name())
                .withModel(llmClient.getProviderName(), llmClient.getModelName(), false);
        this.checkpointFiles = checkpointFiles == null ? null : java.util.Set.copyOf(checkpointFiles);
        this.conversationHistory = new ArrayList<>();
        this.historyCompactor = new ConversationHistoryCompactor(llmClient);
        this.conversationHistory.add(LlmClient.Message.system(getSystemPrompt()));
    }

    public void setExternalContextSupplier(Supplier<String> externalContextSupplier) {
        this.externalContextSupplier = externalContextSupplier == null ? () -> "" : externalContextSupplier;
        refreshSystemPrompt();
    }

    public void setSkillRegistry(SkillRegistry skillRegistry) {
        this.skillRegistry = skillRegistry;
        refreshSystemPrompt();
    }

    public void setSkillContextBuffer(SkillContextBuffer skillContextBuffer) {
        this.skillContextBuffer = skillContextBuffer;
    }

    void setRoutedModel(TeamRunBudget.ModelIdentity model, boolean finalReview) {
        this.routedModel = model;
        this.finalReview = finalReview;
        refreshSystemPrompt();
    }

    void setPlannerRouting(TeamModelRouting routing) {
        plannerInstructions = routing == null ? "" : "\n\n" + routing.instructions();
        setRoutedModel(routing == null ? null : new TeamRunBudget.ModelIdentity(
                "planner", llmClient.getProviderName(), llmClient.getModelName()), false);
    }

    /** 仅由 Team 编排器设置；普通 ReAct / 单独 SubAgent 不受该预算影响。 */
    public void setTeamRunBudget(TeamRunBudget teamRunBudget) {
        this.teamRunBudget = teamRunBudget;
        // 摘要调用与角色调用共用同一份 Team 预算。
        historyCompactor.setLlmClient(teamRunBudget != null
                ? new LlmClient() {
                    @Override
                    public ChatResponse chat(List<Message> messages, List<Tool> tools) throws IOException {
                        return chat(messages, tools, StreamListener.NO_OP);
                    }

                    @Override
                    public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener)
                            throws IOException {
                        if (routedModel != null && StepHandoff.available(messages, tools, effectiveWindow()) < 0) {
                            throw new IOException("摘要请求超出接收窗口");
                        }
                        if (CancellationContext.isCancelled() || !teamRunBudget.tryReserveLlmCall(routedModel)) {
                            throw new IOException("Team 摘要调用已取消或超出预算");
                        }
                        ChatResponse response;
                        try {
                            response = llmClient.chat(messages, tools, listener);
                        } catch (IOException | RuntimeException e) {
                            teamRunBudget.recordFailedLlmCall();
                            throw e;
                        }
                        if (routedModel != null) recordTraceLlmCall(role.name() + " " + name + " summary", response);
                        if (!teamRunBudget.recordLlmResponse(routedModel, response)) {
                            throw new IOException(teamRunBudget.exhaustedReason());
                        }
                        return response;
                    }

                    @Override public String getModelName() { return llmClient.getModelName(); }
                    @Override public String getProviderName() { return llmClient.getProviderName(); }
                } : llmClient);
    }

    /**
     * 根据角色获取系统提示词
     */
    private String getSystemPrompt() {
        return promptAssembler.assemble(promptMode(), PromptContext.builder()
                .projectMemoryContext(checkpointFiles == null && !finalReview ? buildProjectMemoryContext() : "")
                .memoryContext(checkpointFiles == null && !finalReview ? savedProjectContext : "")
                .externalContext(checkpointFiles == null && !finalReview ? buildExternalContext() : "")
                .skillIndex(checkpointFiles == null && !finalReview ? buildSkillIndex() : "")
                .toolsEnabled(!finalReview && llmClient.supportsTools())
                .build()) + plannerInstructions;
    }

    private PromptMode promptMode() {
        return switch (role) {
            case PLANNER -> PromptMode.TEAM_PLANNER;
            case WORKER -> PromptMode.TEAM_WORKER;
            case REVIEWER -> PromptMode.TEAM_REVIEWER;
        };
    }

    private void maybeCompactHistory(PrintStream out, List<LlmClient.Tool> requestTools) {
        if (historyCompactor == null) return;
        ContextProfile toolProfile = toolRegistry == null ? null : toolRegistry.getContextProfile();
        ContextProfile llmProfile = llmClient == null ? null : ContextProfile.from(llmClient);
        int trigger = toolProfile != null && llmProfile != null
                ? Math.min(toolProfile.compressionTriggerTokens(), llmProfile.compressionTriggerTokens())
                : toolProfile != null ? toolProfile.compressionTriggerTokens()
                : llmProfile != null ? llmProfile.compressionTriggerTokens() : -1;
        if (trigger < 0) return;
        try {
            boolean compacted = historyCompactor.compactIfNeeded(conversationHistory, trigger,
                    com.paicli.memory.TokenBudget.estimateToolTokens(requestTools));
            if (compacted && out != null) {
                out.println("📦 [" + name + "] 上下文接近窗口上限，已把早期对话压缩为摘要后继续。");
            }
        } catch (Exception e) {
            log.warn("[{}] conversationHistory compaction failed", name, e);
        }
    }

    private String buildSkillIndex() {
        if (skillRegistry == null) return "";
        try {
            return SkillIndexFormatter.format(skillRegistry.enabledSkills());
        } catch (Exception e) {
            log.warn("[{}] failed to build skill index", name, e);
            return "";
        }
    }

    private String prependSkillBodies(String content) {
        if (skillContextBuffer == null || skillContextBuffer.isEmpty()) {
            return content;
        }
        String drained = skillContextBuffer.drain();
        if (drained.isEmpty()) return content;
        return drained + "\n" + content;
    }

    private void refreshSystemPrompt() {
        if (!conversationHistory.isEmpty()) {
            conversationHistory.set(0, LlmClient.Message.system(getSystemPrompt()));
        }
    }

    private String buildExternalContext() {
        if (!toolRegistry.getContextProfile().mcpResourceIndexEnabled()) {
            return "";
        }
        try {
            String context = externalContextSupplier.get();
            return context == null ? "" : context.trim();
        } catch (Exception e) {
            log.warn("[{}] failed to build external context", name, e);
            return "";
        }
    }

    private String buildProjectMemoryContext() {
        try {
            return ProjectMemoryLoader.createDefault(Path.of(toolRegistry.getProjectPath())).loadForPrompt();
        } catch (Exception e) {
            log.warn("[{}] failed to load PAI.md project memory", name, e);
            return "";
        }
    }

    /**
     * 执行任务，返回结果消息（默认输出到 System.out）
     */
    public AgentMessage execute(AgentMessage task) {
        return execute(task, System.out);
    }

    /**
     * 执行任务并将流式输出写入指定 PrintStream。并发执行时为每个步骤传入独立的 PrintStream，
     * 避免多个 Agent 同时写入 System.out 造成输出交错。
     */
    public AgentMessage execute(AgentMessage task, PrintStream out) {
        return execute(task, out, null);
    }

    private AgentMessage execute(AgentMessage task, PrintStream out, StepVerification verification) {
        return execute(task, out, verification, null, null);
    }

    AgentMessage executeWithHandoff(AgentMessage task, StepHandoff handoff, String feedback,
                                    PrintStream out, StepVerification verification) {
        return execute(task, out, verification, handoff, feedback);
    }

    private AgentMessage execute(AgentMessage task, PrintStream out, StepVerification verification,
                                 StepHandoff handoff, String feedback) {
        log.info("[{}] executing task from {}: type={}", name, task.fromAgent(), task.type());
        pruneHistoricalImagePayloads();
        refreshSystemPrompt();
        String taskContent = checkpointFiles == null && routedModel == null ? prependSkillBodies(task.content()) : task.content();
        List<LlmClient.Tool> tools = visibleTools();
        narrowedTools = false;
        if (handoff != null) {
            if (feedback != null) {
                // The handoff carries current constraints and feedback, so stale attempts are unnecessary.
                clearHistory();
            }
            int window = effectiveWindow();
            try {
                taskContent = handoff.render(taskContent, feedback, conversationHistory, tools, window);
            } catch (IllegalArgumentException first) {
                if (routedModel != null) {
                    return AgentMessage.error(name, role, ROUTED_HANDOFF_TOO_LARGE);
                }
                if (tools == null || checkpointFiles != null) {
                    return AgentMessage.error(name, role, first.getMessage());
                }
                try {
                    List<LlmClient.Tool> selected = new ArrayList<>();
                    String rendered = handoff.render(taskContent, feedback, conversationHistory, selected, window);
                    for (LlmClient.Tool tool : tools) {
                        selected.add(tool);
                        try {
                            rendered = handoff.render(taskContent, feedback, conversationHistory, selected, window);
                        } catch (IllegalArgumentException excluded) {
                            selected.remove(selected.size() - 1);
                        }
                    }
                    narrowedTools = selected.size() != tools.size();
                    tools = List.copyOf(selected);
                    taskContent = rendered;
                } catch (IllegalArgumentException noRoom) {
                    return AgentMessage.error(name, role, noRoom.getMessage());
                }
            }
        }

        // 路由规划者只接收用户原文。步骤、依赖和审查反馈中的引用均为普通文本。
        boolean parseReferences = checkpointFiles == null && (routedModel == null || role == AgentRole.PLANNER);
        conversationHistory.add(parseReferences
                ? ImageReferenceParser.userMessage(taskContent, Path.of(toolRegistry.getProjectPath()))
                : LlmClient.Message.user(taskContent));

        SubAgentStreamRenderer streamRenderer = new SubAgentStreamRenderer(name, role, out);

        AgentBudget budget = AgentBudget.fromLlmClient(llmClient);

        // 与 Agent.java 对称：主退出条件 = LLM 自决，budget 仅在 token / 停滞 / 硬轮数兜底。
        while (true) {
            if (CancellationContext.isCancelled()) {
                streamRenderer.finish();
                return AgentMessage.error(name, role, "用户取消");
            }
            if (teamRunBudget != null && !teamRunBudget.checkWithinBudget()) {
                streamRenderer.finish();
                return AgentMessage.error(name, role, teamRunBudget.exhaustedReason());
            }
            AgentBudget.ExitReason exitReason = budget.check();
            if (exitReason != AgentBudget.ExitReason.WITHIN_BUDGET) {
                streamRenderer.finish();
                String description = budget.describeExit(exitReason);
                log.warn("[{}] run exhausted budget: reason={}, iteration={}, tokens={}/{}",
                        name, exitReason, budget.iteration(),
                        budget.totalInputTokens() + budget.totalOutputTokens(), budget.tokenBudget());
                return AgentMessage.error(name, role, description);
            }

            budget.beginIteration();

            // 调 LLM 前评估 conversationHistory 是否接近 window 上限；超阈值压缩早期消息为摘要。
            if (checkpointFiles == null && routedModel == null) injectPendingLspDiagnostics(out);
            List<LlmClient.Tool> requestTools = handoff == null && checkpointFiles == null && routedModel == null
                    ? visibleTools() : tools;
            maybeCompactHistory(out, requestTools);
            if (checkpointFiles != null
                    && StepHandoff.available(conversationHistory, tools, llmClient.maxContextWindow()) < 0) {
                streamRenderer.finish();
                return AgentMessage.error(name, role, "只读请求超出接收窗口");
            }
            if (routedModel != null && (StepHandoff.available(conversationHistory, tools, effectiveWindow()) < 0
                    || (!llmClient.supportsImageInput()
                        && conversationHistory.stream().anyMatch(LlmClient.Message::hasImageContent)))) {
                streamRenderer.finish();
                return AgentMessage.error(name, role, "请求超出接收窗口或模型不支持该图片输入");
            }

            try {
                if (CancellationContext.isCancelled()) {
                    streamRenderer.finish();
                    return AgentMessage.error(name, role, "用户取消");
                }
                if (teamRunBudget != null && !teamRunBudget.tryReserveLlmCall(routedModel)) {
                    streamRenderer.finish();
                    return AgentMessage.error(name, role, teamRunBudget.exhaustedReason());
                }
                LlmClient.ChatResponse response = llmClient.chat(
                        conversationHistory,
                        requestTools,
                        streamRenderer
                );
                LlmTraceLogger.logReasoning(log,
                        "sub-agent name=" + name + " role=" + role + " iteration=" + budget.iteration(),
                        llmClient,
                        response.reasoningContent());

                budget.recordTokens(response.inputTokens(), response.outputTokens(), response.cachedInputTokens());
                recordTraceLlmCall(role.name() + " " + name, response);
                if (teamRunBudget != null && !teamRunBudget.recordLlmResponse(routedModel, response)) {
                    streamRenderer.finish();
                    return AgentMessage.error(name, role, teamRunBudget.exhaustedReason());
                }

                if (response.hasToolCalls()) {
                    if (!allowedToolCalls(response.toolCalls(), tools)) {
                        streamRenderer.finish();
                        return AgentMessage.error(name, role, "工具请求不在本次允许范围内");
                    }
                    budget.recordToolCalls(response.toolCalls());
                    printToolCalls(out, response.toolCalls());
                    conversationHistory.add(LlmClient.Message.assistant(
                            response.reasoningContent(),
                            response.content(),
                            response.toolCalls()
                    ));

                    // 在工具执行前 flush 并重置流式渲染器：TerminalMarkdownRenderer 按换行 flush，
                    // 没有换行的 pending 内容会被 HITL 提示"跨过"导致标题错位。
                    streamRenderer.resetBetweenIterations();

                    if (teamRunBudget != null && !teamRunBudget.tryReserveToolCalls(response.toolCalls().size())) {
                        streamRenderer.finish();
                        return AgentMessage.error(name, role, teamRunBudget.exhaustedReason());
                    }
                    List<ToolExecutionResult> toolResults = executeToolCalls(response.toolCalls());
                    if (verification != null) {
                        verification.observeBatch(toolResults);
                        if (routedModel != null && verification.denied()) {
                            streamRenderer.finish();
                            return AgentMessage.error(name, role, "操作被拒绝或跳过，停止重试");
                        }
                    }
                    if (checkpointFiles != null && toolResults.stream().anyMatch(SubAgent::failedCheckpointRead)) {
                        streamRenderer.finish();
                        return AgentMessage.error(name, role, "检查点只读工具未成功完成");
                    }
                    for (ToolExecutionResult toolResult : toolResults) {
                        conversationHistory.add(LlmClient.Message.tool(toolResult.id(), toolResult.result()));
                    }
                    appendImageToolMessages(toolResults);
                    continue;
                }

                // 没有工具调用，返回最终结果
                conversationHistory.add(LlmClient.Message.assistant(response.content()));

                streamRenderer.finish();

                return AgentMessage.result(name, role, response.content());

            } catch (IOException | RuntimeException e) {
                if (e instanceof RuntimeException runtime && routedModel == null) throw runtime;
                if (teamRunBudget != null) teamRunBudget.recordFailedLlmCall();
                log.error("[{}] LLM call failed", name, e);
                streamRenderer.finish();
                return AgentMessage.error(name, role, "LLM 调用失败: " + e.getMessage());
            }
        }
    }

    /**
     * 执行任务（带上下文注入），用于 Worker 接收额外上下文
     */
    public AgentMessage executeWithContext(AgentMessage task, String context) {
        return executeWithContext(task, context, System.out);
    }

    public AgentMessage executeWithContext(AgentMessage task, String context, PrintStream out) {
        return executeWithContext(task, context, out, null);
    }

    AgentMessage executeWithContext(AgentMessage task, String context, PrintStream out, StepVerification verification) {
        String enrichedContent = task.content();
        if (context != null && !context.isEmpty()) {
            enrichedContent = context + "\n\n当前任务：" + task.content();
        }
        AgentMessage enrichedTask = new AgentMessage(task.fromAgent(), task.fromRole(),
                enrichedContent, task.type());
        return execute(enrichedTask, out, verification);
    }

    /**
     * 检查结果（Reviewer 专用）
     */
    public AgentMessage review(String originalTask, String executionResult) {
        return review(originalTask, executionResult, System.out);
    }

    public AgentMessage review(String originalTask, String executionResult, PrintStream out) {
        return review(originalTask, executionResult, out, null);
    }

    AgentMessage review(String originalTask, String executionResult, PrintStream out, StepVerification verification) {
        String prefix = "原始任务：" + originalTask + "\n\n执行结果：\n";
        if (verification != null) {
            pruneHistoricalImagePayloads();
            refreshSystemPrompt();
            int window = effectiveWindow();
            int room = StepHandoff.available(conversationHistory, visibleTools(), window)
                    - com.paicli.memory.MemoryEntry.estimateTokens(prefix);
            if (room < 32) return AgentMessage.error(name, role, "审查窗口无法容纳约束及结果");
            executionResult = StepHandoff.preview(executionResult, room);
        }
        String reviewInput = prefix + executionResult;
        AgentMessage reviewTask = AgentMessage.task("orchestrator", reviewInput);
        return execute(reviewTask, out, verification);
    }

    private int effectiveWindow() {
        return Math.min(llmClient.maxContextWindow(), toolRegistry.getContextProfile().maxContextWindow());
    }

    /**
     * 清空对话历史（保留系统提示词），用于处理下一个独立任务
     */
    public void clearHistory() {
        LlmClient.Message systemMsg = conversationHistory.get(0);
        conversationHistory.clear();
        conversationHistory.add(systemMsg);
    }

    private void pruneHistoricalImagePayloads() {
        int messageCount = 0;
        int imageCount = 0;
        for (int i = 0; i < conversationHistory.size(); i++) {
            LlmClient.Message message = conversationHistory.get(i);
            int images = message.imagePartCount();
            if (images <= 0) {
                continue;
            }
            conversationHistory.set(i, message.withoutImageContent());
            messageCount++;
            imageCount += images;
        }
        if (imageCount > 0) {
            log.info("[{}] pruned historical image payloads before sub-agent turn: messages={}, images={}",
                    name, messageCount, imageCount);
        }
    }

    /**
     * LSP 诊断不是外部工具调用，由 ToolRegistry 内部缓冲注入各角色对话。
     */
    private void injectPendingLspDiagnostics(PrintStream out) {
        LspDiagnosticReport report = toolRegistry.flushPendingLspDiagnostics();
        if (report == null || report.isEmpty()) {
            return;
        }
        conversationHistory.add(LlmClient.Message.user(report.promptText()));
        out.println(report.displayText());
        log.info("[{}] injected LSP diagnostics into sub-agent conversation", name);
    }

    private static boolean failedCheckpointRead(ToolExecutionResult result) {
        String text = result.result();
        return result.timedOut() || text == null || text.startsWith("工具执行失败")
                || text.startsWith("读取文件失败") || text.startsWith("用户取消")
                || text.startsWith("🛡️") || text.startsWith("[HITL]");
    }

    private boolean allowedToolCalls(List<LlmClient.ToolCall> calls, List<LlmClient.Tool> visible) {
        if (!narrowedTools && checkpointFiles == null && routedModel == null) return true;
        for (LlmClient.ToolCall call : calls) {
            if (call.function() == null || visible == null
                    || visible.stream().noneMatch(tool -> tool.name().equals(call.function().name()))) return false;
            if (checkpointFiles != null) {
                try {
                    String raw = JSON_MAPPER.readTree(call.function().arguments()).path("path").textValue();
                    if (raw == null) return false;
                    Path root = Path.of(toolRegistry.getProjectPath()).toRealPath();
                    Path requested = root.resolve(Path.of(raw));
                    if (!requested.equals(requested.normalize()) || !checkpointFiles.contains(requested)
                            || !requested.equals(requested.toRealPath())) return false;
                } catch (IOException | RuntimeException invalid) {
                    return false;
                }
            }
        }
        return true;
    }

    private List<ToolExecutionResult> executeToolCalls(List<LlmClient.ToolCall> toolCalls) {
        List<ToolInvocation> invocations = new ArrayList<>();
        for (LlmClient.ToolCall toolCall : toolCalls) {
            String toolName = toolCall.function().name();
            String toolArgs = toolCall.function().arguments();
            log.info("[{}] scheduling tool: {}", name, toolName);
            log.debug("[{}] tool args [{}]: {}", name, toolName, toolArgs);
            invocations.add(new ToolInvocation(toolCall.id(), toolName, toolArgs));
        }

        if (invocations.size() > 1) {
            log.info("[{}] executing {} tool calls in parallel", name, invocations.size());
        }
        return toolRegistry.executeTools(invocations, accessContext());
    }

    private void appendImageToolMessages(List<ToolExecutionResult> toolResults) {
        if (toolResults == null || toolResults.isEmpty()) {
            return;
        }
        for (ToolExecutionResult result : toolResults) {
            if (!result.hasImageParts()) {
                continue;
            }
            List<LlmClient.ContentPart> parts = new ArrayList<>();
            parts.add(LlmClient.ContentPart.text("工具 " + result.name() + " 返回了图片内容，请结合上面的工具文本结果分析。"));
            parts.addAll(result.imageParts());
            conversationHistory.add(LlmClient.Message.user(parts));
        }
    }

    private static void printToolCalls(PrintStream out, List<LlmClient.ToolCall> toolCalls) {
        Map<String, List<LlmClient.ToolCall>> grouped = new LinkedHashMap<>();
        for (LlmClient.ToolCall tc : toolCalls) {
            grouped.computeIfAbsent(tc.function().name(), k -> new ArrayList<>()).add(tc);
        }
        for (var group : grouped.entrySet()) {
            String toolName = group.getKey();
            List<LlmClient.ToolCall> calls = group.getValue();
            out.println(AnsiStyle.subtle("  " + toolLabel(toolName, calls.size())));
            for (LlmClient.ToolCall tc : calls) {
                String detail = extractKeyParam(toolName, tc.function().arguments());
                if (!detail.isEmpty()) {
                    out.println(AnsiStyle.subtle("    └ " + detail));
                }
            }
        }
    }

    private static String toolLabel(String toolName, int count) {
        return switch (toolName) {
            case "read_file" -> "📖 读取 " + count + " 个文件";
            case "write_file" -> "✏️ 写入 " + count + " 个文件";
            case "list_dir" -> "📂 列出 " + count + " 个目录";
            case "execute_command" -> "⚡ 执行 " + count + " 条命令";
            case "create_project" -> "🏗️ 创建 " + count + " 个项目";
            case "search_code" -> "🔍 搜索代码 " + count + " 次";
            case "web_search" -> "🌐 联网搜索 " + count + " 次";
            case "web_fetch" -> "📰 抓取 " + count + " 个网页";
            case "save_memory" -> "💾 保存长期记忆 " + count + " 条";
            default -> toolName != null && toolName.startsWith("mcp__")
                    ? formatMcpLabel(toolName, count)
                    : "🔧 " + toolName + " × " + count;
        };
    }

    private static String formatMcpLabel(String toolName, int count) {
        String[] parts = toolName.split("__", 3);
        String display = parts.length == 3 ? parts[1] + "." + parts[2] : toolName;
        return count == 1
                ? "🔌 调用 MCP 工具 " + display
                : "🔌 调用 MCP 工具 " + display + " × " + count;
    }

    private static String extractKeyParam(String toolName, String argsJson) {
        try {
            JsonNode node = JSON_MAPPER.readTree(argsJson);
            String key = switch (toolName) {
                case "read_file", "write_file", "list_dir" -> "path";
                case "execute_command" -> "command";
                case "create_project" -> "name";
                case "search_code", "web_search" -> "query";
                case "web_fetch" -> "url";
                case "save_memory" -> "fact";
                default -> null;
            };
            if (key == null) {
                return argsJson.length() > 80 ? argsJson.substring(0, 77) + "..." : argsJson;
            }
            String value = node.path(key).asText("");
            if (value.length() > 80) {
                value = value.substring(0, 77) + "...";
            }
            return value;
        } catch (Exception e) {
            return argsJson.length() > 80 ? argsJson.substring(0, 77) + "..." : argsJson;
        }
    }

    public String getName() {
        return name;
    }

    public AgentRole getRole() {
        return role;
    }

    private void recordTraceLlmCall(String source, LlmClient.ChatResponse response) {
        RunTraceCollector trace = toolRegistry.getTraceCollector();
        if (trace != null && response != null) {
            String model = routedModel == null ? "" : " [" + routedModel.alias() + " "
                    + routedModel.provider() + "/" + routedModel.model() + "]";
            trace.recordLlmCall(source + model, response.inputTokens(), response.outputTokens(), response.cachedInputTokens());
        }
    }

    /**
     * SubAgent 流式渲染器，分区展示 reasoning_content 与 content。
     *
     * 与 {@link com.paicli.agent.Agent.StreamRenderer} 使用同一策略应对
     * "content 开始后又追加 reasoning"的场景：迟到的 reasoning 会被累积到 lateReasoning，
     * 在 finish() 时以"🧠 补充思考"独立展示，避免混入结果区。
     */
    private static final class SubAgentStreamRenderer implements LlmClient.StreamListener {
        private final String agentName;
        private final AgentRole role;
        private final PrintStream out;
        private final StringBuilder pendingReasoning = new StringBuilder();
        private final StringBuilder lateReasoning = new StringBuilder();
        private TerminalMarkdownRenderer reasoningRenderer;
        private TerminalMarkdownRenderer contentRenderer;
        private boolean reasoningStarted;
        private boolean contentStarted;
        private boolean streamedOutput;

        private SubAgentStreamRenderer(String agentName, AgentRole role, PrintStream out) {
            this.agentName = agentName;
            this.role = role;
            this.out = out;
        }

        @Override
        public void onReasoningDelta(String delta) {
            if (delta == null || delta.isEmpty()) {
                return;
            }
            if (contentStarted) {
                lateReasoning.append(delta);
                return;
            }
            if (!reasoningStarted) {
                pendingReasoning.append(delta);
                if (pendingReasoning.toString().isBlank()) {
                    return;
                }
                out.println(AnsiStyle.heading("🧠 " + reasoningLabel() + " [" + agentName + "]"));
                reasoningRenderer = new TerminalMarkdownRenderer(out);
                reasoningRenderer.append(pendingReasoning.toString());
                pendingReasoning.setLength(0);
                reasoningStarted = true;
                streamedOutput = true;
            } else {
                reasoningRenderer.append(delta);
            }
            out.flush();
        }

        @Override
        public void onContentDelta(String delta) {
            if (delta == null || delta.isEmpty()) {
                return;
            }
            if (!contentStarted) {
                if (reasoningStarted && reasoningRenderer != null) {
                    reasoningRenderer.finish();
                    out.println();
                } else if (pendingReasoning.length() > 0 && !pendingReasoning.toString().isBlank()) {
                    // 实质 reasoning 尚未流出就被 content 打断：先补打思考过程再切到结果
                    out.println(AnsiStyle.heading("🧠 " + reasoningLabel() + " [" + agentName + "]"));
                    TerminalMarkdownRenderer r = new TerminalMarkdownRenderer(out);
                    r.append(pendingReasoning.toString());
                    r.finish();
                    out.println();
                    pendingReasoning.setLength(0);
                    reasoningStarted = true;
                }
                out.println(AnsiStyle.section("🤖 " + contentLabel() + " [" + agentName + "]"));
                contentRenderer = new TerminalMarkdownRenderer(out);
                contentStarted = true;
                streamedOutput = true;
            }
            contentRenderer.append(delta);
            out.flush();
        }

        private String reasoningLabel() {
            return switch (role) {
                case PLANNER -> "规划思考";
                case WORKER -> "执行思考";
                case REVIEWER -> "审查思考";
            };
        }

        private String contentLabel() {
            // 故意区分：PLANNER/REVIEWER 不调用工具，content 一定是最终输出，用"结果"；
            // WORKER 可能在 tool_calls 前先 narrate，用"输出"避免"结果"暗示已经完成。
            return switch (role) {
                case PLANNER -> "规划结果";
                case WORKER -> "执行输出";
                case REVIEWER -> "审查结果";
            };
        }

        /**
         * 在两次迭代（通常是 tool-call 分支）之间调用：收尾当前渲染器并重置状态，
         * 让下一轮迭代的 reasoning/content 能重新打印各自的标题。
         */
        private void resetBetweenIterations() {
            if (reasoningRenderer != null) {
                reasoningRenderer.finish();
                reasoningRenderer = null;
            }
            if (contentRenderer != null) {
                contentRenderer.finish();
                contentRenderer = null;
            }
            String late = lateReasoning.toString().trim();
            if (!late.isEmpty()) {
                out.println();
                out.println(AnsiStyle.heading("🧠 补充思考 [" + agentName + "]"));
                TerminalMarkdownRenderer r = new TerminalMarkdownRenderer(out);
                r.append(late);
                r.finish();
                lateReasoning.setLength(0);
                streamedOutput = true;
            }
            pendingReasoning.setLength(0);
            reasoningStarted = false;
            contentStarted = false;
            if (streamedOutput) {
                out.println();
            }
        }

        private void finish() {
            if (reasoningRenderer != null) {
                reasoningRenderer.finish();
            }
            if (contentRenderer != null) {
                contentRenderer.finish();
            }
            String late = lateReasoning.toString().trim();
            if (!late.isEmpty()) {
                out.println();
                out.println(AnsiStyle.heading("🧠 补充思考 [" + agentName + "]"));
                TerminalMarkdownRenderer r = new TerminalMarkdownRenderer(out);
                r.append(late);
                r.finish();
                lateReasoning.setLength(0);
                streamedOutput = true;
            }
            if (streamedOutput) {
                out.println("\n");
            }
        }
    }
}
