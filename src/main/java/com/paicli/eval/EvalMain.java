package com.paicli.eval;

import java.nio.file.Path;

/** One-process-per-trial evaluation entry point. */
public final class EvalMain {
    private EvalMain() {}

    public static void main(String[] args) throws Exception {
        Arguments parsed = Arguments.parse(args);
        EvalCase evalCase = EvalCase.read(parsed.caseFile);
        EvalResult result = new EvalTrialRunner().run(
                evalCase, parsed.mode, parsed.repositoryRoot, parsed.trialRoot);
        System.out.println(result.toJson());
        if (result.runStatus() == EvalResult.RunStatus.ERROR
                && result.errorCategory() == EvalResult.ErrorCategory.INFRA_ERROR) {
            System.exit(2);
        }
    }

    private record Arguments(Path caseFile, Path repositoryRoot, Path trialRoot, EvalMode mode) {
        private static Arguments parse(String[] args) {
            Path caseFile = null;
            Path repositoryRoot = null;
            Path trialRoot = null;
            EvalMode mode = EvalMode.REACT;
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 >= args.length) throw new IllegalArgumentException("missing value for " + args[i]);
                switch (args[i]) {
                    case "--case" -> caseFile = Path.of(args[i + 1]);
                    case "--repo" -> repositoryRoot = Path.of(args[i + 1]);
                    case "--trial-dir" -> trialRoot = Path.of(args[i + 1]);
                    case "--mode" -> mode = EvalMode.parse(args[i + 1]);
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (caseFile == null || repositoryRoot == null || trialRoot == null) {
                throw new IllegalArgumentException("required: --case <json> --repo <root> --trial-dir <fresh-dir>");
            }
            return new Arguments(caseFile.toAbsolutePath().normalize(),
                    repositoryRoot.toAbsolutePath().normalize(), trialRoot.toAbsolutePath().normalize(), mode);
        }
    }
}
