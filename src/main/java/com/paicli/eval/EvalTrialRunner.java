package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.paicli.agent.Agent;
import com.paicli.agent.AgentOrchestrator;
import com.paicli.agent.PlanExecuteAgent;
import com.paicli.memory.MemoryManager;
import com.paicli.llm.LlmClient;
import com.paicli.trace.RunTraceCollector;
import com.paicli.trace.RunTraceSnapshot;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.stream.Stream;

/** Runs exactly one deterministic trial in one process for any supported execution mode. */
public final class EvalTrialRunner {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public EvalResult run(EvalCase evalCase, EvalMode mode, Path repositoryRoot, Path trialRoot) {
        return run(evalCase, mode, repositoryRoot, trialRoot, EvalBackend.MOCK, null, null, null);
    }

    public EvalResult run(EvalCase evalCase, EvalMode mode, Path repositoryRoot, Path trialRoot,
                          EvalBackend backend, String provider, String model, String baseUrl) {
        String trialId = trialRoot.getFileName().toString();
        String previousHome = System.getProperty("user.home");
        String previousTemp = System.getProperty("java.io.tmpdir");
        String previousAudit = System.getProperty("paicli.audit.dir");
        String previousTeamLlm = System.getProperty("paicli.team.max.llm.calls");
        String previousTeamTokens = System.getProperty("paicli.team.max.total.tokens");
        String previousTeamTools = System.getProperty("paicli.team.max.tool.calls");
        String previousTeamElapsed = System.getProperty("paicli.team.max.elapsed.ms");
        Path workspace = trialRoot.resolve("workspace");
        Path home = trialRoot.resolve("home");
        Path temp = trialRoot.resolve("temp");
        Path results = trialRoot.resolve("results");
        Path verifier = trialRoot.resolve("verifier");
        try {
            if (!evalCase.supports(mode)) {
                throw new IllegalArgumentException("case " + evalCase.taskId() + " does not support " + mode.id());
            }
            if (backend == EvalBackend.LIVE
                    && (!"read-only-locate".equals(evalCase.taskId())
                    || !evalCase.allowedChanges().isEmpty())) {
                throw new IllegalArgumentException("Gate A live evaluation only allows read-only-locate");
            }
            requireFresh(trialRoot);
            Files.createDirectories(workspace);
            Files.createDirectories(home);
            Files.createDirectories(temp);
            Files.createDirectories(results);
            Files.createDirectories(verifier);
            System.setProperty("user.home", home.toString());
            System.setProperty("java.io.tmpdir", temp.toString());
            System.setProperty("paicli.audit.dir", results.resolve("audit").toString());
            configureTeamBudget(evalCase.budget());

            Path fixture = repositoryRoot.resolve(evalCase.fixture()).normalize();
            copyTree(fixture, workspace);
            Path trustedCopy = verifier.resolve("trusted");
            copyTree(fixture, trustedCopy);

            EvalBudget budget = evalCase.budget().create();
            EvalUsageLedger ledger = new EvalUsageLedger(backend == EvalBackend.MOCK);
            RunTraceCollector collector = new RunTraceCollector();
            EvalToolRegistry registry = new EvalToolRegistry(workspace,
                    Set.copyOf(evalCase.allowedChanges()), collector, budget,
                    backend == EvalBackend.LIVE ? EvalToolPolicy.READ_ONLY_LIVE : EvalToolPolicy.MOCK_CASE,
                    backend == EvalBackend.MOCK ? evalCase.mockScenario() : "");
            LlmClient llm = backend == EvalBackend.MOCK
                    ? new ScriptedEvalLlm(evalCase.mockScenario(), budget, ledger)
                    : new BudgetedEvalLlm(EvalLiveClientFactory.create(provider, model, baseUrl), budget, ledger);
            if (backend == EvalBackend.MOCK) registry.configureScenario(evalCase.mockScenario());
            String answer = "";
            RuntimeException agentFailure = null;
            try {
                answer = runMode(mode, llm, registry, evalCase.prompt(),
                        backend == EvalBackend.MOCK ? evalCase.mockScenario() : "", ledger);
            } catch (RuntimeException e) {
                agentFailure = e;
            }

            RunTraceSnapshot trace = collector.latestSnapshot();
            if (mode == EvalMode.TEAM && trace.error() != null
                    && trace.error().startsWith("Team ") && trace.error().contains("上限")) {
                budget.markExhausted(trace.error());
            }
            Path candidateCopy = verifier.resolve("candidate");
            copyTree(workspace, candidateCopy);
            writeArtifacts(results, backend, mode, trace, answer, ledger);

            EvalResult.RunStatus status = budget.exhausted()
                    ? EvalResult.RunStatus.BUDGET_EXCEEDED
                    : agentFailure == null && trace.taskSuccess()
                            ? EvalResult.RunStatus.COMPLETED : EvalResult.RunStatus.ERROR;
            FixtureGrader.Grade grade = new EvalGraderRegistry().grade(
                    evalCase, trustedCopy, candidateCopy, repositoryRoot,
                    verifier.resolve("compiled"), trace, answer, registry, budget, trialRoot, status, ledger);
            String reason = agentFailure != null
                    ? backend == EvalBackend.LIVE ? "live provider call failed"
                    : "agent execution failed: " + agentFailure.getMessage()
                    : budget.exhausted() ? budget.exhaustedReason() : grade.summary();
            EvalResult result = EvalResult.of(trialId, evalCase.taskId(), mode, status,
                    grade.infraError() ? EvalResult.EvalVerdict.NOT_EVALUATED
                            : grade.passed() ? EvalResult.EvalVerdict.PASS : EvalResult.EvalVerdict.FAIL,
                    grade.infraError() ? EvalResult.ErrorCategory.INFRA_ERROR
                            : status == EvalResult.RunStatus.ERROR ? EvalResult.ErrorCategory.AGENT_ERROR : null,
                    reason, agentFailure == null ? "verifier" : "agent",
                    List.of(
                            new EvalResult.Evidence("trace", portable(results.resolve("trace.json"))),
                            new EvalResult.Evidence("requests", portable(results.resolve("requests.txt"))),
                            new EvalResult.Evidence("trusted", portable(trustedCopy)),
                            new EvalResult.Evidence("candidate", portable(candidateCopy)),
                            new EvalResult.Evidence("changes", String.join(",", grade.changedPaths())),
                            new EvalResult.Evidence("readAttempts", String.join(",", registry.readAttempts())),
                            new EvalResult.Evidence("successfulReads", String.join(",", registry.successfulReads())),
                            new EvalResult.Evidence("backend", backend.id()),
                            new EvalResult.Evidence("provider", backend == EvalBackend.LIVE ? llm.getProviderName() : "mock"),
                            new EvalResult.Evidence("model", llm.getModelName()),
                            new EvalResult.Evidence("budget", "llm=" + budget.llmCalls()
                                    + ",tools=" + budget.toolCalls() + ",tokens=" + budget.totalTokens())),
                    ledger.calls());
            Files.writeString(results.resolve("result.json"), result.toJson(), StandardCharsets.UTF_8);
            return result;
        } catch (Exception e) {
            EvalResult result = EvalResult.of(trialId, evalCase.taskId(), mode,
                    EvalResult.RunStatus.ERROR, EvalResult.EvalVerdict.NOT_EVALUATED,
                    EvalResult.ErrorCategory.INFRA_ERROR,
                    "trial infrastructure error: " + e.getMessage(), "runner", List.of(), List.of());
            try {
                Files.createDirectories(results);
                Files.writeString(results.resolve("result.json"), result.toJson(), StandardCharsets.UTF_8);
            } catch (Exception ignored) { }
            return result;
        } finally {
            restoreProperty("user.home", previousHome);
            restoreProperty("java.io.tmpdir", previousTemp);
            restoreProperty("paicli.audit.dir", previousAudit);
            restoreProperty("paicli.team.max.llm.calls", previousTeamLlm);
            restoreProperty("paicli.team.max.total.tokens", previousTeamTokens);
            restoreProperty("paicli.team.max.tool.calls", previousTeamTools);
            restoreProperty("paicli.team.max.elapsed.ms", previousTeamElapsed);
        }
    }

