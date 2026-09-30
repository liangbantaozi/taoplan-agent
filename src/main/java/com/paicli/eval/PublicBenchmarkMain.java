package com.paicli.eval;

import java.nio.file.Path;
import java.time.Duration;

/** Entry point for the isolated, model-free public benchmark plumbing pilot. */
public final class PublicBenchmarkMain {
    private PublicBenchmarkMain() {}

    public static void main(String[] args) throws Exception {
        Arguments parsed = Arguments.parse(args);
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
                             PublicBenchmarkRunner.Mode mode, Path candidatePatch) {
        private static Arguments parse(String[] args) {
            Path taskDir = null;
            Path workDir = null;
            String image = "taoplan-eval/sweb-gson-2479:pilot-offline";
            long timeoutSeconds = 600;
            long diskWarningGb = 15;
            PublicBenchmarkRunner.Mode mode = PublicBenchmarkRunner.Mode.GOLD;
            Path candidatePatch = null;
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 >= args.length) throw new IllegalArgumentException("missing value for " + args[i]);
                switch (args[i]) {
                    case "--task-dir" -> taskDir = Path.of(args[i + 1]);
                    case "--work-dir" -> workDir = Path.of(args[i + 1]);
                    case "--image" -> image = args[i + 1];
                    case "--timeout-seconds" -> timeoutSeconds = positive(args[i], args[i + 1]);
                    case "--disk-warning-gb" -> diskWarningGb = positive(args[i], args[i + 1]);
                    case "--mode" -> mode = PublicBenchmarkRunner.Mode.parse(args[i + 1]);
                    case "--candidate-patch" -> candidatePatch = Path.of(args[i + 1]);
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (taskDir == null || workDir == null) {
                throw new IllegalArgumentException("required: --task-dir <dir> --work-dir <dir>");
            }
            if (image.isBlank()) throw new IllegalArgumentException("image must not be blank");
            if (mode == PublicBenchmarkRunner.Mode.MOCK_CANDIDATE && candidatePatch == null) {
                throw new IllegalArgumentException("mock-candidate mode requires --candidate-patch");
            }
            if (mode == PublicBenchmarkRunner.Mode.GOLD && candidatePatch != null) {
                throw new IllegalArgumentException("gold mode does not accept --candidate-patch");
            }
            return new Arguments(taskDir.toAbsolutePath().normalize(), workDir.toAbsolutePath().normalize(),
                    image, timeoutSeconds, Math.multiplyExact(diskWarningGb, 1024L * 1024L * 1024L),
                    mode, candidatePatch == null ? null : candidatePatch.toAbsolutePath().normalize());
        }

        private static long positive(String name, String value) {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new IllegalArgumentException(name + " must be positive");
            return parsed;
        }
    }
}
