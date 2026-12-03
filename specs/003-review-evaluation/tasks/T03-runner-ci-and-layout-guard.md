# T03: 升级 Runner / CI / 布局守护与文档

- **所属规格**：[../spec.md](../spec.md)（G2、G5、AC1、AC3）

## 执行步骤
1. 更新 `evaluation/runner/run_trials.py` 与 `evaluation/runner/compare_results.py`：
   - 将合法模式集合从 `("react", "plan", "team")` 扩充为 `("react", "plan", "team", "review")`（保持默认 `--modes` 仍为 `["react", "plan", "team"]` 不变）；
   - 确保 `run_trials.py` 计算 `graderSha256` 时，对 `evaluation/suites/pr-review/graders/PrReviewSuiteGrader.java`（以 `evaluation/` 开头）自动按真实文件计算 SHA-256。
2. 升级 `evaluation/runner/test_evaluation_layout.py`：
   - 新增对 `evaluation/suites/pr-review/` 的只读守护断言：校验 `manifest.json` 合法且与 `cases/*.json`（8 个）及 CI 中的 `pr-review` 清单完全一致；每个案例引用的 `fixture` 与 `grader` 路径合法且真实存在；整个 `evaluation/suites/` 树无 `target/`、`__pycache__/`、`*.pyc`、`.class` 或根 `.env`。
3. 更新 `.github/workflows/evaluation-deterministic.yml`：
   - 在 Java 测试清单中加入新增的 `PrReviewRunnerTest,ReviewOptionsTest,ReviewDiffCollectorTest,ReviewReportParserTest,PrReviewEvalSuiteTest`；
   - 保持原有 30 案例 `coding` 矩阵步骤不变，新增独立步骤 `Run the frozen PR review mock suite`（输出到 `tmp\evaluation-ci-review` 并纳入 artifact 脱敏汇总上传）。
4. 更新 `evaluation/runner/run_offline_evaluation.ps1`（可选新增 `-PrReviewSuite` 开关或在测试中保持既有参数 100% 兼容；注意若更新脚本，确保 `test_offline_configuration.ps1` 继续 100% 通过！）。
5. 同步更新 `AGENTS.md`、`docs/evaluation-offline-quickstart.md`、`docs/evaluation-publication.md` 的现行套件说明（绝不修改历史评测快照段落）。

## 完成标准
- Python runner 单测、对比器单测、布局守护单测及 PowerShell 离线配置检查全部通过。
