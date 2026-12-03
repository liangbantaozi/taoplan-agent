package com.paicli.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析模型输出为强类型 {@link ReviewReport}；遇到非标准 JSON 时安全降级为 COMMENT 报告。
 */
public final class ReviewReportParser {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern JSON_FENCE = Pattern.compile("```(?:json)?\\s*(\\{[\\s\\S]*?})\\s*```", Pattern.CASE_INSENSITIVE);
    private static final int MAX_FALLBACK_SUMMARY_CHARS = 2_000;

    private ReviewReportParser() {
    }

    public static ReviewReport parse(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return ReviewReport.normalized(
                    ReviewReport.Verdict.COMMENT,
                    "模型未返回审查内容。",
                    List.of(),
                    List.of("审查输出为空，请重试或缩小变更范围。"),
                    true
            );
        }

        String candidate = extractJsonObject(rawResponse);
        if (candidate != null) {
            try {
                JsonNode root = MAPPER.readTree(candidate);
                if (root != null && root.isObject()
                        && (root.has("verdict") || root.has("summary") || root.has("findings"))) {
                    return fromJson(root);
                }
            } catch (Exception ignored) {
                // Fall through to safe degradation.
            }
        }

        String trimmed = rawResponse.trim();
        if (trimmed.length() > MAX_FALLBACK_SUMMARY_CHARS) {
            trimmed = trimmed.substring(0, MAX_FALLBACK_SUMMARY_CHARS) + "...(已截断)";
        }
        return ReviewReport.normalized(
                ReviewReport.Verdict.COMMENT,
                trimmed,
                List.of(),
                List.of("模型未按标准 JSON 契约输出，已安全降级为纯文本摘要。"),
                true
        );
    }

    private static ReviewReport fromJson(JsonNode root) {
        ReviewReport.Verdict verdict = ReviewReport.Verdict.fromString(root.path("verdict").asText(""));
        String summary = root.path("summary").asText("");

        List<ReviewFinding> findings = new ArrayList<>();
        JsonNode findingsNode = root.path("findings");
        if (findingsNode.isArray()) {
            for (JsonNode item : findingsNode) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                ReviewFinding.Severity severity = ReviewFinding.Severity.fromString(item.path("severity").asText(""));
                String category = item.path("category").asText("");
                String file = item.path("file").asText("");
                String lineRange = firstNonBlank(
                        item.path("lineRange").asText(""),
                        item.path("line_range").asText(""),
                        item.path("line").asText("")
                );
                String title = item.path("title").asText("");
                String detail = item.path("detail").asText("");
                String suggestion = item.path("suggestion").asText("");
                findings.add(new ReviewFinding(severity, category, file, lineRange, title, detail, suggestion));
            }
        }

        List<String> residualRisks = new ArrayList<>();
        JsonNode risksNode = root.has("residualRisks") ? root.path("residualRisks") : root.path("residual_risks");
        if (risksNode.isArray()) {
            for (JsonNode risk : risksNode) {
                if (risk != null && risk.isTextual() && !risk.asText().isBlank()) {
                    residualRisks.add(risk.asText().trim());
                }
            }
        } else if (risksNode.isTextual() && !risksNode.asText().isBlank()) {
            residualRisks.add(risksNode.asText().trim());
        }

        return ReviewReport.normalized(verdict, summary, findings, residualRisks, false);
    }

    private static String extractJsonObject(String raw) {
        Matcher fenced = JSON_FENCE.matcher(raw);
        if (fenced.find()) {
            return fenced.group(1).trim();
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return raw.substring(start, end + 1).trim();
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }
}
