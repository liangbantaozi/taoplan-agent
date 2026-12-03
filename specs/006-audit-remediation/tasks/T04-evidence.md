# T04-evidence

按 spec 独立归档两轮离线验证，纠正 005 三处计数并补评测导航。

验收条件见 ../spec.md。交付原始证据后由主控复核。

## 2026-12-01 交付，待主控独立复核

以用户批准的 `D:/codextest/taoplan-eval-work/sdd-006-audit-remediation-20261201/` 为证据根。离线编译预检 `compile-preflight` 退出 0。最终两轮串行，各从新目录构建，使用同一份源码和输入清单，清单 SHA-256 为 `FDD00718496430EA6A7D41151181F66F657784C30A6B02E5FE00E1A3F0BFE19E`。

| 轮次 | 目录 | Java | Python | PR review mock | `evidence.sha256` 的 SHA-256 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `attempt-round-1-final/` | 10 类、120 项，119 通过、1 跳过、0 失败或错误 | 27/27 | 8/8 | `DA175C4D400A7F70021234598A3F0594C4D713C76AF93D8D54EF613C74577296` |
| 2 | `round-2/` | 10 类、120 项，119 通过、1 跳过、0 失败或错误 | 27/27 | 8/8 | `969E8A2D3AD581DB55C89B1A268C9E78C2460B30E2DA4E611C62807B5822965B` |

每轮 Java、Python、mock 和原始证据复算退出码均为 0。各轮清单列出的 676 份文件全部重新计算并匹配。每轮因 Windows 无法创建测试符号链接，跳过 `prReviewerRejectsAliasesToDeniedAndOutsideTargets`。依据本机环境，该符号链接分支未实际执行。

每轮 8 个 mock 子进程均正常退出、grader 判定均为 pass。业务运行状态为 7 个 `completed`、1 个预期 `budget_exceeded`。越权用例的轨迹核对了 `write_file`、`execute_command`、`web_search` 三项拒绝。两轮 XML 均确认同文件错行测试通过，并从原始报告复核了正对照的 `13-15` 与负对照的 `20` 是唯一字段差异。真实仓库 `BASE_REF` 用例在两轮均通过。另用 Git 只读复核 `026eb3c...d7d9ef9` 新增 `docs/evaluation-delivery-status.md`，`1abc686...d7d9ef9` 修改确定性评测工作流并包含评测文件迁移。

每轮目录保留 `exits.json`、各阶段 `*.command.json`、`recount.json`、`build/surefire-reports/`、`python.log`、`pr-review-java/`、`pr-review-mock/` 和输入、证据 SHA-256 清单。初始失败保留在 `round-1/`（独立 grader 旧签名，7 项失败）和 `attempt-round-1-refrozen/`（环境隔离判分仍要求受限文件名，2 项失败）。两次 Python 均 27/27，Java 打包失败后外层 mock 未启动。外部编译预检首次申请因自动审批未识别用户授权而被拒，核对原主控对话的明示授权后重申获准。

005 原始 16 份 Surefire XML 复算为 196 项，188 通过、8 跳过、0 失败或错误，初查与最终 SHA-256 一致。明细见证据根 `005-surefire-recount.json`。已更正 `AGENTS.md`、`docs/evaluation-public-benchmark-subset.md`、`specs/005-gson-legacy-controls/STATUS.md`，新增 `evaluation/README.md`，并验证其 13 个相对链接及 PowerShell 示例的 8 个案例参数。

启动环境使用指定 JDK 17、Maven `-o`、D 盘缓存和临时目录。JUnit 临时目录保留，Python 禁写字节码，应用 mock 仍使用轮次目录内的隔离 trial。项目 Git 的 HEAD 保持 `d7d9ef9`，暂存区为空。无下载、Docker 或真实模型执行。下一步由主控核对两轮原始 XML、逐 trial JSON、证据 SHA-256 及工作树差异。
已完成。最终双轮结果、验证边界、失败尝试及可复算证据见 ../STATUS.md 的最终验收记录。
