# T03-tests-and-offline-contrast

1. 扩展 `src/test/java/com/paicli/memory/ConversationHistoryCompactorTest.java`（保留原 7 项）：覆盖 Tier-1 裁剪、单轮长工具链 Tier-2 摘要、连续二次压缩幂等、图片工具组原子保留、失败冷却退避与跨列表隔离、Tier-1 降级兜底、反膨胀守卫、头尾摘要截断。
2. 扩展 `src/test/java/com/paicli/tool/ToolRegistryTest.java`（保留既有全部断言）：覆盖无 `offset/limit` 小文件原样兼容、超 400 行截断续读提示、超长单行码点安全截断、范围读取字符上限。
3. 新增 `src/test/java/com/paicli/memory/LongToolChainCompactionIntegrationTest.java`：在 8k 窗口与离线脚本化 `LlmClient` 下实测 `Agent`（ReAct）、`PlanExecuteAgent`（单 task 仅 1 条 `user`）与 `SubAgent`（Team）三模式真实长工具链触发裁剪/压缩、工具配对完整性、任务目标保真与摘要失败防风暴。
4. 验证既有 30 案例 `eval` 压缩相关测试零回归。

验收条件见 `../spec.md` R3。
