package com.paicli.eval;

import java.util.List;

public record EvalSummary(
        int totalTrials,
        int startedTrials,
        int validTrials,
        int passedTrials,
        int failedTrials,
        int infraErrorTrials,
        int operatorCancelledTrials,
        int unclassifiedTrials,
        int notStartedTrials,
        Double passRate
) {
    public static EvalSummary from(List<EvalResult> results) {
        List<EvalResult> safe = results == null ? List.of() : List.copyOf(results);
        int notStarted = count(safe, result -> result.runStatus() == EvalResult.RunStatus.NOT_STARTED);
        int passed = count(safe, result -> result.evalVerdict() == EvalResult.EvalVerdict.PASS);
        int failed = count(safe, result -> result.evalVerdict() == EvalResult.EvalVerdict.FAIL);
        int infra = count(safe, result -> result.errorCategory() == EvalResult.ErrorCategory.INFRA_ERROR);
        int cancelled = count(safe,
                result -> result.errorCategory() == EvalResult.ErrorCategory.OPERATOR_CANCELLED);
        int unclassified = count(safe, result -> result.evalVerdict() == EvalResult.EvalVerdict.NOT_EVALUATED
                && result.errorCategory() == null && result.runStatus() != EvalResult.RunStatus.NOT_STARTED);
        int valid = passed + failed;
        return new EvalSummary(safe.size(), safe.size() - notStarted, valid, passed, failed,
                infra, cancelled, unclassified, notStarted,
                valid == 0 ? null : (double) passed / valid);
    }

    private static int count(List<EvalResult> results,
                             java.util.function.Predicate<EvalResult> predicate) {
        return (int) results.stream().filter(predicate).count();
    }
}
