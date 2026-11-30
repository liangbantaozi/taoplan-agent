# Plan 002: 本地 PR / 代码变更只读审查实施计划 (`002-pr-review`)

- **关联规格**：[spec.md](spec.md)（`APPROVED`）
- **前置基线**：`001-evaluation-layout` 已完成验收；本阶段修改前将待改文件字节备份至 `D:\codextest\taoplan-eval-work\sdd-backups-20261130\002-pr-review\`

---

## 1. 任务卡拆分

| ID | 任务卡 | 核心改动 |
| --- | --- | --- |
| T01 | [T01-policy-and-prompt.md](tasks/T01-policy-and-prompt.md) | `ToolPermissionPolicy` 新增 `PR_REVIEWER` 纯本地只读角色、`AuditLog` 角色白名单、`PromptMode.PR_REVIEW` 与 `prompts/modes/pr-review.md` |
| T02 | [T02-diff-and-report-core.md](tasks/T02-diff-and-report-core.md) | 新增 `com.paicli.review` 包：`ReviewOptions`、`ReviewDiffBundle`、`ReviewDiffCollector`（防选项注入、过滤 `.env*`、64 KiB 截断）、`ReviewFinding`、`ReviewReport`、`ReviewReportParser`、`ReviewReportFormatter` |
| T03 | [T03-runner-and-cli-integration.md](tasks/T03-runner-and-cli-integration.md) | 新增 `PrReviewRunner`；联动 `CliCommandParser`、`Main`（`/review` 处理与 `slashCommandHints`）、`PaiCliCompleter`（`/review` 选项补全）及 `AGENTS.md` / `README.md` / `README.zh-CN.md` |
| T04 | [T04-unit-and-regression-tests.md](tasks/T04-unit-and-regression-tests.md) | 编写 `com.paicli.review.*Test`、策略/CLI/补全联动单测，并运行离线回归核验 AC1–AC5 |

---

## 2. 涉及修改与新增文件清单

### 新增文件
- `src/main/resources/prompts/modes/pr-review.md`
- `src/main/java/com/paicli/review/ReviewOptions.java`
- `src/main/java/com/paicli/review/ReviewDiffBundle.java`
- `src/main/java/com/paicli/review/ReviewDiffCollector.java`
- `src/main/java/com/paicli/review/ReviewFinding.java`
- `src/main/java/com/paicli/review/ReviewReport.java`
- `src/main/java/com/paicli/review/ReviewReportParser.java`
- `src/main/java/com/paicli/review/ReviewReportFormatter.java`
- `src/main/java/com/paicli/review/PrReviewRunner.java`
- `src/test/java/com/paicli/review/ReviewOptionsTest.java`
- `src/test/java/com/paicli/review/ReviewDiffCollectorTest.java`
- `src/test/java/com/paicli/review/ReviewReportParserTest.java`
- `src/test/java/com/paicli/review/PrReviewRunnerTest.java`

### 修改已有文件（修改前必须字节备份）
- `src/main/java/com/paicli/prompt/PromptMode.java`
- `src/main/java/com/paicli/tool/ToolPermissionPolicy.java`
- `src/main/java/com/paicli/policy/AuditLog.java`
- `src/main/java/com/paicli/cli/CliCommandParser.java`
- `src/main/java/com/paicli/cli/PaiCliCompleter.java`
- `src/main/java/com/paicli/cli/Main.java`
- `src/test/java/com/paicli/cli/CliCommandParserTest.java`（如存在则补充 `/review` 用例）
- `src/test/java/com/paicli/cli/PaiCliCompleterTest.java`（如存在则补充 `/review` 补全用例）
- `src/test/java/com/paicli/agent/AgentRoleTest.java` 或对应权限策略测试类
- `AGENTS.md`、`README.md`、`README.zh-CN.md`

---

## 3. 验证方案（D 盘离线模式）

1. 新增 `com.paicli.review.*Test` 全套单测（覆盖 Git 临时仓库 staged/unstaged/base diff、`.env` 过滤、大 diff 截断、`--patch` 路径逃逸拒绝、恶意 `-ref` 拒绝、`PR_REVIEWER` 越权工具拒绝、多轮 `read_file` 审查与 `REQUEST_CHANGES` 升级不变式）。
2. CLI 与策略回归测试：`CliCommandParserTest`、`PaiCliCompleterTest`、`PlanReviewInputParserTest`、`MainInputNormalizationTest`、`ToolRegistryTest`、`ApprovalPolicyTest`、`AuditLogTest`。
3. 保持 `001` Python 布局守护与 Java 评测回归 100% 通过。
