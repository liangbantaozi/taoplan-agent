package com.paicli.review;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewReportParserTest {

    @Test
    void parsesStandardJsonAndSortsFindingsBySeverity() {
        String json = """
                {
                  "verdict": "COMMENT",
                  "summary": "发现两处需要关注的问题",
                  "findings": [
                    {
                      "severity": "LOW",
                      "category": "test",
                      "file": "src/A.java",
                      "lineRange": "10",
                      "title": "缺少边界单测",
                      "detail": "未覆盖空输入",
                      "suggestion": "补充空字符串测试"
                    },
                    {
                      "severity": "MEDIUM",
                      "category": "bug",
                      "file": "src/B.java",
                      "lineRange": "20-25",
                      "title": "可能返回 null",
                      "detail": "调用方未判空",
                      "suggestion": "返回 Optional 或空集合"
                    }
                  ],
                  "residualRisks": ["未运行集成测试"]
                }
                """;

        ReviewReport report = ReviewReportParser.parse(json);

        assertFalse(report.fallback());
        assertEquals(ReviewReport.Verdict.COMMENT, report.verdict());
        assertEquals(2, report.findings().size());
        assertEquals(ReviewFinding.Severity.MEDIUM, report.findings().get(0).severity());
        assertEquals(ReviewFinding.Severity.LOW, report.findings().get(1).severity());
        assertEquals(List.of("未运行集成测试"), report.residualRisks());
    }

    @Test
    void enforcesRequestChangesWhenCriticalOrHighFindingExistsInFencedJson() {
        String fenced = """
                以下为审查结果：
                ```json
                {
                  "verdict": "APPROVE",
                  "summary": "看起来不错，但有一处 SQL 注入",
                  "findings": [
                    {
                      "severity": "HIGH",
                      "category": "security",
                      "file": "src/Repo.java",
                      "lineRange": "42",
                      "title": "SQL 拼接导致注入风险",
                      "detail": "直接拼接 userId",
                      "suggestion": "改为 PreparedStatement 参数绑定"
                    }
                  ],
                  "residualRisks": []
                }
                ```
                """;

        ReviewReport report = ReviewReportParser.parse(fenced);

        assertFalse(report.fallback());
        assertEquals(ReviewReport.Verdict.REQUEST_CHANGES, report.verdict());
        assertEquals(1, report.findings().size());
        assertEquals("src/Repo.java:42", report.findings().get(0).location());

        String md = ReviewReportFormatter.formatMarkdown(report);
        assertTrue(md.contains("`REQUEST_CHANGES`"));
        assertTrue(md.contains("**[HIGH]** `src/Repo.java:42`"));
    }

    @Test
    void degradesGracefullyOnMalformedOrNonJsonResponse() {
        ReviewReport broken = ReviewReportParser.parse("{not valid json at all");
        assertTrue(broken.fallback());
        assertEquals(ReviewReport.Verdict.COMMENT, broken.verdict());
        assertTrue(broken.summary().contains("{not valid json"));
        assertFalse(broken.residualRisks().isEmpty());

        ReviewReport empty = ReviewReportParser.parse("   ");
        assertTrue(empty.fallback());
        assertEquals(ReviewReport.Verdict.COMMENT, empty.verdict());
    }
}
