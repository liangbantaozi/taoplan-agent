# T03: `PrReviewRunner` 与 `/review` CLI 全链路集成

- **所属规格**：[../spec.md](../spec.md)（G1、G4、G5、AC3、AC4）

## 执行步骤
1. 实现 `PrReviewRunner`：
   - 接收 `LlmClient`、`ToolRegistry`、`SkillRegistry`、`PrintStream`（及可选最大工具轮数，默认 8）；
   - 当 `ReviewDiffBundle.isEmpty()` 时，不调用 LLM，直接返回无待审变更提示结果；
   - 非空时启动 `RunTraceCollector`（若挂载，mode 为 `"review"`），使用 `PromptAssembler` + `PromptMode.PR_REVIEW` 组装系统提示词，以 `ToolAccessContext.role("PR_REVIEWER")` 过滤暴露工具并执行工具调用循环（走共享并行/顺序工具执行入口并附带 `PR_REVIEWER` 访问上下文，确保 `ToolRegistry` 记录角色权限拦截与 Trace），解析最终输出为 `ReviewReport` 并格式化输出。
2. 联动 CLI 入口（遵循 `AGENTS.md` 硬规则 §2）：
   - `CliCommandParser.java`：新增 `CommandType.REVIEW`，解析 `/review` 与 `/review <payload>`；
   - `Main.java`：在命令分发 switch 中处理 `REVIEW`（复用 `runWithCancelSupport` 与 `renderer` 状态更新），并在 `slashCommandHints()` 中注册 `/review`、`/review --staged`、`/review --base `、`/review --patch `；
   - `PaiCliCompleter.java`：新增 `completeReview(...)`，补全 `--staged`、`--base `、`--patch `。
3. 同步现行文档说明（不改历史快照）：
   - `AGENTS.md`（常用命令补充 `/review` 及 `PR_REVIEWER` 角色简述）
   - `README.md` 与 `README.zh-CN.md`（命令表补充 `/review`）

## 完成标准
- `/review` 全链路编译通过，CLI 解析、提示与补全一致，不改变既有 `/plan`、`/team`、ReAct 默认行为。
