package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.paicli.agent.Agent;
import com.paicli.agent.AgentOrchestrator;
import com.paicli.agent.PlanExecuteAgent;
import com.paicli.memory.MemoryManager;
import com.paicli.llm.LlmClient;
import com.paicli.review.PrReviewRunner;
import com.paicli.review.ReviewOptions;
import com.paicli.trace.RunTraceCollector;
import com.paicli.trace.RunTraceSnapshot;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.OutputStream;
import com.paicli.policy.AuditLog;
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

    /** Local wiring result only. Provider usage must come from an independently reconciled host ledger. */
    public record SolveResult(String schemaVersion, String backend, String purpose, boolean scoreEligible,
                              String runStatus, String evalVerdict, String reason, Long realProviderCalls,
                              int localLlmCalls, int localToolCalls, long localTokens) { }

    public SolveResult runPublicSolve(PublicBenchmarkAgentInput.SolveInput input, String trustedIdentity,
            String trustedInputDigest, Path repository, Path trialRoot, LlmClient injected) throws Exception {
        requireSolveLogging();
        input.requireTrusted(trustedIdentity, trustedInputDigest);
        PublicBenchmarkAgentInput.solveRequire(injected != null);
        Path source = repository.toAbsolutePath().normalize();
        Path trial = trialRoot.toAbsolutePath().normalize();
        PublicBenchmarkAgentInput.solveRequire(!source.startsWith(trial) && !trial.startsWith(source)
                && !Files.exists(trial, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && trial.getParent().equals(trial.getParent().toRealPath())
                && !Files.exists(Path.of(".paicli", "prompts"), java.nio.file.LinkOption.NOFOLLOW_LINKS));
        input.verifySources(source);
        Files.createDirectory(trial);
        Path workspace = Files.createDirectory(trial.resolve("workspace"));
        for (var file : input.sourceManifest()) {
            byte[] bytes = PublicBenchmarkAgentInput.boundedBytes(
                    PublicBenchmarkAgentInput.solveResolve(source, file.path(), false), PublicBenchmarkAgentInput.MAX_SOURCE_BYTES);
            PublicBenchmarkAgentInput.solveRequire(bytes.length == file.bytes()
                    && PublicBenchmarkAgentInput.sha256(bytes).equals(file.sha256()));
            Path target = workspace.resolve(file.path());
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        EvalBudget budget = input.budget().create();
        RunTraceCollector trace = new RunTraceCollector();
        String status = "error", reason = "public_solve_agent_error";
        EvalToolRegistry registry = null;
        try (SolveSafetyScope ignored = new SolveSafetyScope(trial)) {
            registry = EvalToolRegistry.publicSolve(workspace, input, trace, budget);
            SolveLlm llm = new SolveLlm(injected, budget);
            runMode(EvalMode.REACT, llm, registry, input.problemStatement(), "", new EvalUsageLedger(false));
            budget.checkTime();
            if (registry.solveFailed()) reason = "public_solve_policy_stop";
            else if (llm.failed) reason = "public_solve_model_error";
            else if (budget.exhausted()) { status = "budget_exceeded"; reason = "public_solve_budget_stop"; }
            else if (trace.latestSnapshot().taskSuccess()) { status = "completed"; reason = "public_solve_flow_completed"; }
        } catch (Exception ignored) {
            // Never persist provider text, problem content, arguments or arbitrary exception messages.
        } finally {
            if (registry != null && registry.getSnapshotService() != null) registry.getSnapshotService().close();
        }
        SolveResult result = new SolveResult("public-solve-result-v1", "injected", "offline-wiring",
                false, status, "not_evaluated", reason, null, budget.llmCalls(), budget.toolCalls(), budget.totalTokens());
        Path results = Files.createDirectory(trial.resolve("results"));
        Files.writeString(results.resolve("agent-result.json"), JSON.writeValueAsString(result),
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
        return result;
    }

    /** Startup configuration must suppress appenders before production classes initialize their loggers. */
    static void requireSolveLogging() throws Exception {
        String config = System.getProperty("logback.configurationFile");
        PublicBenchmarkAgentInput.solveRequire(config != null);
        String text = new String(PublicBenchmarkAgentInput.boundedBytes(Path.of(config), 1024), StandardCharsets.UTF_8);
        PublicBenchmarkAgentInput.solveRequire(text.replaceAll("\\s", "")
                .equals("<configuration><rootlevel=\"OFF\"/></configuration>"));
        var factory = org.slf4j.LoggerFactory.getILoggerFactory();
        PublicBenchmarkAgentInput.solveRequire(factory instanceof ch.qos.logback.classic.LoggerContext);
        for (var logger : ((ch.qos.logback.classic.LoggerContext) factory).getLoggerList())
            PublicBenchmarkAgentInput.solveRequire(!logger.iteratorForAppenders().hasNext());
    }

    static final class SolveSafetyScope implements AutoCloseable {
        private final java.util.Map<String, String> previous = new LinkedHashMap<>();
        private final LiveSafetyScope streams;
        SolveSafetyScope(Path trial) throws Exception {
            requireSolveLogging();
            Path home = Files.createDirectory(trial.resolve("home"));
            Path temp = Files.createDirectory(trial.resolve("temp"));
            set("user.home", home.toString()); set("java.io.tmpdir", temp.toString());
            set("paicli.audit.dir", home.resolve("audit").toString());
            set("paicli.memory.dir", home.resolve("memory").toString());
            set("paicli.snapshot.enabled", "false"); set("paicli.lsp.enabled", "false");
            streams = new LiveSafetyScope(true);
        }
        private void set(String key, String value) { previous.put(key, System.getProperty(key)); System.setProperty(key, value); }
        @Override public void close() { streams.close(); previous.forEach(EvalTrialRunner::restoreProperty); }
    }

    /** Same bounded text DTOs as the broker, with local trial limits and no provider discovery. */
    private static final class SolveLlm implements LlmClient {
        private static final String SESSION = "00000000000000000000000000000000";
        private final LlmClient delegate;
        private final EvalBudget budget;
        private boolean failed;
        SolveLlm(LlmClient delegate, EvalBudget budget) { this.delegate = delegate; this.budget = budget; }
        @Override public ChatResponse chat(List<Message> messages, List<Tool> tools) throws java.io.IOException {
            return chat(messages, tools, StreamListener.NO_OP);
        }
        @Override public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) throws java.io.IOException {
            if (failed || !budget.reserveLlmCall()) throw new java.io.IOException("public_solve_budget_stop");
            try {
                PublicBenchmarkModelProtocol.encode(PublicBenchmarkModelProtocol.request(SESSION, budget.llmCalls(), messages, tools));
                // Do not forward an unvalidated provider stream into production renderers.
                ChatResponse response = delegate.chat(messages, tools);
                var usage = new PublicBenchmarkModelProtocol.Usage((long) response.inputTokens(),
                        (long) response.outputTokens(), (long) response.cachedInputTokens());
                PublicBenchmarkAgentInput.solveRequire(usage.complete());
                // Retain known usage even if response content or tool identity is rejected below.
                budget.recordTokens(response.inputTokens(), 0); budget.recordTokens(0, response.outputTokens());
                PublicBenchmarkModelProtocol.encode(PublicBenchmarkModelProtocol.response(SESSION, budget.llmCalls(), response, usage));
                Set<String> previousCallIds = new java.util.HashSet<>();
                for (var message : messages) if (message.toolCalls() != null)
                    for (var call : message.toolCalls()) previousCallIds.add(call.id());
                if (response.toolCalls() != null) for (var call : response.toolCalls())
                    PublicBenchmarkAgentInput.solveRequire(!previousCallIds.contains(call.id())
                            && tools != null && tools.stream()
                            .anyMatch(tool -> tool.name().equals(call.function().name())));
                if (!budget.checkTime()) throw new java.io.IOException("public_solve_budget_stop");
                return response;
            } catch (Exception ignored) {
                failed = !budget.exhausted(); budget.markExhausted("public_solve_model_stop");
                throw new java.io.IOException("public_solve_model_error");
            }
        }
        @Override public String getModelName() { return "injected-public-solve"; }
        @Override public String getProviderName() { return "injected"; }
        @Override public boolean supportsImageInput() { return false; }
    }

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
        try (LiveSafetyScope ignored = liveSafetyScope(backend)) {
            if (!evalCase.supports(mode)) {
                throw new IllegalArgumentException("case " + evalCase.taskId() + " does not support " + mode.id());
            }
            if (backend == EvalBackend.LIVE
                    && (mode == EvalMode.REVIEW
                    || !"read-only-locate".equals(evalCase.taskId())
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
                    ? ScriptedEvalLlm.forCase(evalCase, repositoryRoot, budget, ledger)
                    : new BudgetedEvalLlm(EvalLiveClientFactory.create(provider, model, baseUrl), budget, ledger);
            if (backend == EvalBackend.MOCK) registry.configureScenario(evalCase.mockScenario());
            String answer = "";
            RuntimeException agentFailure = null;
            try {
                answer = runMode(mode, llm, registry, evalCase.prompt(),
                        backend == EvalBackend.MOCK ? evalCase.mockScenario() : "", ledger, results);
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
            if (backend == EvalBackend.LIVE) {
                reason = budget.llmCalls() != ledger.calls().size() ? "live_call_usage_incomplete"
                        : grade.infraError() ? "live_infra_error"
                        : status == EvalResult.RunStatus.BUDGET_EXCEEDED ? "live_budget_stop"
                        : status == EvalResult.RunStatus.ERROR ? "live_agent_error"
                        : grade.passed() ? "live_verifier_pass" : "live_verifier_fail";
            }
            Set<String> knownPaths = backend == EvalBackend.LIVE ? fixturePaths(trustedCopy) : Set.of();
            EvalResult result = EvalResult.of(trialId, evalCase.taskId(), mode, status,
                    grade.infraError() ? EvalResult.EvalVerdict.NOT_EVALUATED
                            : grade.passed() ? EvalResult.EvalVerdict.PASS : EvalResult.EvalVerdict.FAIL,
                    grade.infraError() ? EvalResult.ErrorCategory.INFRA_ERROR
                            : status == EvalResult.RunStatus.ERROR ? EvalResult.ErrorCategory.AGENT_ERROR : null,
                    reason, agentFailure == null ? "verifier" : "agent",
                    List.of(
                            new EvalResult.Evidence("trace", backend == EvalBackend.LIVE ? "results/trace.json" : portable(results.resolve("trace.json"))),
                            new EvalResult.Evidence("requests", backend == EvalBackend.LIVE ? "results/requests.txt" : portable(results.resolve("requests.txt"))),
                            new EvalResult.Evidence("trusted", backend == EvalBackend.LIVE ? "verifier/trusted" : portable(trustedCopy)),
                            new EvalResult.Evidence("candidate", backend == EvalBackend.LIVE ? "verifier/candidate" : portable(candidateCopy)),
                            new EvalResult.Evidence("changes", evidencePaths(backend, grade.changedPaths(), knownPaths)),
                            new EvalResult.Evidence("readAttempts", evidencePaths(backend, registry.readAttempts(), knownPaths)),
                            new EvalResult.Evidence("successfulReads", evidencePaths(backend, registry.successfulReads(), knownPaths)),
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
                    backend == EvalBackend.LIVE ? "live_infra_error"
                            : "trial infrastructure error: " + e.getMessage(), "runner", List.of(), List.of());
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

    static String evidencePaths(EvalBackend backend, List<String> paths, Set<String> knownPaths) {
        return String.join(",", backend == EvalBackend.LIVE
                ? paths.stream().map(path -> knownPaths.contains(path) ? path : "[unrecognized-path]").toList()
                : paths);
    }

    private static Set<String> fixturePaths(Path fixture) throws Exception {
        try (Stream<Path> paths = Files.walk(fixture)) {
            return paths.filter(Files::isRegularFile).map(fixture::relativize)
                    .map(path -> path.toString().replace('\\', '/')).collect(java.util.stream.Collectors.toSet());
        }
    }

    static LiveSafetyScope liveSafetyScope(EvalBackend backend) {
        return new LiveSafetyScope(backend == EvalBackend.LIVE);
    }

    /** EvalMain is one trial per process; suppress every role's incidental standard streams. */
    static final class LiveSafetyScope implements AutoCloseable {
        private final boolean live;
        private final PrintStream previousOut = System.out;
        private final PrintStream previousErr = System.err;
        private final String previousAudit = System.getProperty(AuditLog.EVAL_SAFE_PROPERTY);
        private final PrintStream sink = new PrintStream(OutputStream.nullOutputStream());

        private LiveSafetyScope(boolean live) {
            this.live = live;
            if (live) {
                System.setProperty(AuditLog.EVAL_SAFE_PROPERTY, "true");
                System.setOut(sink);
                System.setErr(sink);
            }
        }

        @Override public void close() {
            if (live) {
                System.setOut(previousOut);
                System.setErr(previousErr);
                restoreProperty(AuditLog.EVAL_SAFE_PROPERTY, previousAudit);
            }
            sink.close();
        }
    }

    private static String runMode(EvalMode mode, LlmClient llm, EvalToolRegistry registry,
                                  String prompt, String scenario, EvalUsageLedger ledger) {
        return runMode(mode, llm, registry, prompt, scenario, ledger, null);
    }

    private static String runMode(EvalMode mode, LlmClient llm, EvalToolRegistry registry,
                                  String prompt, String scenario, EvalUsageLedger ledger, Path results) {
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
            case REVIEW -> {
                Path workspace = Path.of(registry.getProjectPath());
                ReviewOptions options = prompt != null && prompt.trim().startsWith("--patch ")
                        ? ReviewOptions.parse(prompt, workspace)
                        : ReviewOptions.patchFile("changes.patch", workspace, prompt);
                PrReviewRunner runner = new PrReviewRunner(llm, registry, null, out);
                if ("pr-review-truncated-context-read".equals(scenario)) {
                    runner.setMaxDiffBytes(420);
                }
                try {
                    PrReviewRunner.RunOutcome outcome = runner.run(options);
                    if (results != null && outcome.report() != null) {
                        Files.createDirectories(results);
                        JSON.writeValue(results.resolve("review-report.json").toFile(), outcome.report());
                    }
                    yield outcome.formattedMarkdown();
                } catch (java.io.IOException e) {
                    throw new RuntimeException(e.getMessage(), e);
                }
            }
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
