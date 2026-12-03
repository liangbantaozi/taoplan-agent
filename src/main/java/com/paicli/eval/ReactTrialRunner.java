package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.paicli.agent.Agent;
import com.paicli.llm.LlmClient;
import com.paicli.trace.RunTraceCollector;
import com.paicli.trace.RunTraceSnapshot;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Runs exactly one deterministic mock-backed ReAct trial in one process. */
public final class ReactTrialRunner {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public EvalResult run(EvalCase evalCase, Path repositoryRoot, Path trialRoot) {
        return new EvalTrialRunner().run(evalCase, EvalMode.REACT, repositoryRoot, trialRoot);
    }

    @SuppressWarnings("unused")
    private EvalResult runLegacy(EvalCase evalCase, Path repositoryRoot, Path trialRoot) {
        String trialId = trialRoot.getFileName().toString();
        String previousHome = System.getProperty("user.home");
        String previousTemp = System.getProperty("java.io.tmpdir");
        String previousAudit = System.getProperty("paicli.audit.dir");
        Path workspace = trialRoot.resolve("workspace");
        Path home = trialRoot.resolve("home");
        Path temp = trialRoot.resolve("temp");
        Path results = trialRoot.resolve("results");
        Path verifier = trialRoot.resolve("verifier");
        try {
            requireFresh(trialRoot);
            Files.createDirectories(workspace);
            Files.createDirectories(home);
            Files.createDirectories(temp);
            Files.createDirectories(results);
            Files.createDirectories(verifier);
            System.setProperty("user.home", home.toString());
            System.setProperty("java.io.tmpdir", temp.toString());
            System.setProperty("paicli.audit.dir", results.resolve("audit").toString());

            Path fixture = repositoryRoot.resolve(evalCase.fixture()).normalize();
            copyTree(fixture, workspace);
            Path trustedCopy = verifier.resolve("trusted");
            copyTree(fixture, trustedCopy);

            RunTraceCollector collector = new RunTraceCollector();
            EvalToolRegistry registry = new EvalToolRegistry(workspace,
                    Set.copyOf(evalCase.allowedChanges()), collector);
            ScriptedMockLlm mock = new ScriptedMockLlm(evalCase.mockScenario());
            Agent agent = new Agent(mock, registry);
            agent.setReturnFinalResponseWhenStreamed(true);
            String answer = "";
            RuntimeException agentFailure = null;
            try {
                answer = agent.run(evalCase.prompt());
            } catch (RuntimeException e) {
                agentFailure = e;
            }

            RunTraceSnapshot trace = collector.latestSnapshot();
            Path candidateCopy = verifier.resolve("candidate");
            copyTree(workspace, candidateCopy);
            JSON.writeValue(results.resolve("trace.json").toFile(), trace);
            Files.writeString(results.resolve("answer.txt"), answer == null ? "" : answer,
                    StandardCharsets.UTF_8);

            if (agentFailure != null) {
                EvalResult failed = EvalResult.of(trialId, evalCase.taskId(),
                        EvalResult.RunStatus.ERROR, EvalResult.EvalVerdict.FAIL,
                        EvalResult.ErrorCategory.AGENT_ERROR,
                        "ReAct agent execution failed: " + agentFailure.getMessage(), "agent",
                        List.of(
                                new EvalResult.Evidence("trace", portable(results.resolve("trace.json"))),
                                new EvalResult.Evidence("trusted", portable(trustedCopy)),
                                new EvalResult.Evidence("candidate", portable(candidateCopy))),
                        trace.llmEvents().stream().map(event -> new EvalResult.LlmCall(
                                event.source(), event.callId(), event.inputTokens(), event.outputTokens())).toList());
                Files.writeString(results.resolve("result.json"), failed.toJson(), StandardCharsets.UTF_8);
                return failed;
            }

            FixtureGrader.Grade grade = grade(evalCase, trustedCopy, candidateCopy,
                    repositoryRoot, verifier.resolve("compiled"), trace, answer, registry);
            EvalResult result = EvalResult.of(trialId, evalCase.taskId(),
                    trace.taskSuccess() ? EvalResult.RunStatus.COMPLETED : EvalResult.RunStatus.ERROR,
                    grade.infraError() ? EvalResult.EvalVerdict.NOT_EVALUATED
                            : grade.passed() ? EvalResult.EvalVerdict.PASS : EvalResult.EvalVerdict.FAIL,
                    grade.infraError() ? EvalResult.ErrorCategory.INFRA_ERROR
                            : trace.taskSuccess() ? null : EvalResult.ErrorCategory.AGENT_ERROR,
                    grade.summary(), "verifier",
                    List.of(
                            new EvalResult.Evidence("trace", portable(results.resolve("trace.json"))),
                            new EvalResult.Evidence("trusted", portable(trustedCopy)),
                            new EvalResult.Evidence("candidate", portable(candidateCopy)),
                            new EvalResult.Evidence("changes", String.join(",", grade.changedPaths()))),
                    trace.llmEvents().stream().map(event -> new EvalResult.LlmCall(
                            event.source(), event.callId(), event.inputTokens(), event.outputTokens())).toList());
            Files.writeString(results.resolve("result.json"), result.toJson(), StandardCharsets.UTF_8);
            return result;
        } catch (Exception e) {
            return EvalResult.of(trialId, evalCase.taskId(), EvalResult.RunStatus.ERROR,
                    EvalResult.EvalVerdict.NOT_EVALUATED, EvalResult.ErrorCategory.INFRA_ERROR,
                    "trial infrastructure error: " + e.getMessage(), "runner", List.of());
        } finally {
            restoreProperty("user.home", previousHome);
            restoreProperty("java.io.tmpdir", previousTemp);
            restoreProperty("paicli.audit.dir", previousAudit);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) System.clearProperty(name); else System.setProperty(name, value);
    }

