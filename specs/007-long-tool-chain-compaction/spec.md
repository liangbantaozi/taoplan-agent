# 007 长工具链上下文裁剪、压缩加固与离线对照验证

状态：**已于 2026-12-01 获用户批准，实施中**。基线为 `codex/evaluation-system` 的 `48992fc`（工作树已跟踪修改 0、暂存区 0，保留 13 个历史未跟踪文件）。范围严格限定本规格，执行分工见 `plan.md`、`STATUS.md` 与 `tasks/`。

## 目标与缺陷背景

1. **单轮长工具链压缩失效**：`ConversationHistoryCompactor` 当前仅按 `userIndices.size() > retainRounds`（默认 3）切分；在单次用户提问触发多轮 `assistant(tool_calls)` + `tool(result)` 迭代（尤其 `PlanExecuteAgent` 单 task 仅初始化 1 条 `user` 消息）时压缩恒跳过。
2. **缺少零 LLM 的工具输出微裁剪防线与读取入口上限**：`ToolRegistry.readFileForTool` 在省略 `offset/limit` 时无界 `Files.readString`，且多轮大工具结果直接入栈，缺少“先确定性裁剪旧 `tool` 输出、仍超限再 LLM 摘要”的两级防线。
3. **摘要失败重试风暴与无反膨胀守卫**：摘要调用异常或返回空串时直接返回 `false`，无退避冷却，后续每轮工具迭代均会重复发起失败摘要调用；替换前未校验 `afterTokens < currentTokens`，且日志原消息数使用了估算值。
4. **图片工具辅助消息边界风险**：`Agent`、`PlanExecuteAgent`、`SubAgent` 的 `appendImageToolMessages` 会在 `tool` 消息后追加 `role="user"` 图片消息，压缩切分必须将其归属到所属工具原子组，不得误判为独立用户轮次。

## 功能与契约规格

### R1 两级压缩与原子工具组边界（T01）

- **原子单元切分**：在 `system` 消息之后，将 `assistant(tool_calls)` + 后续连续 `role="tool"` + 紧随的 `appendImageToolMessages` 图片 `user` 消息视为不可分割的工具原子组；识别并排除历史摘要标记 `user` 消息（`[已压缩的历史对话摘要]`）与图片工具 `user` 消息，不把它们计入独立用户轮次。
- **第一级（Tier-1）确定性旧工具输出微裁剪**：
  - 仅在 `!force` 且 `currentTokens >= triggerTokens` 时先运行。
  - 保护最近 `2` 个工具原子组不裁剪；对更早工具原子组中长度 `>= 1200` 字符且未裁剪的 `tool` 消息做确定性头尾裁剪（保留前缀 320 字符 + 省略字数说明 + 后缀 160 字符，原 `toolCallId` 不变）；对更早工具原子组中的图片 `user` 消息调用 `withoutImageContent("[历史工具图片已裁剪]")`。
  - 先构造候选列表并校验 `prunedTokens < currentTokens`；若裁剪后已低于 `triggerTokens`，直接写回 `history` 并返回 `true`（0 次 LLM 摘要调用）；若仍 `>= triggerTokens`，继续进入 Tier-2，且在 Tier-2 失败或处于冷却期时可保留已降载的 Tier-1 候选并返回 `true`。
- **第二级（Tier-2）多轮 / 单轮长工具链 LLM 摘要**：
  - 保留既有系统提示语 `"你是一个对话摘要助手，只输出摘要本身，不输出元描述。"` 与摘要头 `"[已压缩的历史对话摘要]\n"`，确保既有评测观测与 `ScriptedEvalLlm` 识别 100% 兼容。
  - 优先沿用既有**多轮切分**（独立用户轮次 `> effectiveRetainRounds`）；当独立用户轮次 `<= effectiveRetainRounds` 且存在超过保护数量（自动模式 `2` 组、手动 `compactNow` `1` 组）的工具原子组时，启用**单轮内长工具链切分**：压缩早期片段并将锚点原始 `user` 任务指令保留在确认消息与保留的尾部工具组之间（结构：`[system, user(摘要), assistant(确认), user(锚点原始任务), ...tailToolGroups]`），保证严格角色交替、完整 `tool_call/tool_result` 配对及多次连续压缩幂等不重复堆叠。若锚点原始 `user` 文本自身超过 4000 字符，按头尾保真裁剪以避免反膨胀。
  - 当既无足够多轮、又无足够可切分工具组（如纯 2 轮无工具对话）时保持原样返回 `false`。
