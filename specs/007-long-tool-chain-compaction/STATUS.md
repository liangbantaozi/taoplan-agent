# 007 状态

- **2026-12-01 21:38**：用户批准立项 `specs/007-long-tool-chain-compaction` 及外部证据根 `D:/codextest/taoplan-eval-work/sdd-007-long-tool-chain-compaction-20261201/`。基线为 `codex/evaluation-system` @ `48992fc`（工作树已跟踪修改 0、暂存区 0，保留 13 个历史未跟踪文件）。已在 `backup/` 完成 9 个拟改文件的改前原始字节备份（`backup-manifest.json` SHA-256 `392b6ed93b287149b16a6cfcc9c1231d41d271fb09b44c2fa907227c9877ab82`）。
- **2026-12-01 21:56（T01–T02 完成并经主控代码复核）**：
  - `src/main/java/com/paicli/memory/ConversationHistoryCompactor.java`：原子工具组识别（含图片工具辅助 `user` 消息）、Tier-1 确定性旧工具输出与旧图片微裁剪、Tier-2 单轮长工具链切分与锚点原始指令保真、60k 摘要输入头尾截断（20k + 40k）、按 `history` 引用隔离的失败冷却退避、自动模式反膨胀守卫与精确消息数日志。
  - `src/main/java/com/paicli/tool/ToolRegistry.java`：`readFileForTool` 省略 `offset/limit` 默认 400 行 / 32,768 字符流式上限（中小文件原格式兼容）、范围读取 65,536 字符上限及 UTF-16 代理对安全截断。
  - `src/main/java/com/paicli/agent/SubAgent.java`：`maybeCompactHistory` 取 `toolRegistry` 与 `ContextProfile.from(llmClient)` 较紧触发阈值，保证独立 8k `SubAgent` 可正常触发压缩。
- **2026-12-01 22:11（T03 完成）**：
  - 扩展 `ConversationHistoryCompactorTest`（7 → 16 项）与 `ToolRegistryTest`（26 → 30 项），新增三模式 8k 窗口离线集成对照测试 `LongToolChainCompactionIntegrationTest`（3 项）；9 类离线回归 106 项通过（105 通过、1 跳过、0 失败/错误）。
- **2026-12-01 22:14（用户暂停检查点）**：中止运行中的首轮 T04 子代理并原样保留中断目录 `round-1/`（不删除、不覆写）。

## 最终验收（2026-12-01 22:39，COMPLETED）

T01–T04 已完成主控独立复核。同一冻结源码与测试树（6 文件清单 `source-manifest.sha256` SHA-256 为 `5901ab46ef42b6898d077facb47e824a83d62044c9657f1be130a733cfa90fb1`，两轮运行前后四次校验及当前工作树逐行复算均 0 偏差）在批准的外部证据根下新建 `round-1-final/` 与 `round-2-final/` 串行完成两轮独立离线构建与验证：

- **Java Surefire（9 类 / 9 XML）**：每轮 `106` 项 = **`105` 通过、`1` 跳过、`0` 失败、`0` 错误**；跳过项为既有 `ToolRegistryTest.prReviewerRejectsAliasesToDeniedAndOutsideTargets(Path)`（本机 Windows 无符号链接创建权限）。
- **Python runner/layout 单测**：每轮 **`27/27` 通过**（`PYTHONDONTWRITEBYTECODE=1`）。
- **离线 `context-compaction-*` mock 试跑（使用当轮独立打包 JAR）**：每轮 **`3/3` `completed` / `completed` / `pass`**（`goal-fidelity`: `compacted=true`、`recent-turn-retention`: `compacted=true`、`summary-failure-safe`: `compacted=false`）。
- **独立证据清单复核**：两轮 `exits.json` 全部退出码为 `0`、`recount.json` `issues=[]`；每轮 `78` 条 `evidence.sha256` 经主控逐条复算均 `0` mismatch；清单自身 SHA-256 依次为：
  - `round-1-final/evidence.sha256`：`84f0d85025416243e71f8b39aee1faac3b29c51f2168bdbdfbafd3d07a02984e`（JAR `887063d1...`）
  - `round-2-final/evidence.sha256`：`f7a57d03b93d4f18def0722af24c03d44b9ebacc5492498d61d9de93b1d1d13e`（JAR `ed8fb2fb...`）
- **边界与残余说明**：全程 0 真实模型调用、0 Docker 执行、0 网络下载、0 C 盘主动写入；历史 `backup/` 与中断的 `round-1/` 原样保留；Windows 符号链接权限用例仍待具备权限的环境补验。阶段在本地工作树收口完成，暂存区为空；本地 `git commit` 与下一阶段等待用户指示。
