package com.paicli.eval;

import java.nio.file.Path;
import java.time.Duration;

/** Entry point for the isolated, model-free public benchmark plumbing pilot. */
public final class PublicBenchmarkMain {
    private PublicBenchmarkMain() {}

    public static void main(String[] args) throws Exception {
        Arguments parsed = Arguments.parse(args);
        if (parsed.agentPipeline) {
            PublicBenchmarkAgentPipelineRunner.PipelineResult pipeline =
                    new PublicBenchmarkAgentPipelineRunner().run(
                            parsed.taskDir, parsed.workDir, parsed.agentImage, parsed.image,
                            parsed.agentMode, Duration.ofSeconds(parsed.agentTimeoutSeconds),
                            Duration.ofSeconds(parsed.timeoutSeconds), parsed.diskWarningBytes);
            System.out.println(java.nio.file.Files.readString(
                    pipeline.runDirectory().resolve("pipeline-summary.json")));
            EvalResult verified = pipeline.verifierResult();
            if (verified == null || verified.runStatus() == EvalResult.RunStatus.TIMEOUT
                    || verified.errorCategory() == EvalResult.ErrorCategory.INFRA_ERROR) {
                System.exit(verified != null && verified.runStatus() == EvalResult.RunStatus.TIMEOUT ? 124 : 2);
            }
            return;
        }
        EvalResult result = new PublicBenchmarkRunner().run(
                parsed.taskDir, parsed.workDir, parsed.image,
                Duration.ofSeconds(parsed.timeoutSeconds), parsed.diskWarningBytes,
                parsed.mode, parsed.candidatePatch);
        System.out.println(result.toJson());
        if (result.evalVerdict() != EvalResult.EvalVerdict.PASS) {
            System.exit(result.runStatus() == EvalResult.RunStatus.TIMEOUT ? 124 : 2);
        }
    }

    private record Arguments(Path taskDir, Path workDir, String image,
                             long timeoutSeconds, long diskWarningBytes,
                             PublicBenchmarkRunner.Mode mode, Path candidatePatch,
                             boolean agentPipeline, String agentImage,
                             EvalMode agentMode, long agentTimeoutSeconds) {
        private static Arguments parse(String[] args) {
            Path taskDir = null;
            Path workDir = null;
            String image = null;
            long timeoutSeconds = 600;
            long diskWarningGb = 15;
            PublicBenchmarkRunner.Mode mode = PublicBenchmarkRunner.Mode.GOLD;
            boolean agentPipeline = false;
            Path candidatePatch = null;
            String agentImage = null;
            EvalMode agentMode = EvalMode.REACT;
            long agentTimeoutSeconds = 600;
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 >= args.length) throw new IllegalArgumentException("missing value for " + args[i]);
                switch (args[i]) {
                    case "--task-dir" -> taskDir = Path.of(args[i + 1]);
                    case "--work-dir" -> workDir = Path.of(args[i + 1]);
                    case "--image" -> image = args[i + 1];
                    case "--timeout-seconds" -> timeoutSeconds = positive(args[i], args[i + 1]);
                    case "--disk-warning-gb" -> diskWarningGb = positive(args[i], args[i + 1]);
                    case "--mode" -> {
                        if ("agent-pipeline-mock".equals(args[i + 1])) agentPipeline = true;
                        else mode = PublicBenchmarkRunner.Mode.parse(args[i + 1]);
                    }
                    case "--candidate-patch" -> candidatePatch = Path.of(args[i + 1]);
                    case "--agent-image" -> agentImage = args[i + 1];
                    case "--agent-mode" -> agentMode = EvalMode.parse(args[i + 1]);
                    case "--agent-timeout-seconds" -> agentTimeoutSeconds = positive(args[i], args[i + 1]);
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (taskDir == null || workDir == null) {
                throw new IllegalArgumentException("required: --task-dir <dir> --work-dir <dir>");
            }
            try {
                String taskId = PublicBenchmarkTaskSpec.yamlValue(taskDir.resolve("task.yaml"), "instance_id");
                PublicBenchmarkTaskSpec.identity(taskId);
                if ("google__gson-2479".equals(taskId)) {
                    if (image == null) image = "taoplan-eval/sweb-gson-2479:pilot-offline";
                    if (agentImage == null) agentImage = "taoplan-eval/sweb-gson-2479:agent-java17";
                }
            } catch (Exception e) { throw new IllegalArgumentException("cannot resolve task identity", e); }
            if (image == null || (agentPipeline && (agentImage == null || agentImage.isBlank()))) {
                throw new IllegalArgumentException("new public tasks require explicit --image and pipeline --agent-image");
            }
            if (image.isBlank()) throw new IllegalArgumentException("image must not be blank");
            if (agentPipeline && candidatePatch != null) {
                throw new IllegalArgumentException("agent-pipeline-mock does not accept --candidate-patch");
            }
            if (!agentPipeline && mode == PublicBenchmarkRunner.Mode.MOCK_CANDIDATE && candidatePatch == null) {
                throw new IllegalArgumentException("mock-candidate mode requires --candidate-patch");
            }
            if (!agentPipeline && mode != PublicBenchmarkRunner.Mode.MOCK_CANDIDATE && candidatePatch != null) {
                throw new IllegalArgumentException("baseline/gold mode does not accept --candidate-patch");
            }
            return new Arguments(taskDir.toAbsolutePath().normalize(), workDir.toAbsolutePath().normalize(),
                    image, timeoutSeconds, Math.multiplyExact(diskWarningGb, 1024L * 1024L * 1024L),
                    mode, candidatePatch == null ? null : candidatePatch.toAbsolutePath().normalize(),
                    agentPipeline, agentImage, agentMode, agentTimeoutSeconds);
        }

        private static long positive(String name, String value) {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new IllegalArgumentException(name + " must be positive");
            return parsed;
        }
    }
}
