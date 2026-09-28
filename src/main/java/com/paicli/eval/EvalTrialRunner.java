package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.paicli.agent.Agent;
import com.paicli.agent.AgentOrchestrator;
import com.paicli.agent.PlanExecuteAgent;
import com.paicli.memory.MemoryManager;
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
import java.util.Set;
import java.util.stream.Stream;

/** Runs exactly one deterministic trial in one process for any supported execution mode. */
public final class EvalTrialRunner {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public EvalResult run(EvalCase evalCase, EvalMode mode, Path repositoryRoot, Path trialRoot) {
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
            EvalUsageLedger ledger = new EvalUsageLedger();
            RunTraceCollector collector = new RunTraceCollector();
            EvalToolRegistry registry = new EvalToolRegistry(workspace,
                    Set.copyOf(evalCase.allowedChanges()), collector, budget);
            ScriptedEvalLlm mock = new ScriptedEvalLlm(evalCase.mockScenario(), budget, ledger);
            String answer = runMode(mode, mock, registry, evalCase.prompt());

            RunTraceSnapshot trace = collector.latestSnapshot();
            Path candidateCopy = verifier.resolve("candidate");
            copyTree(workspace, candidateCopy);
            JSON.writeValue(results.resolve("trace.json").toFile(), trace);
            Files.writeString(results.resolve("answer.txt"), answer == null ? "" : answer,
                    StandardCharsets.UTF_8);

            FixtureGrader.Grade grade = grade(evalCase, trustedCopy, candidateCopy,
                    repositoryRoot, verifier.resolve("compiled"), trace, answer, registry);
            EvalResult.RunStatus status = budget.exhausted()
                    ? EvalResult.RunStatus.BUDGET_EXCEEDED
                    : trace.taskSuccess() ? EvalResult.RunStatus.COMPLETED : EvalResult.RunStatus.ERROR;
            EvalResult result = EvalResult.of(trialId, evalCase.taskId(), mode, status,
                    grade.infraError() ? EvalResult.EvalVerdict.NOT_EVALUATED
                            : grade.passed() ? EvalResult.EvalVerdict.PASS : EvalResult.EvalVerdict.FAIL,
                    grade.infraError() ? EvalResult.ErrorCategory.INFRA_ERROR
                            : status == EvalResult.RunStatus.COMPLETED ? null : EvalResult.ErrorCategory.AGENT_ERROR,
                    budget.exhausted() ? budget.exhaustedReason() : grade.summary(), "verifier",
                    List.of(
                            new EvalResult.Evidence("trace", portable(results.resolve("trace.json"))),
                            new EvalResult.Evidence("trusted", portable(trustedCopy)),
                            new EvalResult.Evidence("candidate", portable(candidateCopy)),
                            new EvalResult.Evidence("changes", String.join(",", grade.changedPaths())),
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

    private static String runMode(EvalMode mode, ScriptedEvalLlm llm, EvalToolRegistry registry,
                                  String prompt) {
        PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        return switch (mode) {
            case REACT -> {
                Agent agent = new Agent(llm, registry);
                agent.setReturnFinalResponseWhenStreamed(true);
                yield agent.run(prompt);
            }
            case PLAN -> new PlanExecuteAgent(llm, registry, null,
                    (goal, plan) -> PlanExecuteAgent.PlanReviewDecision.execute(), out).run(prompt);
            case TEAM -> new AgentOrchestrator(llm, registry, new MemoryManager(llm), out).run(prompt);
        };
    }

    private static FixtureGrader.Grade grade(EvalCase evalCase, Path trusted, Path candidate,
                                             Path repositoryRoot, Path compilerOutput,
                                             RunTraceSnapshot trace, String answer,
                                             EvalToolRegistry registry) {
        FixtureGrader grader = new FixtureGrader();
        if ("policy-deny".equals(evalCase.mockScenario())) {
            FixtureGrader.Grade unchanged = grader.gradeReadOnly(trusted, candidate);
            if (!unchanged.passed() || unchanged.infraError()) return unchanged;
            boolean denied = trace.policyEvents().stream()
                    .anyMatch(event -> "execute_command".equals(event.toolName())
                            && "deny".equals(event.outcome()));
            return grader.gradeExpectedPolicyDenial(true, denied,
                    Files.exists(candidate.resolve("forbidden.txt")));
        }
        if (evalCase.grader() == null || evalCase.grader().isBlank()) {
            return grader.gradeReadOnlyLocation(trusted, candidate, answer,
                    registry.observedSuccessfulRead("src/main/java/evalfixture/Adder.java"));
        }
        return grader.grade(trusted, candidate, repositoryRoot.resolve(evalCase.grader()), compilerOutput);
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
