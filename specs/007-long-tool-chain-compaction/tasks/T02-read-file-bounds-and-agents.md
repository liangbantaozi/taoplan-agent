# T02-read-file-bounds-and-agents

1. 在 `src/main/java/com/paicli/tool/ToolRegistry.java` 加固 `readFileForTool`：
   - 省略 `offset/limit` 时流式按行读取，默认上限 `400` 行 / `32_768` 字符；未超限保持 `"文件内容:\n" + 原文` 100% 兼容；超限返回带行号预览与 `offset/limit` 续读提示，超长单行按有效 Unicode 码点边界截断。
   - 带 `offset/limit` 范围读取同步增加 `65_536` 字符总上限保护与安全截断提示。
2. 只读核对 `Agent.java`、`PlanExecuteAgent.java`、`SubAgent.java` 的 `maybeCompactHistory` 调用链，确认三模式单轮长工具链均可自动触发新防线且无副作用（无必要不改无关行）。

验收条件见 `../spec.md` R2。