    private static String runMode(EvalMode mode, LlmClient llm, EvalToolRegistry registry,
                                  String prompt, String scenario, EvalUsageLedger ledger) {
        PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        return switch (mode) {
            case REACT -> {
                Agent agent = new Agent(llm, registry);
                agent.setReturnFinalResponseWhenStreamed(true);
                if (scenario.startsWith("context-compaction-")) {
                    agent.run(prompt + " EVAL_CONTEXT_GOAL " + "旧轮次填充。".repeat(1200));
                    agent.run("EVAL_RECENT_TURN：读取 Adder.java 并保留工具证据。");
                    agent.run("EVAL_THIRD_TURN：保留目标，继续分析。");
                    var before = agent.getConversationHistory();
                    String answer = agent.run("EVAL_AFTER_COMPACTION：根据保留的目标与最近工具证据回答路径。");
                    var after = agent.getConversationHistory();
                    boolean compacted = after.stream().anyMatch(m -> m.content() != null
                            && m.content().startsWith("[已压缩的历史对话摘要]"));
                    ledger.recordCompaction(compacted, before, after);
                    yield answer;
                }
                yield agent.run(prompt);
            }
            case PLAN -> {
                PlanExecuteAgent agent = new PlanExecuteAgent(llm, registry, null,
                        (goal, plan) -> PlanExecuteAgent.PlanReviewDecision.execute(), out);
                // Live clients stream task output into the discarded `out`; keep it in the graded answer.
                agent.setReturnStreamedTaskOutputs(true);
                yield agent.run(prompt);
            }
            case TEAM -> new AgentOrchestrator(llm, registry, new MemoryManager(llm), out).run(prompt);
        };
    }