- **摘要输入头尾保真**：`summarize()` 组装待摘要文本超 `60_000` 字符时，改为保留头部（最多 20,000 字符，保早期目标）与尾部（最多 40,000 字符，保切分前最新工具结论），中间加省略标记。
- **失败冷却退避、反膨胀守卫与精确日志**：
  - 摘要失败（`IOException`/空串/反膨胀被拒）后，对**同一 `history` 实例**（基于引用身份，不污染其他任务的新建列表）记录冷却计数（默认跳过后续 3 次自动触发，除非 token 较失败时再增长 `>= 25%` 且 `>= 1000` tokens，或调用 `setLlmClient` / 手动 `compactNow`）。
  - 自动模式（`!force`）下必须满足 `afterTokens < workingTokens` 才用摘要结果替换；手动 `compactNow`（`force == true`）保持原有小历史兼容。
  - 日志记录压缩前真实 `history.size()`，移除估算占位。

### R2 `read_file` 默认无界读取防护与三模式核对（T02）

- `ToolRegistry.readFileForTool` 在省略 `offset/limit` 时改用有界流式按行读取：默认上限 `400` 行、`32_768` 字符（硬读取上界防大文件 OOM）。
- 中小文件（未超任一上限）保持原格式 `"文件内容:\n" + 原文`，100% 兼容既有单测与夹具。
- 超限时返回带行号预览及续读提示（`offset=<nextLine>` 与 `limit`），超长单行按有效 Unicode 码点边界安全截断。
- 有 `offset/limit` 的范围读取同步施加字符总量上限（`65_536` 字符），防止单行巨型压缩文本撑爆上下文。
- 核对 `Agent`、`PlanExecuteAgent`、`SubAgent` 的 `maybeCompactHistory` 调用路径，确保单轮长工具链压缩在三模式下均可真实触发，且不破坏 `appendImageToolMessages` 与现有契约。

### R3 单测、三模式集成对照与既有冻结矩阵零回归（T03）

- 保留既有 `ConversationHistoryCompactorTest` 7 项与 `ToolRegistryTest` 全部断言零破坏；补齐 Tier-1 裁剪、单轮长工具链 Tier-2 摘要、连续二次压缩幂等、图片工具组保护、失败冷却退避、反膨胀守卫、头尾摘要截断及 `read_file` 边界单测。
- 新增离线三模式长工具链集成对照测试（覆盖 ReAct / PlanExecuteAgent / SubAgent 在 8k 窗口下的真实压缩触发、工具配对完整性、原始任务目标保真与摘要失败防风暴）。
- 既有 30 个冻结 coding 案例（含 3 个 `context-compaction-*` 案例及 `EvalTrialRunnerTest` 变异负对照）与 8 个 PR review 案例保持 100% 零回归；本阶段不改写冻结案例数量与 `run_offline_evaluation.ps1` 计数。

### R4 独立双轮离线验收与证据归档（T04）

- 外部证据根：`D:/codextest/taoplan-eval-work/sdd-007-long-tool-chain-compaction-20261201/`（用户已批准）。
  - `backup/`：修改前全部目标文件的原始字节副本 + `backup-manifest.json`（路径、字节长度、SHA-256、Git HEAD、状态与验证状态）。
  - `round-1/`、`round-2/`：对同一冻结源码树独立执行两轮离线构建与验证（相关 Java Surefire 回归 + Python runner/layout 单测 + 3 个 `context-compaction-*` 独立 mock 试跑），各自保存原始 XML、日志、逐 trial 结果、`exits.json` 与 `evidence.sha256`。
- 同步在 `AGENTS.md` 补充 `006` 与 `007` 精简项目快照，并更新 `specs/007-long-tool-chain-compaction/STATUS.md`。

## 固定离线环境与硬性红线

- 固定环境：`JAVA_HOME=D:/Java/jdk-17.0.20.1+1`、Maven `-o -Dmaven.repo.local=D:/codextest/taoplan-eval-work/m2`、临时目录 `D:/codextest/taoplan-eval-work/tmp`、`PYTHONDONTWRITEBYTECODE=1`（严禁主动向 C 盘写入）。
- 本阶段无以下授权：真实模型 live 调用、网络下载、Docker 执行、删除任何文件/目录/容器、`git commit` / `git push` / 切分支 / 打标签 / `git reset`。
