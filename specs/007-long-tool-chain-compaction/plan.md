# 007 执行计划

## 阶段编排（主控规划审批 + 子代理执行）

| 任务 | 目标 | 主要涉及文件 | 验证方式 |
| --- | --- | --- | --- |
| **Pre-Backup** | 改前原始字节备份与 SHA-256 清单 | `D:/codextest/taoplan-eval-work/sdd-007-long-tool-chain-compaction-20261201/backup/` | 校验全部拟改文件字节长度与 SHA-256 |
| **T01** | `ConversationHistoryCompactor` 两级防线、单轮原子切分、冷却退避与反膨胀守卫 | `src/main/java/com/paicli/memory/ConversationHistoryCompactor.java` | `ConversationHistoryCompactorTest`（原有 7 项 + 新增正反测） |
| **T02** | `ToolRegistry.readFileForTool` 默认/范围有界读取与三模式调用核对 | `src/main/java/com/paicli/tool/ToolRegistry.java`（及按需 `Agent`/`PlanExecuteAgent`/`SubAgent` 最小核对） | `ToolRegistryTest` + 对应 Agent 单测 |
| **T03** | 新增三模式长工具链离线集成对照测试 + 既有 `eval` 压缩回归 | `src/test/java/com/paicli/memory/ConversationHistoryCompactorTest.java`、`src/test/java/com/paicli/tool/ToolRegistryTest.java`、`src/test/java/com/paicli/memory/LongToolChainCompactionIntegrationTest.java`（新增） | Maven 离线定向套件（覆盖 `memory`/`tool`/`agent`/`eval`） |
| **T04** | 文档快照更新 + 同一源码独立双轮离线验收归档 + 主控逐份复核 | `AGENTS.md`、`specs/007-long-tool-chain-compaction/**`、外部 `round-1/` 与 `round-2/` | 两轮完整 Surefire XML + Python 27 项 + 3 个 `context-compaction-*` mock trial + `evidence.sha256` |

## 关键风险与兼容门禁

1. **`context-compaction-summary-failure-safe` 严格前缀一致**：该案例仅含 1 条小 `tool` 消息（位于最近保留轮次且远小于 `1200` 字符），Tier-1 不触发、Tier-2 抛异常时 `history` 保持原样，确保 `before[1..end].equals(next[1..before.size()])` 100% 通过。
2. **`doesNothingWhenUserTurnsTooFew` 与 `compactNowIgnoresTriggerAndKeepsRecentTurns`**：无工具调用的纯 2 轮对话不触发单轮工具链切分；`force == true` 时不因小示例反膨胀而拒绝 `compactNow`。
3. **跨任务列表冷却隔离**：`PlanExecuteAgent` 跨多 task 复用同一 `historyCompactor` 实例，冷却状态按 `history` 对象引用身份绑定，避免前序任务摘要失败污染后续新任务列表。
4. **C 盘零写入与历史产物保护**：所有 Maven `-Djava.io.tmpdir`、Surefire 报告副本、日志与打包输出均定向至批准的 D 盘目录，绝不覆写任何历史备份或证据目录。
