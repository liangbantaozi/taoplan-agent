package com.paicli.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.config.PaiCliConfig;
import com.paicli.llm.LlmClient;
import com.paicli.memory.MemoryManager;
import com.paicli.runtime.CancellationContext;
import com.paicli.tool.ToolRegistry;
import com.paicli.trace.PlanTraceMetrics;
import com.paicli.trace.RunTraceCollector;
import com.paicli.util.AnsiStyle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * Agent 编排器 - Multi-Agent 系统的"主"
 *
 * 负责管理团队、分配任务、路由消息、解决冲突。
 * 采用主从架构：编排器是主，子代理是从。
 *
 * 协作流程：
 * 1. 用户提交任务 -> 编排器交给规划者
 * 2. 规划者拆解任务 -> 编排器解析计划
 * 3. 编排器按依赖顺序将子任务分配给执行者
 * 4. 执行者返回结果 -> 编排器交给检查者
 * 5. 检查者通过则完成，否则带上反馈重新分配给执行者
 * 6. 所有子任务完成后，编排器汇总返回最终结果
 *
 * 并行策略：
 * - 同一依赖批次内部 **并行** 执行（最多 Worker 池大小并发，默认 2）
 * - 每个并行步骤使用独立的 PrintStream 缓冲流式输出，批次结束后按 step_id 顺序 flush 到 stdout，
 *   避免多线程写同一个终端流造成交错，同时仍让用户看到结构化的执行过程
 * - 单步批次仍走直连流式路径，保持"实时打字"的观感
 * - Worker 通过 {@link java.util.concurrent.BlockingQueue} 池化分配，确保同一 Worker 不会被两个步骤并发占用
 * - Reviewer 在并行路径中按步骤即时创建独立实例，避免对话历史竞争
 */
