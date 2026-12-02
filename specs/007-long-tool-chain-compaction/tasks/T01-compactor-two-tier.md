# T01-compactor-two-tier

在 `src/main/java/com/paicli/memory/ConversationHistoryCompactor.java` 实现两级长工具链压缩防线与安全守卫：
1. 工具原子组识别（`assistant(tool_calls)` + 连续 `tool` + 紧随图片工具 `user` 消息）与真实用户轮次识别（排除摘要标记与图片工具消息）。
2. Tier-1 确定性旧工具输出微裁剪（保护最近 2 组，`>= 1200` 字符头尾保留 320/160，旧图片消息去载荷），低于阈值直接返回 `true`（0 LLM 调用）。
3. Tier-2 兼容多轮切分并新增单轮长工具链切分（保留锚点原始 `user` 任务指令，严格角色交替，支持连续多次压缩幂等）。
4. 摘要输入超 60,000 字符时头尾保真截断（20k + 40k）；失败/空摘要/反膨胀时按 `history` 引用身份记录冷却退避；自动模式增加 `afterTokens < workingTokens` 反膨胀守卫；日志记录真实压缩前消息数。

验收条件见 `../spec.md` R1。
