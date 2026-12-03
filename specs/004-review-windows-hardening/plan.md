# Plan 004: `/review` Windows 路径加固与审查套件句柄隔离实施计划 (`004-review-windows-hardening`)

- **关联规格**：[spec.md](spec.md)（`APPROVED`）
- **阶段状态**：`COMPLETED`
- **前置基线**：`codex/evaluation-system@d7d9ef9`；已备份待改文件原始字节至 `D:\codextest\taoplan-eval-work\sdd-backups-20261130\004-review-windows-hardening\`（SHA-256 `e4847a1b1e19b4c1d4cf991b21d418aa61834fde7148890a285795c3ce032cc9`）

---

## 1. 任务卡拆分

| ID | 任务卡 | 核心改动 |
| --- | --- | --- |
| T01 | [T01-git-quotepath-and-rename.md](tasks/T01-git-quotepath-and-rename.md) | `ReviewDiffCollector` 统一加 `-c core.quotePath=false`、支持 `rename to` / 含空格路径解析、兜底 `InvalidPathException`；同步加固 `ReviewOptions.validatePatchPath` |
| T02 | [T02-eval-tempdir-and-regression.md](tasks/T02-eval-tempdir-and-regression.md) | `PrReviewEvalSuiteTest` 改用 `target/eval-pr-review/` 隔离工作目录；`ReviewDiffCollectorTest` 新增中文路径与重命名单测；执行离线连续回归验收 |

---

## 2. 涉及修改文件清单（修改前先做 D 盘字节备份）

- `src/main/java/com/paicli/review/ReviewDiffCollector.java`
- `src/main/java/com/paicli/review/ReviewOptions.java`
- `src/test/java/com/paicli/review/ReviewDiffCollectorTest.java`
- `src/test/java/com/paicli/eval/PrReviewEvalSuiteTest.java`

---

## 3. 验证方案（D 盘离线模式）

1. 运行 `ReviewOptionsTest,ReviewDiffCollectorTest,ReviewReportParserTest,PrReviewRunnerTest,PrReviewEvalSuiteTest`（连续 2 轮确认零句柄锁偶发错误）。
2. 运行 Python 执行器与双套件布局守护：`python -B -m unittest evaluation.runner.test_run_trials evaluation.runner.test_compare_results evaluation.runner.test_evaluation_layout`。
3. 运行 `pr-review` 8 案例离线矩阵，确认 `8 pass / 0 fail`。