public class AgentOrchestrator {
    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);
    private static final ObjectMapper mapper = new ObjectMapper();
    private static final int MAX_RETRIES_PER_STEP = 2;

    private final LlmClient llmClient;
    private final SubAgent planner;
    private final List<SubAgent> workers;
    private final SubAgent reviewer;
    private final MemoryManager memoryManager;
    private final ToolRegistry toolRegistry;
    private final PrintStream out;
    private Supplier<String> externalContextSupplier = () -> "";
    private String userTaskContext = "";
    private TeamRunBudget teamRunBudget;
    private boolean projectMemoryEnabled = true;
    private TeamModelRouting modelRouting;
    private com.paicli.skill.SkillRegistry skillRegistry;

    public void setProjectMemoryEnabled(boolean enabled) {
        projectMemoryEnabled = enabled;
    }

    private void selectProjectMemory(SubAgent agent, String query, int limit) {
        agent.setSavedProjectContext(projectMemoryEnabled
                ? memoryManager.buildTeamProjectContext(query, limit, toolRegistry.getProjectPath()) : "");
    }

    // 执行步骤的数据结构（package-private 供测试访问）
    record ExecutionStep(String id, String description, String type,
                                  List<String> dependencies, String result,
                                  StepStatus status) implements PlanTraceMetrics.TeamStepView {
        static ExecutionStep pending(String id, String description, String type, List<String> dependencies) {
            return new ExecutionStep(id, description, type, dependencies, null, StepStatus.PENDING);
        }

        ExecutionStep withResult(String result) {
            return new ExecutionStep(id, description, type, dependencies, result, StepStatus.COMPLETED);
        }

        ExecutionStep withFailed(String result) {
            return new ExecutionStep(id, description, type, dependencies, result, StepStatus.FAILED);
        }

        ExecutionStep started() {
            return new ExecutionStep(id, description, type, dependencies, result, StepStatus.RUNNING);
        }
    }

    enum StepStatus {
        PENDING, RUNNING, COMPLETED, FAILED
    }

    public AgentOrchestrator(LlmClient llmClient) {
        this(llmClient, new ToolRegistry(), new MemoryManager(llmClient));
    }

    public AgentOrchestrator(LlmClient llmClient, ToolRegistry toolRegistry) {
        this(llmClient, toolRegistry, new MemoryManager(llmClient));
    }

    public AgentOrchestrator(LlmClient llmClient, ToolRegistry toolRegistry, MemoryManager memoryManager) {
        this(llmClient, toolRegistry, memoryManager, System.out);
    }

    public AgentOrchestrator(LlmClient llmClient, ToolRegistry toolRegistry,
                             MemoryManager memoryManager, PrintStream out) {
        this.llmClient = llmClient;
        this.out = out == null ? System.out : out;
        this.toolRegistry = toolRegistry;
        this.toolRegistry.setContextProfile(memoryManager.getContextProfile());
        this.toolRegistry.setCurrentModel(llmClient.getProviderName(), llmClient.getModelName());
        memoryManager.setProjectPath(this.toolRegistry.getProjectPath());
        this.toolRegistry.setScopedMemorySaver(memoryManager::storeFact);
        this.planner = new SubAgent("planner", AgentRole.PLANNER, llmClient, toolRegistry);
        this.workers = List.of(
                new SubAgent("worker-1", AgentRole.WORKER, llmClient, toolRegistry),
                new SubAgent("worker-2", AgentRole.WORKER, llmClient, toolRegistry)
        );
        this.reviewer = new SubAgent("reviewer", AgentRole.REVIEWER, llmClient, toolRegistry);
        this.memoryManager = memoryManager;
    }

    public void setExternalContextSupplier(Supplier<String> externalContextSupplier) {
        this.externalContextSupplier = externalContextSupplier == null ? () -> "" : externalContextSupplier;
        planner.setExternalContextSupplier(this.externalContextSupplier);
        workers.forEach(worker -> worker.setExternalContextSupplier(this.externalContextSupplier));
        reviewer.setExternalContextSupplier(this.externalContextSupplier);
    }

    public AgentOrchestrator withConfiguredModelRouting(PaiCliConfig config) {
        return withModelRouting(TeamModelRouting.fromConfig(config, llmClient));
    }

    AgentOrchestrator withModelRouting(TeamModelRouting routing) {
        modelRouting = routing;
        planner.setPlannerRouting(routing);
        return this;
    }

    public boolean modelRoutingEnabled() {
        return modelRouting != null;
    }

    /**
     * 把 Skill 系统下发给所有 SubAgent。Multi-Agent 三个角色共享同一 SkillRegistry（索引一致），
     * 但共享同一 SkillContextBuffer——简化实现，避免角色级 buffer 隔离的工程开销。
     * 任务书 §3.6 描述的"角色独立 buffer"作为可观察的优化项暂未启用。
     */
    public void setSkillSystem(com.paicli.skill.SkillRegistry skillRegistry,
                               com.paicli.skill.SkillContextBuffer skillContextBuffer) {
        this.skillRegistry = skillRegistry;
        planner.setSkillRegistry(skillRegistry);
        planner.setSkillContextBuffer(skillContextBuffer);
        for (SubAgent worker : workers) {
            worker.setSkillRegistry(skillRegistry);
            worker.setSkillContextBuffer(skillContextBuffer);
        }
        reviewer.setSkillRegistry(skillRegistry);
        reviewer.setSkillContextBuffer(skillContextBuffer);
    }

    /**
     * 运行多 Agent 协作任务
     */
    public String run(String userInput) {
        return run(userInput, TeamRunBudget.fromSystemProperties());
    }

    public String run(String userInput, TeamRunBudget budget) {
        if (modelRoutingEnabled()) budget.requireMeteredResponses();
        String result = runTeam(userInput, budget);
        if (!modelRoutingEnabled() || budget.modelUsage().isEmpty()) return result;
        StringBuilder usage = new StringBuilder("\nTeam 模型用量（金额未知）\n");
        budget.modelUsage().entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(TeamRunBudget.ModelIdentity::alias)))
                .forEach(entry -> {
                    var identity = entry.getKey();
                    var item = entry.getValue();
                    usage.append("  %s (%s/%s) %d 次调用，%d 次用量未知，输入 %d / 输出 %d / 缓存输入 %d%n"
                            .formatted(identity.alias(), identity.provider(), identity.model(), item.calls(),
                                    item.calls() - item.meteredResponses(), item.input(), item.output(),
                                    item.cachedInput()));
                });
        return result + usage;
    }

    private String runTeam(String userInput, TeamRunBudget budget) {
        log.info("Multi-Agent run started: inputLength={}", userInput == null ? 0 : userInput.length());
        userTaskContext = userInput == null ? "" : userInput.trim();
        teamRunBudget = java.util.Objects.requireNonNull(budget);
        setTeamRunBudget(teamRunBudget);
        RunTraceCollector trace = toolRegistry.getTraceCollector();
        if (trace != null) {
            trace.startRun("team", userInput);
        }
        memoryManager.addUserMessage(userInput);
        if (CancellationContext.isCancelled()) {
            finishTrace(false, "用户取消");
            return "⏹️ 已取消当前多 Agent 任务。";
        }

        // 1. 规划阶段：让规划者拆解任务
        out.println(AnsiStyle.heading("📋 第一阶段：规划"));
        out.println("🧑‍💼 规划者正在分析任务...\n");

        AgentMessage planMessage = AgentMessage.task("orchestrator",
                modelRoutingEnabled() ? userInput : "请为以下任务制定执行计划：\n" + userInput);
        selectProjectMemory(planner, userTaskContext, 256);
        AgentMessage planResult = planner.execute(planMessage, out);
        planner.clearHistory();
        if (CancellationContext.isCancelled()) {
            finishTrace(false, "用户取消");
            return "⏹️ 已取消当前多 Agent 任务。";
        }

        if (planResult.type() == AgentMessage.Type.ERROR) {
            finishTrace(false, planResult.content());
            return "❌ 规划阶段失败，规划者 LLM 调用出错：" + planResult.content();
        }
        if (planResult.content() == null || planResult.content().isBlank()) {
            finishTrace(false, "规划者未能生成有效计划");
            return "❌ 规划失败：规划者未能生成有效计划";
        }

        // 2. 解析计划
        List<ExecutionStep> steps;
        TeamModelRouting.Plan routedPlan = null;
        if (modelRoutingEnabled()) {
            try {
                JsonNode root = REVIEW_JSON.readTree(unfenceJson(planResult.content()));
                steps = parsePlan(root);
                routedPlan = modelRouting.validate(root, steps);
            } catch (JsonProcessingException | IllegalArgumentException e) {
                String failure = e instanceof IllegalArgumentException ? e.getMessage() : "路由计划 JSON 无效";
                finishTrace(false, failure);
                return "❌ 规划失败：" + failure;
            }
        } else {
            steps = parsePlan(planResult.content());
        }
        if (steps.isEmpty()) {
            finishTrace(false, "无法解析执行计划");
            return "❌ 规划失败：无法解析执行计划\n原始输出:\n" + planResult.content();
        }
        recordTracePlanMetrics(PlanTraceMetrics.fromTeamSteps(steps));

        out.println(AnsiStyle.heading("📋 执行计划"));
        out.println(summarizeSteps(steps) + "\n");

        // 3. 执行阶段：按依赖顺序分配给执行者
        out.println(AnsiStyle.heading("⚡ 第二阶段：执行"));
        int singleStepCursor = 0;
        int batchIndex = 0;

        while (true) {
            if (CancellationContext.isCancelled()) {
                finishTrace(false, "用户取消");
                return "⏹️ 已取消当前多 Agent 任务。";
            }
            List<ExecutionStep> executable = getExecutableSteps(steps);
            if (executable.isEmpty()) {
                break;
            }
            batchIndex++;

            if (executable.size() == 1) {
                // 单步批次：直接串行流式输出，保持实时打字观感
                ExecutionStep step = executable.get(0);
                SubAgent worker = workers.get(singleStepCursor % workers.size());
                singleStepCursor++;
                StepHandoff context = StepHandoff.forStep(userTaskContext, steps, step);
                runStep(step, steps, worker, reviewer, context, out, assignment(routedPlan, step));
                worker.clearHistory();
            } else {
                // 多步批次：真正并行执行，每步用独立的 PrintStream 缓冲，完成后按 step_id 顺序 flush
                out.println("⚡ 批次 #" + batchIndex + "：" + executable.size()
                        + " 个独立步骤并行执行（最多 " + workers.size() + " 个并发 Worker）\n");
                runBatchParallel(executable, steps, routedPlan);
            }
        }

        // 5. 处理因前置失败而无法执行的残留步骤（显式提示用户）
        for (ExecutionStep step : steps) {
            if (step.status() == StepStatus.PENDING) {
                out.println("⏭️ 步骤 [" + step.id() + "] 因前置步骤失败被跳过: " + step.description());
            }
        }

        // 6. 汇总结果
        String finalReviewFailure = null;
        if (routedPlan != null && steps.stream().allMatch(step -> step.status() == StepStatus.COMPLETED)) {
            finalReviewFailure = reviewRoutedResult(routedPlan, steps);
        }
        String finalResult = buildFinalResult(steps, finalReviewFailure);
        if (routedPlan != null && finalReviewFailure == null
                && steps.stream().allMatch(step -> step.status() == StepStatus.COMPLETED)) {
            finalResult += "\n✅ 最终审查通过。\n";
        }
        memoryManager.addAssistantMessage("[多Agent结果] " + finalResult);

        String failureReason = teamRunBudget.exhaustedReason();
        if (failureReason == null) {
            failureReason = steps.stream().filter(step -> step.status() == StepStatus.FAILED)
                    .map(step -> "[" + step.id() + "] " + step.result()).findFirst().orElse(finalReviewFailure);
        }
        finishTrace(!finalResult.startsWith("⚠️") && !finalResult.startsWith("❌"), failureReason);
        return finalResult;
    }

    /**
     * 解析规划者输出的 JSON 计划
     */
    List<ExecutionStep> parsePlan(String planJson) {
        try {
            String cleaned = planJson.replaceAll("```json\\s*", "")
                    .replaceAll("```\\s*", "")
                    .trim();

            // Models commonly introduce an otherwise valid JSON plan with one explanatory sentence.
            // Parse from the first object instead of requiring JSON to be the first output character.
            int jsonStart = cleaned.indexOf('{');
            if (jsonStart > 0) {
                cleaned = cleaned.substring(jsonStart);
            }

            return parsePlan(mapper.readTree(cleaned));
        } catch (Exception e) {
            log.error("Failed to parse plan JSON", e);
            return List.of();
        }
    }

    private List<ExecutionStep> parsePlan(JsonNode root) {
        if (root == null) return List.of();
        JsonNode stepsNode = root.path("steps");

        if (!stepsNode.isArray() || stepsNode.isEmpty()) {
            // 尝试 "tasks" 字段（兼容 Plan-and-Execute 的格式）
            stepsNode = root.path("tasks");
        }

        if (!stepsNode.isArray() || stepsNode.isEmpty()) {
            log.warn("Plan JSON has no 'steps' or 'tasks' array");
            return List.of();
        }

        List<ExecutionStep> steps = new ArrayList<>();
        Map<String, String> idMapping = new HashMap<>();
        int stepIndex = 1;

        // 第一遍：创建步骤（重编号）
        for (JsonNode stepNode : stepsNode) {
            String originalId = stepNode.path("id").asText();
            String newId = "step_" + stepIndex++;
            idMapping.put(originalId, newId);

            String description = stepNode.path("description").asText();
            String type = stepNode.path("type").asText("COMMAND");
            steps.add(ExecutionStep.pending(newId, description, type, new ArrayList<>()));
        }

        // 第二遍：建立依赖
        stepIndex = 1;
        for (JsonNode stepNode : stepsNode) {
            String newId = "step_" + stepIndex++;
            JsonNode depsNode = stepNode.path("dependencies");
            if (depsNode.isArray()) {
                List<String> deps = new ArrayList<>();
                for (JsonNode dep : depsNode) {
                    String mapped = idMapping.getOrDefault(dep.asText(), dep.asText());
                    deps.add(mapped);
                }
                // 替换步骤的依赖
                int idx = stepIndex - 2;
                if (idx >= 0 && idx < steps.size()) {
                    ExecutionStep old = steps.get(idx);
                    steps.set(idx, new ExecutionStep(old.id(), old.description(), old.type(),
                            deps, old.result(), old.status()));
                }
            }
        }

        return steps;
    }

    /**
     * 获取当前可执行的步骤（依赖已全部完成）
     */
    List<ExecutionStep> getExecutableSteps(List<ExecutionStep> steps) {
        Map<String, StepStatus> statusMap = new HashMap<>();
        for (ExecutionStep step : steps) {
            statusMap.put(step.id(), step.status());
        }

        return steps.stream()
                .filter(step -> step.status() == StepStatus.PENDING)
                .filter(step -> step.dependencies().stream()
                        .allMatch(dep -> statusMap.get(dep) == StepStatus.COMPLETED))
                .toList();
    }

    private enum ReviewDecision { APPROVED, REJECTED, UNCONFIRMED }

    private static final ObjectMapper REVIEW_JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private static ReviewDecision reviewDecision(String content) {
        if (content == null || content.isBlank()) return ReviewDecision.UNCONFIRMED;
        try {
            JsonNode approved = REVIEW_JSON.readTree(unfenceJson(content)).path("approved");
            if (!approved.isBoolean()) return ReviewDecision.UNCONFIRMED;
            return approved.booleanValue() ? ReviewDecision.APPROVED : ReviewDecision.REJECTED;
        } catch (JsonProcessingException e) {
            return ReviewDecision.UNCONFIRMED;
        }
    }

    private static String unfenceJson(String content) {
        String json = content.strip();
        if (json.startsWith("```") && json.endsWith("```") && json.length() >= 6) {
            json = json.substring(3, json.length() - 3).strip();
            if (json.startsWith("json")) json = json.substring(4).stripLeading();
        }
        return json;
    }

    boolean parseReviewApproval(String reviewContent) {
        return reviewDecision(reviewContent) == ReviewDecision.APPROVED;
    }

    /**
     * 按问题、建议的顺序合并反馈，重复内容只保留第一次。
     */
    String parseReviewIssues(String reviewContent) {
        String fallback = "审查未通过，请改进执行结果";
        if (reviewContent == null || reviewContent.isBlank()) return fallback;
        try {
            JsonNode root = REVIEW_JSON.readTree(unfenceJson(reviewContent));
            Set<String> feedback = new LinkedHashSet<>();
            for (String field : List.of("issues", "suggestions")) {
                JsonNode entries = root.path(field);
                if (!entries.isArray()) continue;
                for (JsonNode entry : entries) {
                    String text = entry.textValue();
                    if (text != null && !text.isBlank()) feedback.add(text.strip());
                }
            }
            if (!feedback.isEmpty()) return "- " + String.join("\n- ", feedback);
            String summary = root.path("summary").textValue();
            return summary == null || summary.isBlank() ? fallback : summary.strip();
        } catch (JsonProcessingException ignored) {
            return fallback;
        }
    }

    /**
     * 获取记忆管理器
     */
    public MemoryManager getMemoryManager() {
        return memoryManager;
    }

    /**
     * 获取工具注册表（用于同步项目路径）
     */
    public ToolRegistry getToolRegistry() {
        return toolRegistry;
    }

    private synchronized void updateStep(List<ExecutionStep> steps, String stepId, ExecutionStep updated) {
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).id().equals(stepId)) {
                steps.set(i, updated);
                return;
            }
        }
    }

    /**
     * 并行执行一批相互独立的步骤。
     *
     * 每个步骤获取一个 Worker（池化，避免同一 Worker 被两个步骤并发占用），同时创建独立的 Reviewer 实例，
     * 流式输出写入步骤本地的 ByteArrayOutputStream；所有任务完成后按 step_id 顺序将缓冲区 flush 到 stdout。
     */
    private void runBatchParallel(List<ExecutionStep> batch, List<ExecutionStep> steps,
                                  TeamModelRouting.Plan routedPlan) {
        int parallelism = Math.min(batch.size(), workers.size());
        ExecutorService executor = Executors.newFixedThreadPool(parallelism, r -> {
            Thread t = new Thread(r, "paicli-multi-agent");
            t.setDaemon(true);
            return t;
        });
        BlockingQueue<SubAgent> workerPool = new LinkedBlockingQueue<>(workers);
        Map<String, ByteArrayOutputStream> buffers = new ConcurrentHashMap<>();
        List<Future<?>> futures = new ArrayList<>();

        List<ExecutionStep> batchStart = List.copyOf(steps);
        for (ExecutionStep step : batch) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            buffers.put(step.id(), baos);
            PrintStream stepOut = new PrintStream(baos, true, StandardCharsets.UTF_8);
            StepHandoff context = StepHandoff.forStep(userTaskContext, batchStart, step);

            futures.add(executor.submit(() -> {
                SubAgent worker = null;
                SubAgent localReviewer = new SubAgent(
                        "reviewer-" + step.id(), AgentRole.REVIEWER, llmClient, toolRegistry);
                localReviewer.setTeamRunBudget(teamRunBudget);
                try {
                    worker = workerPool.take();
                    runStep(step, steps, worker, localReviewer, context, stepOut, assignment(routedPlan, step));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    updateStep(steps, step.id(), step.withFailed("并行执行被中断"));
                    stepOut.println("❌ 步骤 [" + step.id() + "] 被中断\n");
                } catch (RuntimeException e) {
                    log.error("Parallel step {} failed unexpectedly", step.id(), e);
                    updateStep(steps, step.id(), step.withFailed("并行执行异常: " + e.getMessage()));
                    stepOut.println("❌ 步骤 [" + step.id() + "] 并行执行异常：" + e.getMessage() + "\n");
                } finally {
                    if (worker != null) {
                        worker.clearHistory();
                        workerPool.offer(worker);
                    }
                    stepOut.flush();
                }
                return null;
            }));
        }

        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("Batch wait interrupted");
            } catch (ExecutionException e) {
                log.error("Parallel step task failed", e.getCause());
            }
        }
        executor.shutdownNow();

        // 按 step_id 顺序 flush 各步骤的缓冲输出，保证用户看到的执行过程有稳定顺序
        for (ExecutionStep step : batch) {
            ByteArrayOutputStream buf = buffers.get(step.id());
            if (buf != null && buf.size() > 0) {
                out.print(buf.toString(StandardCharsets.UTF_8));
                out.flush();
            }
        }
    }

    /**
     * 执行单个步骤（Worker 执行 + Reviewer 审查 + 最多 2 次重试）。
     *
     * 此方法被串行和并行两条路径共享，通过 {@code out} 控制流式输出目的地。
     */
    private void runStep(ExecutionStep step, List<ExecutionStep> steps,
                         SubAgent worker, SubAgent reviewer, StepHandoff context, PrintStream out,
                         TeamModelRouting.Assignment assignment) {
        if (assignment != null) {
            worker = routedAgent("worker-" + step.id(), AgentRole.WORKER, assignment.worker(), false);
            reviewer = routedAgent("reviewer-" + step.id(), AgentRole.REVIEWER, assignment.reviewer(), false);
        }
        out.println("🛠️ " + worker.getName() + " 执行步骤 [" + step.id() + "]: " + step.description());
        recordTraceStep("team step " + step.id());
        String acceptance = assignment == null ? "" : "\n验收条件：" + assignment.acceptance();
        AgentMessage task = AgentMessage.task("orchestrator", step.description() + acceptance);
        StepVerification verification = new StepVerification(toolRegistry);
        String lastResult = null;
        String feedback = null;
        selectProjectMemory(worker, step.description(), 192);
        boolean upgraded = false;

        for (int attempt = 0; attempt <= MAX_RETRIES_PER_STEP; attempt++) {
            if (CancellationContext.isCancelled()) {
                failStep(step, steps, out, "用户取消", lastResult);
                return;
            }
            if (feedback != null) {
                out.println("⚠️ 步骤 [" + step.id() + "] 重新执行，反馈：" + feedback);
            }
            verification.beginAttempt();
            AgentMessage result = worker.executeWithHandoff(task, context, feedback, out, verification);
            if (assignment != null && !upgraded && result.type() == AgentMessage.Type.ERROR
                    && SubAgent.ROUTED_HANDOFF_TOO_LARGE.equals(result.content())
                    && !CancellationContext.isCancelled() && teamRunBudget.checkWithinBudget()) {
                TeamModelRouting.Target larger = modelRouting.largerWindow(assignment.worker(),
                        toolRegistry.getContextProfile().maxContextWindow());
                if (larger != null) {
                    upgraded = true;
                    out.println("📦 接收窗口不足，改用已授权别名 " + larger.alias());
                    recordTraceStep("team route " + step.id() + " window upgrade " + larger.alias());
                    worker = routedAgent(worker.getName(), AgentRole.WORKER, larger, false);
                    selectProjectMemory(worker, step.description(), 192);
                    result = worker.executeWithHandoff(task, context, feedback, out, verification);
                }
            }
            if (CancellationContext.isCancelled()) {
                failStep(step, steps, out, "用户取消", lastResult);
                return;
            }
            if (result.type() == AgentMessage.Type.ERROR) {
                failStep(step, steps, out, "执行失败：" + result.content(), lastResult);
                return;
            }
            if (result.content() == null || result.content().isBlank()) {
                failStep(step, steps, out, "执行结果为空", lastResult);
                return;
            }
            lastResult = result.content();
            boolean skip = shouldSkipStepReview(step);
            ReviewDecision decision = ReviewDecision.UNCONFIRMED;
            if (!skip && verification.unavailable() == null && verification.failure() == null) {
                out.println("🔍 " + reviewer.getName() + " 正在审查步骤 [" + step.id() + "] 的结果...");
                AgentMessage review;
                try {
                    review = reviewer.review(buildReviewTask(step) + acceptance + "\n工具证据：" + verification.summary(),
                            lastResult, out, verification);
                } catch (RuntimeException e) {
                    teamRunBudget.recordFailedLlmCall();
                    failStep(step, steps, out, "审查未确认：调用异常", lastResult);
                    return;
                } finally {
                    reviewer.clearHistory();
                }
                if (CancellationContext.isCancelled()) {
                    failStep(step, steps, out, "用户取消", lastResult);
                    return;
                }
                if (review.type() == AgentMessage.Type.ERROR) {
                    String reason = teamRunBudget.exhaustedReason();
                    failStep(step, steps, out, "审查未确认：" + (reason == null ? "调用失败" : reason), lastResult);
                    return;
                }
                decision = reviewDecision(review.content());
                if (decision == ReviewDecision.UNCONFIRMED) {
                    failStep(step, steps, out, "审查未确认：无有效布尔审批结果", lastResult);
                    return;
                }
                if (decision == ReviewDecision.REJECTED) feedback = parseReviewIssues(review.content());
            }

            if (verification.unavailable() != null) {
                failStep(step, steps, out, "验证未确认：" + verification.unavailable(), lastResult);
                return;
            }
            String failure = verification.failure();
            if (failure != null) {
                feedback = "步骤验证失败：" + failure;
            } else if (skip || decision == ReviewDecision.APPROVED) {
                String label = skip ? "明确只读，跳过逐步骤审查" : "审查通过";
                out.println("✅ 步骤 [" + step.id() + "] " + label + "。" + verification.summary());
                updateStep(steps, step.id(), step.withResult(verification.summary() + "。Worker 结果：" + lastResult));
                return;
            }
            if (verification.denied()) {
                failStep(step, steps, out, "操作被拒绝或跳过，停止重试", lastResult);
                return;
            }
            if (attempt == MAX_RETRIES_PER_STEP) {
                String reason = failure == null ? "审查重试耗尽：" : "验证重试耗尽：";
                failStep(step, steps, out, reason + feedback, lastResult);
            }
        }
    }

    private static TeamModelRouting.Assignment assignment(TeamModelRouting.Plan plan, ExecutionStep step) {
        return plan == null ? null : plan.assignments().get(step.id());
    }

    private SubAgent routedAgent(String name, AgentRole role, TeamModelRouting.Target target, boolean finalReview) {
        SubAgent agent = new SubAgent(name, role, target.client(), toolRegistry);
        agent.setRoutedModel(target.usageIdentity(), finalReview);
        agent.setTeamRunBudget(teamRunBudget);
        if (!finalReview) {
            agent.setExternalContextSupplier(externalContextSupplier);
            agent.setSkillRegistry(skillRegistry);
        }
        return agent;
    }

    private String reviewRoutedResult(TeamModelRouting.Plan plan, List<ExecutionStep> steps) {
        recordTraceStep("team final review " + plan.finalReviewer().alias());
        SubAgent finalReviewer = routedAgent("final-reviewer", AgentRole.REVIEWER, plan.finalReviewer(), true);
        StringBuilder task = new StringBuilder("""
                汇总复核用户原始任务和各步执行证据，检查各验收条件及整体目标。
                证据不足则拒绝，命令退出码为 0 无法单独证明测试通过。
                仅返回 JSON 对象，包含布尔 approved 和 issues 数组。
                """);
        for (ExecutionStep step : steps) {
            task.append(step.id()).append(" 验收条件：").append(plan.assignments().get(step.id()).acceptance())
                    .append('\n');
        }
        AgentMessage result = finalReviewer.executeWithHandoff(AgentMessage.task("orchestrator", task.toString()),
                new StepHandoff(userTaskContext, List.copyOf(steps)), null, out, null);
        if (CancellationContext.isCancelled()) return "最终审查已取消";
        if (result.type() == AgentMessage.Type.ERROR) return "最终审查未确认：" + result.content();
        return switch (reviewDecision(result.content())) {
            case APPROVED -> null;
            case REJECTED -> "最终审查拒绝：" + parseReviewIssues(result.content());
            case UNCONFIRMED -> "最终审查未确认：无有效布尔审批结果";
        };
    }

    private void failStep(ExecutionStep step, List<ExecutionStep> steps, PrintStream out,
                          String reason, String lastResult) {
        String retained = lastResult == null ? "" : "\n最后执行结果（未验收）：" + lastResult;
        updateStep(steps, step.id(), step.withFailed(reason + retained));
        out.println("❌ 步骤 [" + step.id() + "] " + reason);
    }

    private void recordTracePlanMetrics(PlanTraceMetrics metrics) {
        RunTraceCollector trace = toolRegistry.getTraceCollector();
        if (trace != null) {
            trace.recordPlanMetrics(metrics);
        }
    }

    private void recordTraceStep(String label) {
        RunTraceCollector trace = toolRegistry.getTraceCollector();
        if (trace != null) {
            trace.recordStep(label);
        }
    }

    private void finishTrace(boolean success, String error) {
        RunTraceCollector trace = toolRegistry.getTraceCollector();
        if (trace != null) {
            trace.finishRun(success, error);
        }
    }

    private void setTeamRunBudget(TeamRunBudget budget) {
        planner.setTeamRunBudget(budget);
        workers.forEach(worker -> worker.setTeamRunBudget(budget));
        reviewer.setTeamRunBudget(budget);
    }

    /**
     * 只对用户明确限定"只读 + 禁止写入/命令"且 Planner 标注为只读类型的步骤跳过逐步复审。
     * 这不放宽 Worker 的工具策略；任何其他类型仍走完整 Reviewer 和重试链路。
     */
    boolean shouldSkipStepReview(ExecutionStep step) {
        if (step == null || !isExplicitReadOnlyTask()) {
            return false;
        }
        String type = step.type() == null ? "" : step.type().trim().toUpperCase(Locale.ROOT);
        return "FILE_READ".equals(type) || "ANALYSIS".equals(type);
    }

    private boolean isExplicitReadOnlyTask() {
        String task = userTaskContext.toLowerCase(Locale.ROOT);
        boolean readOnly = task.contains("只读") || task.contains("read-only") || task.contains("read only");
        boolean noWrite = task.contains("不得修改") || task.contains("禁止修改")
                || task.contains("不要修改") || task.contains("不修改文件")
                || task.contains("do not modify") || task.contains("no file changes");
        boolean noCommand = task.contains("不得执行 shell") || task.contains("禁止执行 shell")
                || task.contains("不得执行命令") || task.contains("禁止执行命令")
                || task.contains("do not run commands") || task.contains("no shell commands");
        return readOnly && noWrite && noCommand;
    }

    public record ReadOnlyBatch(int completedBatch, boolean finished, String summary) {}

    /**
     * Explicitly execute one read-only DAG batch. Batch zero starts a fresh run.
     * The caller supplies a private local directory, an independently managed AES key,
     * and an authorization identity that changes when model or access policy changes.
     */
    public synchronized ReadOnlyBatch runReadOnlyBatch(String task, java.nio.file.Path privateDirectory,
            javax.crypto.SecretKey key, String authorization, Set<java.nio.file.Path> allowedFiles,
            int completedBatch) throws java.io.IOException {
        if (modelRoutingEnabled()) throw new IllegalStateException("只读检查点仅允许固定单模型");
        if (task == null || task.isBlank() || authorization == null || authorization.isBlank()
                || completedBatch < 0 || completedBatch > 64) {
            throw new IllegalArgumentException("检查点需要原始任务、有效授权和批次号");
        }
        allowedFiles = Set.copyOf(allowedFiles);
        java.nio.file.Path root = java.nio.file.Path.of(toolRegistry.getProjectPath()).toRealPath();
        TeamReadOnlyCheckpoint store = new TeamReadOnlyCheckpoint(privateDirectory, root, key);
        var identity = new TeamReadOnlyCheckpoint.Identity(root.toString(), llmClient.getProviderName(),
                llmClient.getModelName(), llmClient.maxContextWindow(), llmClient.supportsTools(),
                llmClient.getClass().getName(), authorization, task);
        Map<String, String> hashes = TeamReadOnlyCheckpoint.fingerprint(root, allowedFiles);
        Set<java.nio.file.Path> readable = new HashSet<>();
        allowedFiles.forEach(file -> readable.add(root.resolve(file)));
        TeamRunBudget budget;
        List<ExecutionStep> steps;
        if (completedBatch == 0) {
            budget = TeamRunBudget.fromSystemProperties();
            budget.requireMeteredResponses();
            requireActiveBatch();
            store.claim(0);
            SubAgent restrictedPlanner = checkpointAgent("planner", AgentRole.PLANNER, budget, readable);
            AgentMessage plan = restrictedPlanner.execute(AgentMessage.task("orchestrator",
                    "请为以下任务制定执行计划：仅可只读读取已授权文件，步骤限 FILE_READ / ANALYSIS。\n" + task), out);
            if (plan.type() == AgentMessage.Type.ERROR || plan.content() == null) {
                throw new java.io.IOException("只读检查点规划失败");
            }
            steps = parseReadOnlyPlan(plan.content());
        } else {
            TeamReadOnlyCheckpoint.State saved = store.load(completedBatch);
            if (!identity.equals(saved.identity()) || !hashes.equals(saved.sourceHashes())) {
                throw new java.io.IOException("检查点的任务、项目文件、模型或授权已变化");
            }
            steps = new ArrayList<>(saved.steps());
            validateReadOnlyPlan(steps);
            if (steps.stream().allMatch(step -> step.status() == StepStatus.COMPLETED)) {
                return new ReadOnlyBatch(completedBatch, true, buildFinalResult(steps, null));
            }
            budget = TeamRunBudget.resume(saved.budget());
            requireActiveBatch();
            store.claim(completedBatch);
        }
        validateReadOnlyPlan(steps);
        SubAgent worker = checkpointAgent("worker", AgentRole.WORKER, budget, readable);
        for (ExecutionStep step : getExecutableSteps(steps)) {
            requireActiveBatch();
            var handoff = StepHandoff.forStep(task, steps, step);
            var verification = new StepVerification(toolRegistry);
            var result = worker.executeWithHandoff(AgentMessage.task("orchestrator", step.description()),
                    handoff, null, out, verification);
            worker.clearHistory();
            if (result.type() != AgentMessage.Type.RESULT || result.content() == null
                    || result.content().isBlank() || verification.unavailable() != null) {
                throw new java.io.IOException("只读批次未完成，检查点停止");
            }
            updateStep(steps, step.id(), step.withResult("限定文件只读工具。Worker 结果：" + result.content()));
        }
        requireActiveBatch();
        if (!hashes.equals(TeamReadOnlyCheckpoint.fingerprint(root, allowedFiles)) || !budget.checkWithinBudget()) {
            throw new java.io.IOException("项目文件已变化或批次预算已耗尽");
        }
        int batch = completedBatch + 1;
        store.save(new TeamReadOnlyCheckpoint.State(batch, identity, hashes, budget.checkpoint(), steps));
        boolean finished = steps.stream().allMatch(step -> step.status() == StepStatus.COMPLETED);
        return new ReadOnlyBatch(batch, finished, finished ? buildFinalResult(steps, null) : "已完成只读批次 " + batch);
    }

    private SubAgent checkpointAgent(String name, AgentRole role, TeamRunBudget budget,
                                     Set<java.nio.file.Path> readable) {
        SubAgent agent = new SubAgent(name, role, llmClient, toolRegistry, readable);
        agent.setTeamRunBudget(budget);
        return agent;
    }

    private static void requireActiveBatch() throws java.io.IOException {
        if (CancellationContext.isCancelled()) throw new java.io.IOException("只读批次已取消");
    }

    private List<ExecutionStep> parseReadOnlyPlan(String output) throws java.io.IOException {
        String json = output.strip();
        if (json.startsWith("```") && json.endsWith("```") && json.length() >= 6) {
            json = json.substring(3, json.length() - 3).strip();
            if (json.startsWith("json")) json = json.substring(4).stripLeading();
        }
        JsonNode root = REVIEW_JSON.readTree(json);
        JsonNode nodes = root == null ? null : root.get("steps");
        if (nodes == null || !nodes.isArray() || nodes.isEmpty() || nodes.size() > 64) {
            throw new java.io.IOException("只读计划需要有效的 steps 数组");
        }
        Set<String> ids = new HashSet<>();
        for (JsonNode node : nodes) {
            JsonNode dependencies = node.get("dependencies");
            if (!node.path("id").isTextual() || node.path("id").asText().isBlank()
                    || !ids.add(node.path("id").asText()) || !node.path("description").isTextual()
                    || !node.path("type").isTextual() || (dependencies != null && !dependencies.isArray())) {
                throw new java.io.IOException("只读计划包含无效或重复的步骤");
            }
        }
        for (JsonNode node : nodes) {
            Set<String> uniqueDeps = new HashSet<>();
            for (JsonNode dep : node.path("dependencies")) {
                if (!dep.isTextual() || !ids.contains(dep.asText()) || !uniqueDeps.add(dep.asText())) {
                    throw new java.io.IOException("只读计划包含未知或重复的依赖");
                }
            }
        }
        return parsePlan(mapper.writeValueAsString(root));
    }

    private void validateReadOnlyPlan(List<ExecutionStep> steps) throws java.io.IOException {
        if (steps.isEmpty() || steps.size() > 64) throw new java.io.IOException("检查点计划规模无效");
        List<ExecutionStep> pending = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ExecutionStep step : steps) {
            if (!seen.add(step.id()) || step.description().isBlank()
                    || !Set.of("FILE_READ", "ANALYSIS").contains(step.type().strip().toUpperCase(Locale.ROOT))
                    || !(step.status() == StepStatus.COMPLETED || step.status() == StepStatus.PENDING)
                    || (step.status() == StepStatus.COMPLETED) != (step.result() != null)) {
                throw new java.io.IOException("检查点步骤状态或类型无效");
            }
            pending.add(ExecutionStep.pending(step.id(), step.description(), step.type(), step.dependencies()));
        }
        Set<String> completed = new HashSet<>();
        steps.stream().filter(step -> step.status() == StepStatus.COMPLETED)
                .forEach(step -> completed.add(step.id()));
        while (true) {
            List<ExecutionStep> next = getExecutableSteps(pending);
            if (next.isEmpty() || next.stream().noneMatch(step -> completed.contains(step.id()))) break;
            if (next.stream().anyMatch(step -> !completed.remove(step.id()))) {
                throw new java.io.IOException("检查点未处于完整批次边界");
            }
            for (ExecutionStep step : next) updateStep(pending, step.id(), step.withResult(""));
        }
        if (!completed.isEmpty()) throw new java.io.IOException("检查点依赖状态无效");
        while (true) {
            List<ExecutionStep> next = getExecutableSteps(pending);
            if (next.isEmpty()) break;
            for (ExecutionStep step : next) updateStep(pending, step.id(), step.withResult(""));
        }
        if (pending.stream().anyMatch(step -> step.status() != StepStatus.COMPLETED)) {
            throw new java.io.IOException("只读计划有依赖环或未知依赖");
        }
    }

    private String buildReviewTask(ExecutionStep step) {
        if (userTaskContext.isBlank()) {
            return step.description();
        }
        return "用户原始任务与约束：" + userTaskContext + "\n\n当前审查步骤：" + step.description();
    }

    private String summarizeSteps(List<ExecutionStep> steps) {
        StringBuilder sb = new StringBuilder();
        for (ExecutionStep step : steps) {
            String deps = step.dependencies().isEmpty() ? "无"
                    : String.join(", ", step.dependencies());
            sb.append(String.format("  %s [%s] %s (依赖: %s)%n",
                    step.status() == StepStatus.COMPLETED ? "✅" : "⏳",
                    step.id(), step.description(), deps));
        }
        return sb.toString();
    }

    /**
     * 构建最终汇总。
     *
     * 注意：Worker/Reviewer 的完整输出在执行阶段已经通过流式渲染打印给用户，
     * 此处只返回"步骤状态 + 简短预览"作为总结，避免同一段内容被打印 2-3 次。
     */
    private String buildFinalResult(List<ExecutionStep> steps, String finalReviewFailure) {
        StringBuilder result = new StringBuilder();
        boolean allCompleted = steps.stream().allMatch(step -> step.status() == StepStatus.COMPLETED);
        boolean hasFailedSteps = steps.stream().anyMatch(step -> step.status() == StepStatus.FAILED);

        if (finalReviewFailure != null) {
            result.append("⚠️ ").append(finalReviewFailure).append("。\n\n");
        } else if (allCompleted) {
            result.append("✅ 多 Agent 协作任务完成！\n\n");
        } else if (hasFailedSteps) {
            result.append("⚠️ 多 Agent 协作任务未完全完成，存在失败步骤。\n\n");
        } else {
            result.append("⚠️ 多 Agent 协作任务部分完成，仍有未执行步骤。\n\n");
        }
        result.append("📋 执行总结：\n");

        for (ExecutionStep step : steps) {
            result.append("[").append(step.id()).append("] ");
            if (step.status() == StepStatus.COMPLETED) {
                result.append("✅ ");
            } else if (step.status() == StepStatus.FAILED) {
                result.append("❌ ");
            } else {
                result.append("⏳ ");
            }
            result.append(step.description()).append("\n");

            if (step.result() != null && !step.result().isBlank()) {
                String preview = step.result().length() > 120
                        ? step.result().substring(0, 120) + "..."
                        : step.result();
                result.append("   结果：").append(preview).append("\n");
            }
        }

        return result.toString();
    }
}
