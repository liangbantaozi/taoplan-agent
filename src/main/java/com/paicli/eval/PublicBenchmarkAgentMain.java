package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;

/** Non-interactive, mock-only public-benchmark Agent plumbing entry point. */
public final class PublicBenchmarkAgentMain {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final String FIXTURE = "evaluation/suites/public-staging/fixtures/public-agent-workspace";
    private static final String MOCK_MODEL = "deterministic-eval-mock-v2";
    static final String SMOKE_SOURCE = "gson/src/main/java/com/google/gson/GsonBuilder.java";

    private PublicBenchmarkAgentMain() {}

    public static void main(String[] args) {
        int exitCode = run(args, System.out, System.err);
        if (exitCode != 0) System.exit(exitCode);
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args != null && java.util.Arrays.asList(args).contains("--solve-input")) {
            err.println("public_solve_host_bootstrap_required");
            return 2;
        }
        try {
            Arguments parsed = Arguments.parse(args);
            PublicBenchmarkAgentInput input = PublicBenchmarkAgentInput.read(parsed.input());
            input.requirePinnedIdentity();
            validateDirectories(parsed);

            Path stagingRepository = parsed.workDir().resolve("staging-repository");
            Path stagedFixture = stagingRepository.resolve(FIXTURE);
            Path trialRoot = parsed.workDir().resolve("trial");
            requireAbsent(stagingRepository, "staging repository");
            requireAbsent(trialRoot, "trial directory");
            requireOutputTargetsAbsent(parsed.outputDir());
            EvalTrialRunner.copyTree(parsed.repository(), stagedFixture);

            EvalCase evalCase = new EvalCase(
                    input.instanceId(), PublicBenchmarkAgentInput.SCHEMA_VERSION, FIXTURE,
                    input.problemStatement(), List.of(input.smokeSource()), List.of(), "",
                    "", input.scenario() + ":" + input.smokeSource(),
                    List.of(input.mode().id()), input.budget());
            EvalResult result = new EvalTrialRunner().run(
                    evalCase, input.mode(), stagingRepository, trialRoot,
                    EvalBackend.MOCK, null, null, null);

            Path trialResults = trialRoot.resolve("results");
            copyRequired(trialResults.resolve("trace.json"), parsed.outputDir().resolve("trace.json"));
            writeUsage(parsed.outputDir().resolve("usage.json"), result);
            JSON.writeValue(parsed.outputDir().resolve("agent-result.json").toFile(), summary(input, result));

            out.println(JSON.writeValueAsString(summary(input, result)));
            return result.runStatus() == EvalResult.RunStatus.COMPLETED ? 0 : 3;
        } catch (IllegalArgumentException e) {
            err.println("public-agent input error: " + EvalResult.redact(e.getMessage()));
            return 2;
        } catch (Exception e) {
            err.println("public-agent infrastructure error: " + EvalResult.redact(e.getMessage()));
            return 2;
        }
    }

    /** Injection is deliberately separate from CLI/provider discovery. B2 must supply trusted identities. */
    static EvalTrialRunner.SolveResult runSolve(Path inputPath, Path repository, Path trialRoot,
            String trustedIdentity, String trustedInputDigest, com.paicli.llm.LlmClient injected) throws Exception {
        return new EvalTrialRunner().runPublicSolve(PublicBenchmarkAgentInput.readSolve(inputPath),
                trustedIdentity, trustedInputDigest, repository, trialRoot, injected);
    }

    private static void validateDirectories(Arguments parsed) throws Exception {
        Path repository = existingDirectory(parsed.repository(), "repository");
        Path work = existingDirectory(parsed.workDir(), "work directory");
        Path output = existingDirectory(parsed.outputDir(), "output directory");
        if (repository.startsWith(work) || work.startsWith(repository)
                || repository.startsWith(output) || output.startsWith(repository)
                || work.startsWith(output) || output.startsWith(work)) {
            throw new IllegalArgumentException("repository, work directory, and output directory must be separate");
        }
    }

    private static Path existingDirectory(Path path, String label) throws Exception {
        if (!Files.isDirectory(path) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException(label + " must be an existing non-symlink directory");
        }
        return path.toRealPath();
    }

    private static void requireAbsent(Path path, String label) {
        if (Files.exists(path)) throw new IllegalArgumentException(label + " must not already exist");
    }

    private static void requireOutputTargetsAbsent(Path output) {
        for (String name : List.of("agent-result.json", "usage.json", "trace.json")) {
            if (Files.exists(output.resolve(name))) {
                throw new IllegalArgumentException("output target must not already exist: " + name);
            }
        }
    }

    private static void copyRequired(Path source, Path target) throws Exception {
        if (!Files.isRegularFile(source)) throw new IllegalStateException("missing trial artifact: " + source.getFileName());
        Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES);
    }

    private static void writeUsage(Path path, EvalResult result) throws Exception {
        long inputTokens = result.llmCalls().stream().mapToLong(EvalResult.LlmCall::inputTokens).sum();
        long outputTokens = result.llmCalls().stream().mapToLong(EvalResult.LlmCall::outputTokens).sum();
        long cachedTokens = result.llmCalls().stream().mapToLong(EvalResult.LlmCall::cachedInputTokens).sum();
        LinkedHashMap<String, Object> usage = new LinkedHashMap<>();
        usage.put("schemaVersion", "public-agent-usage-v1");
        usage.put("backend", "mock");
        usage.put("model", MOCK_MODEL);
        usage.put("realProviderCalls", 0);
        usage.put("llmCalls", result.llmCalls().size());
        usage.put("inputTokens", inputTokens);
        usage.put("outputTokens", outputTokens);
        usage.put("cachedInputTokens", cachedTokens);
        JSON.writeValue(path.toFile(), usage);
    }

    private static LinkedHashMap<String, Object> summary(PublicBenchmarkAgentInput input,
                                                          EvalResult result) {
        LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
        summary.put("schemaVersion", "public-agent-result-v1");
        summary.put("instanceId", input.instanceId());
        summary.put("repoSlug", input.repoSlug());
        summary.put("baseCommit", input.baseCommit());
        summary.put("mode", input.mode().id());
        summary.put("backend", "mock");
        summary.put("model", MOCK_MODEL);
        summary.put("realProviderCalls", 0);
        summary.put("scenario", input.scenario());
        summary.put("purpose", "plumbing-smoke");
        summary.put("scoreEligible", false);
        summary.put("runStatus", result.runStatus().json());
        summary.put("internalEvalVerdict", result.evalVerdict().json());
        summary.put("reason", result.reason());
        return summary;
    }

    private record Arguments(Path input, Path repository, Path workDir, Path outputDir) {
        private static Arguments parse(String[] args) {
            Path input = null;
            Path repository = null;
            Path work = null;
            Path output = null;
            if (args == null || args.length % 2 != 0) {
                throw new IllegalArgumentException("arguments must be name/value pairs");
            }
            for (int i = 0; i < args.length; i += 2) {
                Path value = Path.of(args[i + 1]).toAbsolutePath().normalize();
                switch (args[i]) {
                    case "--input" -> input = unique(input, value, args[i]);
                    case "--repo" -> repository = unique(repository, value, args[i]);
                    case "--work-dir" -> work = unique(work, value, args[i]);
                    case "--output-dir" -> output = unique(output, value, args[i]);
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (input == null || repository == null || work == null || output == null) {
                throw new IllegalArgumentException(
                        "required: --input <json> --repo <clean-source> --work-dir <empty-dir> --output-dir <empty-dir>");
            }
            return new Arguments(input, repository, work, output);
        }

        private static Path unique(Path current, Path value, String name) {
            if (current != null) throw new IllegalArgumentException("duplicate argument: " + name);
            return value;
        }
    }
}
