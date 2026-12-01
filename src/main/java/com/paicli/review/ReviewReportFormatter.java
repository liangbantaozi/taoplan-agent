package com.paicli.review;

/**
 * 将 {@link ReviewReport} 渲染为风险先行、行号可定位的终端 Markdown 文本。
 */
public final class ReviewReportFormatter {

    private ReviewReportFormatter() {
    }

    public static String formatMarkdown(ReviewReport report) {
        return formatMarkdown(report, null);
    }

    public static String formatMarkdown(ReviewReport report, ReviewDiffBundle bundle) {
        if (report == null) {
            return "无审查报告。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("## 代码审查报告\n\n");
        sb.append("- **结论**：`").append(report.verdict().name()).append("`");
        if (report.fallback()) {
            sb.append("（降级文本模式）");
        }
        sb.append('\n');

        if (bundle != null) {
            sb.append("- **范围**：").append(bundle.sourceDescription()).append('\n');
            sb.append("- **涉及文件**：").append(bundle.changedFiles().size()).append(" 个");
            if (bundle.truncated()) {
                sb.append("（已计入 ").append(bundle.totalRawBytes()).append(" bytes，预览已截断）");
            }
            sb.append('\n');
            if (!bundle.skippedPaths().isEmpty()) {
                sb.append("- **已跳过敏感/噪音路径**：").append(bundle.skippedPaths().size()).append(" 个\n");
            }
        }

        sb.append("\n### 摘要\n\n");
        sb.append(report.summary()).append('\n');

        sb.append("\n### 审查发现（").append(report.findings().size()).append("）\n\n");
        if (report.findings().isEmpty()) {
            sb.append("未发现需要修改的实质性缺陷。\n");
        } else {
            int idx = 1;
            for (ReviewFinding finding : report.findings()) {
                sb.append(idx++).append(". **[")
                        .append(finding.severity().name())
                        .append("]** `")
                        .append(finding.location())
                        .append("` — ")
                        .append(finding.title())
                        .append(" (`").append(finding.category()).append("`)\n");
                sb.append("   - 引用：").append(finding.referenceStatus().label()).append('\n');
                if (!finding.detail().isEmpty()) {
                    sb.append("   - 说明：").append(finding.detail()).append('\n');
                }
                if (!finding.suggestion().isEmpty()) {
                    sb.append("   - 建议：").append(finding.suggestion()).append('\n');
                }
            }
        }

        boolean hasResidual = !report.residualRisks().isEmpty() || (bundle != null && bundle.truncated());
        if (hasResidual) {
            sb.append("\n### 残余风险与测试缺口\n\n");
            for (String risk : report.residualRisks()) {
                sb.append("- ").append(risk).append('\n');
            }
            if (bundle != null && bundle.truncated()) {
                sb.append("- 输入 diff 超出长度上限已截断，建议结合重点文件复核未展示部分。\n");
            }
        }

        return sb.toString().trim();
    }
}
