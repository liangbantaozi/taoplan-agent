package com.paicli.review;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 强类型结构化审查报告。
 *
 * 不变式：
 * - findings 按严重度降序稳定排序（CRITICAL → HIGH → MEDIUM → LOW）；
 * - 只要存在 CRITICAL 或 HIGH 发现，verdict 必须升级为 REQUEST_CHANGES。
 */
public record ReviewReport(
        Verdict verdict,
        String summary,
        List<ReviewFinding> findings,
        List<String> residualRisks,
        boolean fallback
) {
    public enum Verdict {
        APPROVE,
        COMMENT,
        REQUEST_CHANGES;

        public static Verdict fromString(String raw) {
            if (raw == null || raw.isBlank()) {
                return COMMENT;
            }
            String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            return switch (normalized) {
                case "APPROVE", "APPROVED", "LGTM" -> APPROVE;
                case "REQUEST_CHANGES", "CHANGES_REQUESTED", "REJECT", "BLOCK" -> REQUEST_CHANGES;
                default -> COMMENT;
            };
        }
    }

    public ReviewReport {
        List<ReviewFinding> sorted = new ArrayList<>();
        if (findings != null) {
            for (ReviewFinding f : findings) {
                if (f != null) {
                    sorted.add(f);
                }
            }
        }
        sorted.sort(Comparator.comparingInt(f -> f.severity().rank()));

        boolean hasBlocking = sorted.stream().anyMatch(f -> f.severity().isBlocking());
        Verdict effectiveVerdict = verdict == null ? Verdict.COMMENT : verdict;
        if (hasBlocking) {
            effectiveVerdict = Verdict.REQUEST_CHANGES;
        }
        verdict = effectiveVerdict;
        summary = (summary == null || summary.isBlank()) ? "审查完成。" : summary.trim();
        findings = List.copyOf(sorted);

        List<String> cleanRisks = new ArrayList<>();
        if (residualRisks != null) {
            for (String risk : residualRisks) {
                if (risk != null && !risk.isBlank()) {
                    cleanRisks.add(risk.trim());
                }
            }
        }
        residualRisks = List.copyOf(cleanRisks);
    }

    public static ReviewReport normalized(Verdict verdict,
                                          String summary,
                                          List<ReviewFinding> findings,
                                          List<String> residualRisks,
                                          boolean fallback) {
        return new ReviewReport(verdict, summary, findings, residualRisks, fallback);
    }
}
