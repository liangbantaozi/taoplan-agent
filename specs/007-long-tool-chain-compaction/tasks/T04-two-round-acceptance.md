# T04-two-round-acceptance

1. 在 `AGENTS.md` 补充 `006` 与 `007` 精简项目快照，更新 `specs/007-long-tool-chain-compaction/STATUS.md`。
2. 以批准的 `D:/codextest/taoplan-eval-work/sdd-007-long-tool-chain-compaction-20261201/` 为证据根，保留改前备份 `backup/` 与暂停中断目录 `round-1/`，新建 `round-1-final/` 与 `round-2-final/` 对同一冻结源码树（6 文件 `source-manifest.sha256` SHA-256 = `5901ab46ef42b6898d077facb47e824a83d62044c9657f1be130a733cfa90fb1`）串行执行独立两轮离线验收。

## 2026-12-01 最终双轮验收汇总（主控已独立逐份复核）

| 轮次 | 目录 | Java Surefire（9 类） | Python | Compaction Mock（3 案例） | `evidence.sha256`（78 条，0 偏差） |
| --- | --- | --- | --- | --- | --- |
| 1 | `round-1-final/` | 106 项：105 通过、1 跳过、0 失败/错误 | 27/27 | 3/3 pass（`true`/`true`/`false`） | `84f0d85025416243e71f8b39aee1faac3b29c51f2168bdbdfbafd3d07a02984e` |
| 2 | `round-2-final/` | 106 项：105 通过、1 跳过、0 失败/错误 | 27/27 | 3/3 pass（`true`/`true`/`false`） | `f7a57d03b93d4f18def0722af24c03d44b9ebacc5492498d61d9de93b1d1d13e` |

- 每轮均使用派生只读 `$roundDir/offline-pom.xml` 将构建输出、Surefire XML、临时目录与日志完全隔离至各自轮次目录（仓库 `pom.xml` 零改动），`exits.json` 全部退出码为 `0`。
- 两轮独立打包 JAR SHA-256 依次为 `887063d19e139f2842c5e7804204d4a90df35d05b76f68061092df11372681e4` 与 `ed8fb2fb697337c670ab6cb5a2f128cd0c3d5dd665292a4217ac867abe1a69c5`。
- 已完成，详见 `../STATUS.md`。
