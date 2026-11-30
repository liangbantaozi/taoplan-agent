# T01: 扩展 `EvalMode.REVIEW`、`EvalTrialRunner` 与确定性 `ScriptedEvalLlm`

- **所属规格**：[../spec.md](../spec.md)（G2、G3、AC3–AC5）

## 执行步骤
1. 修改既有文件前，将所有本阶段拟修改文件的原始字节备份至 `D:\codextest\taoplan-eval-work\sdd-backups-20261130\003-review-evaluation\files\` 并生成 `backup-manifest.json`（标记 `"pre_state_acceptance": "unverified_pre_state"`）。
2. 在 `EvalMode.java` 新增 `REVIEW("review")`（保持 `EvalCase` 默认 `modes` 仍为 `["react", "plan", "team"]`，保持 Gate A live 白名单仍仅允许 `read-only-locate` 且非 `REVIEW`）。
3. 检查并确保 `ReviewDiffCollector` 在 `--patch` 模式下同样自动剥离/跳过敏感路径（如 `.env`、`.env.*`、`target/` 等）对应的 diff 文件块（若尚未剥离 patch 内的敏感文件 diff section，先备份 `ReviewDiffCollector.java` 再补齐该安全过滤，使工作区模式与补丁模式一致防泄漏！）。
4. 在 `EvalTrialRunner` 中支持 `case REVIEW`：
   - 基于 `ReviewOptions.patchFile("changes.patch", workspace, evalCase.prompt())`（若 `prompt` 已显式带 `--patch` 则用 `ReviewOptions.parse(evalCase.prompt(), workspace)`）构造 `PrReviewRunner(llm, registry, null, out)`；
   - 若 `scenario` 为 `"pr-review-truncated-context-read"`，设置 `runner.setMaxDiffBytes(420)` 以确定性触发 `truncated=true`；
   - 运行审查并将 `outcome.report()`（若存在）序列化写入 `results/review-report.json`，返回 `outcome.formattedMarkdown()` 作为 `answer` 落盘 `results/answer.txt`。
5. 在 `ScriptedEvalLlm` 中识别 `PromptMode.PR_REVIEW`（系统提示词特征，source 记为 `"pr-review"`），为 8 个 `pr-review` 场景提供确定性多轮工具调用与 JSON 响应刺激（仅提供模拟模型刺激，判分完全由独立 `PrReviewSuiteGrader` 执行）。

## 完成标准
- `EvalMain --mode review` 可在单进程离线运行任意 `pr-review` 案例并产出完整 `result.json`、`review-report.json`、`trace.json`、`exchanges.json`。
