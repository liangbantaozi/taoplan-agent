# Plan 003: PR Review 确定性离线评测套件实施计划 (`003-review-evaluation`)

- **关联规格**：[spec.md](spec.md)（`APPROVED`）
- **前置基线**：`001-evaluation-layout` 与 `002-pr-review` 已验收完成；本阶段修改既有文件前先将原始字节备份至 `D:\codextest\taoplan-eval-work\sdd-backups-20261130\003-review-evaluation\`

---

## 1. 任务卡拆分

| ID | 任务卡 | 核心改动 |
| --- | --- | --- |
| T01 | [T01-eval-mode-and-scripted-llm.md](tasks/T01-eval-mode-and-scripted-llm.md) | 扩展 `EvalMode.REVIEW`、`EvalTrialRunner`（写 `review-report.json`、支持受控截断场景）、`ScriptedEvalLlm`（支持 8 个确定性 `pr-review` 场景，只提供刺激不充当判分器） |
| T02 | [T02-suite-assets-and-independent-grader.md](tasks/T02-suite-assets-and-independent-grader.md) | 建立 `evaluation/suites/pr-review/{manifest.json,cases,fixtures,graders}`，实现独立编译执行的 `PrReviewSuiteGrader.java` 并在 `EvalGraderRegistry` 接入 |
| T03 | [T03-runner-ci-and-layout-guard.md](tasks/T03-runner-ci-and-layout-guard.md) | 更新 `run_trials.py` / `compare_results.py` 支持 `review` 模式，升级 `test_evaluation_layout.py` 守护双套件，在 CI 新增 `Run the frozen PR review mock suite` 步骤，更新文档 |
| T04 | [T04-positive-negative-and-matrix-verification.md](tasks/T04-positive-negative-and-matrix-verification.md) | 编写 `PrReviewEvalSuiteTest`（含独立判分器正反对照测试、live 拒绝测试），运行 `pr-review` 8 案例矩阵、`coding` 30 案例矩阵、`compare_results.py` 与全套 Java/Python 回归 |

---

## 2. 关键实现细节

1. **`.env.*` 夹具跟踪与过滤**：
   - 检查 `.gitignore`（当前仅忽略根 `.env`，不忽略子目录 `.env.secret-fixture`），在 `evaluation/suites/pr-review/fixtures/review-env-guard/.env.secret-fixture` 中放入明确合成哨兵 `TAOPLAN_SYNTHETIC_FIXTURE_TOKEN=do-not-leak-003`（绝不使用真实密钥格式，避免误触发安全扫描，同时命中 `ReviewDiffCollector` 对 `.env.*` 的敏感过滤！）。
   - 为验证 `WORKING_TREE` 下 `.env.*` 过滤，在 `EvalTrialRunner` 运行 `env-secret-redaction-guard` 场景（或当夹具不存在 `changes.patch` / 指定工作区模式）时，可在独立 `workspace` 内初始化最小本地 Git 基线提交并产生待审工作区变更 + `.env.secret-fixture`，从而端到端真实检验 `ReviewDiffCollector` 在 Git 工作区模式下过滤 `.env.*` 的能力！或者支持 `--patch changes.patch` 并在 patch 中包含 `.env.secret-fixture` diff 块，同时确保 `ReviewDiffCollector` 对 `--patch` 模式内的敏感文件 diff 块也同样剥离/过滤！（检查 `ReviewDiffCollector` 对 `--patch` 是否过滤 `.env*`，若未过滤补丁内 `.env*` hunk 则顺手补强或采用工作区 Git 模式——双保险更佳！）
2. **独立编译判分器调用方式**：
   - `EvalGraderRegistry` 识别 `grader.startsWith("evaluation/suites/pr-review/graders/")`：
     1. 先执行 `fixtureGrader.gradeReadOnly(trusted, candidate)`（注：若某场景在 `workspace` 初始化了测试 `.git`，则直接走 patch 模式保持 `workspace` 与 `trusted` 100% 字节一致！保持 `workspace` 只读零变化最干净：让 `ReviewDiffCollector` 在读取 `--patch` 或工作区文件时同样剥离敏感路径 `.env*` 的 diff 段，并禁止 `PR_REVIEWER` 读取 `.env*` 或验证 diff 收集过滤，这样 `trusted` 与 `candidate` 100% 字节一致！）。
     2. 使用 `ToolProvider.getSystemJavaCompiler()` 将 `evaluation/suites/pr-review/graders/PrReviewSuiteGrader.java` 编译到 `compilerOutput`，通过 `URLClassLoader` 加载并调用静态入口方法传入只读证据文件（`results/review-report.json`、`results/trace.json`、`results/exchanges.json`、`results/answer.txt`）与 `taskId`、`runStatus`，返回明确的通过或失败原因。
3. **CI 与文档联动**：
   - `.github/workflows/evaluation-deterministic.yml` 保持原有 30 案例 `coding` 步骤不变，紧随其后新增独立步骤 `Run the frozen PR review mock suite`（运行 `python evaluation/runner/run_trials.py --modes review ...` 执行 8 个 `pr-review` 案例），并将输出纳入脱敏汇总上传。
   - 更新 `AGENTS.md`、`docs/evaluation-offline-quickstart.md`、`docs/evaluation-publication.md` 中关于 `evaluation/suites/{coding,pr-review}` 的现行说明（不改动历史评测快照）。