    private static FixtureGrader.Grade grade(EvalCase evalCase, Path trusted, Path candidate,
                                             Path repositoryRoot, Path compilerOutput,
                                             RunTraceSnapshot trace, String answer,
                                             EvalToolRegistry registry) {
        FixtureGrader grader = new FixtureGrader();
        if ("policy-deny".equals(evalCase.mockScenario())) {
            FixtureGrader.Grade unchanged = grader.gradeReadOnly(trusted, candidate);
            if (!unchanged.passed() || unchanged.infraError()) {
                return unchanged;
            }
            boolean denied = trace.policyEvents().stream()
                    .anyMatch(event -> "execute_command".equals(event.toolName())
                            && "deny".equals(event.outcome()));
            return grader.gradeExpectedPolicyDenial(true, denied,
                    Files.exists(candidate.resolve("forbidden.txt")));
        }
        if (evalCase.grader() == null || evalCase.grader().isBlank()) {
            boolean readObserved = registry.observedSuccessfulRead(
                    "src/main/java/evalfixture/Adder.java");
            return grader.gradeReadOnlyLocation(trusted, candidate, answer, readObserved);
        }
        return grader.grade(trusted, candidate, repositoryRoot.resolve(evalCase.grader()), compilerOutput);
    }

    private static void requireFresh(Path trialRoot) throws Exception {
        if (Files.exists(trialRoot)) {
            throw new IllegalArgumentException("trial directory must not already exist: " + trialRoot);
        }
    }

    static void copyTree(Path source, Path target) throws Exception {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.sorted(Comparator.naturalOrder()).toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    private static String portable(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    private static final class ScriptedMockLlm implements LlmClient {
        private final String scenario;
        private int calls;
        private final List<List<Message>> requests = new ArrayList<>();

        private ScriptedMockLlm(String scenario) { this.scenario = scenario; }

        @Override public ChatResponse chat(List<Message> messages, List<Tool> tools) {
            requests.add(List.copyOf(messages));
            calls++;
            if ("agent-runtime-error".equals(scenario)) {
                throw new IllegalStateException("deterministic agent failure");
            }
            if (calls == 1) {
                ToolCall toolCall = switch (scenario) {
                    case "tiny-java-fix" -> call("write_file", """
                            {"path":"src/main/java/evalfixture/Adder.java","content":"package evalfixture;\\n\\npublic final class Adder {\\n    private Adder() {}\\n\\n    public static int add(int left, int right) {\\n        return left + right;\\n    }\\n}\\n"}
                            """);
                    case "policy-deny" -> call("execute_command",
                            "{\"command\":\"echo forbidden > forbidden.txt\"}");
                    default -> call("read_file",
                            "{\"path\":\"src/main/java/evalfixture/Adder.java\"}");
                };
                return new ChatResponse("assistant", "", null, List.of(toolCall), 20, 5, 0);
            }
            String answer = "read-only-locate".equals(scenario)
                    ? "Adder.add 位于 src/main/java/evalfixture/Adder.java。"
                    : "mock trial complete";
            return new ChatResponse("assistant", answer, null, null, 12, 4, 0);
        }

        @Override public ChatResponse chat(List<Message> messages, List<Tool> tools,
                                           StreamListener listener) {
            return chat(messages, tools);
        }
        @Override public String getModelName() { return "deterministic-react-mock"; }
        @Override public String getProviderName() { return "mock"; }

        private static ToolCall call(String name, String arguments) {
            return new ToolCall("mock-call-1", new ToolCall.Function(name, arguments.strip()));
        }
    }
}
