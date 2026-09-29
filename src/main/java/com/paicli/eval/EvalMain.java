package com.paicli.eval;

import java.nio.file.Path;

/** One-process-per-trial evaluation entry point. */
public final class EvalMain {
    private EvalMain() {}

    public static void main(String[] args) throws Exception {
        Arguments parsed = Arguments.parse(args);
        EvalCase evalCase = EvalCase.read(parsed.caseFile);
        EvalResult result = new EvalTrialRunner().run(
                evalCase, parsed.mode, parsed.repositoryRoot, parsed.trialRoot,
                parsed.backend, parsed.provider, parsed.model, parsed.baseUrl);
        System.out.println(result.toJson());
        if (result.runStatus() == EvalResult.RunStatus.ERROR
                && result.errorCategory() == EvalResult.ErrorCategory.INFRA_ERROR) {
            System.exit(2);
        }
    }

    private record Arguments(Path caseFile, Path repositoryRoot, Path trialRoot, EvalMode mode,
                             EvalBackend backend, String provider, String model, String baseUrl) {
        private static Arguments parse(String[] args) {
            Path caseFile = null;
            Path repositoryRoot = null;
            Path trialRoot = null;
            EvalMode mode = EvalMode.REACT;
            EvalBackend backend = EvalBackend.MOCK;
            String provider = null;
            String model = null;
            String baseUrl = null;
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 >= args.length) throw new IllegalArgumentException("missing value for " + args[i]);
                switch (args[i]) {
                    case "--case" -> caseFile = Path.of(args[i + 1]);
                    case "--repo" -> repositoryRoot = Path.of(args[i + 1]);
                    case "--trial-dir" -> trialRoot = Path.of(args[i + 1]);
                    case "--mode" -> mode = EvalMode.parse(args[i + 1]);
                    case "--backend" -> backend = EvalBackend.parse(args[i + 1]);
                    case "--provider" -> provider = args[i + 1];
                    case "--model" -> model = args[i + 1];
                    case "--base-url" -> baseUrl = args[i + 1];
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (caseFile == null || repositoryRoot == null || trialRoot == null) {
                throw new IllegalArgumentException("required: --case <json> --repo <root> --trial-dir <fresh-dir>");
            }
            if (backend == EvalBackend.LIVE
                    && (provider == null || provider.isBlank() || model == null || model.isBlank())) {
                throw new IllegalArgumentException("live backend requires --provider and --model");
            }
            return new Arguments(caseFile.toAbsolutePath().normalize(),
                    repositoryRoot.toAbsolutePath().normalize(), trialRoot.toAbsolutePath().normalize(), mode,
                    backend, provider, model, baseUrl);
        }
    }
}