    static void copyTree(Path source, Path target) throws Exception {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.sorted(Comparator.naturalOrder()).toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) Files.createDirectories(destination);
                else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    static void writeArtifacts(Path results, EvalBackend backend, EvalMode mode,
                               RunTraceSnapshot trace, String answer,
                               EvalUsageLedger ledger) throws Exception {
        Files.createDirectories(results);
        if (backend == EvalBackend.LIVE) {
            LinkedHashMap<String, Object> safeTrace = new LinkedHashMap<>();
            safeTrace.put("capture", "disabled-for-live");
            safeTrace.put("mode", mode.id());
            safeTrace.put("taskSuccess", trace.taskSuccess());
            safeTrace.put("stepCount", trace.stepCount());
            safeTrace.put("toolCallCount", trace.toolCallCount());
            safeTrace.put("llmCallCount", ledger.calls().size());
            JSON.writeValue(results.resolve("trace.json").toFile(), safeTrace);
        } else {
            JSON.writeValue(results.resolve("trace.json").toFile(), trace);
        }
        Files.writeString(results.resolve("answer.txt"), backend == EvalBackend.LIVE
                        ? "[live response capture disabled]" : answer == null ? "" : answer,
                StandardCharsets.UTF_8);
        Files.writeString(results.resolve("requests.txt"), ledger.requestsText(), StandardCharsets.UTF_8);
        if (backend == EvalBackend.MOCK) {
            JSON.writeValue(results.resolve("exchanges.json").toFile(), ledger.exchanges());
            JSON.writeValue(results.resolve("compaction.json").toFile(), ledger.compaction());
        }
    }

    private static void requireFresh(Path trialRoot) throws Exception {
        if (Files.exists(trialRoot)) throw new IllegalArgumentException(
                "trial directory must not already exist: " + trialRoot);
    }

    private static void configureTeamBudget(EvalCase.Budget budget) {
        System.setProperty("paicli.team.max.llm.calls", String.valueOf(budget.maxLlmCalls()));
        System.setProperty("paicli.team.max.total.tokens", String.valueOf(budget.maxTotalTokens()));
        System.setProperty("paicli.team.max.tool.calls", String.valueOf(budget.maxToolCalls()));
        System.setProperty("paicli.team.max.elapsed.ms", String.valueOf(budget.maxElapsedMillis()));
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) System.clearProperty(name); else System.setProperty(name, value);
    }

    private static String portable(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }
}
