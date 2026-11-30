package com.paicli.review;

import java.util.Locale;
import java.util.Objects;

/**
 * 单条结构化代码审查发现。
 */
public record ReviewFinding(
        Severity severity,
        String category,
        String file,
        String lineRange,
        String title,
        String detail,
        String suggestion
) {
    public enum Severity {
        CRITICAL(0),
        HIGH(1),
        MEDIUM(2),
        LOW(3);

        private final int rank;

        Severity(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }

        public boolean isBlocking() {
            return this == CRITICAL || this == HIGH;
        }

        public static Severity fromString(String raw) {
            if (raw == null || raw.isBlank()) {
                return MEDIUM;
            }
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "CRITICAL", "P0", "BLOCKER" -> CRITICAL;
                case "HIGH", "P1", "MAJOR" -> HIGH;
                case "MEDIUM", "MODERATE", "P2" -> MEDIUM;
                case "LOW", "MINOR", "INFO", "P3" -> LOW;
                default -> MEDIUM;
            };
        }
    }

    public ReviewFinding {
        severity = severity == null ? Severity.MEDIUM : severity;
        category = normalize(category, "general");
        file = normalize(file, "");
        lineRange = normalize(lineRange, "");
        title = normalize(title, "未命名问题");
        detail = normalize(detail, "");
        suggestion = normalize(suggestion, "");
    }

    public String location() {
        if (file.isEmpty()) {
            return lineRange.isEmpty() ? "(未定位)" : "L" + lineRange;
        }
        return lineRange.isEmpty() ? file : file + ":" + lineRange;
    }

    private static String normalize(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return Objects.requireNonNull(fallback);
        }
        return value.trim();
    }
}
