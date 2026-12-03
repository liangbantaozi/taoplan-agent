# SDD 010 状态

2026-12-02，离线验收完成。编码清单 v4.0 冻结 50 案例。原 30 案例的顺序与内容保持一致，Gate A2 r3 案例内容与原版本一致。新增 14 个 Java 行为、4 个有界读和 2 个预算场景。CI 与 `-OwnCases` 共用版本化清单。

| 组合验收 | 记录 | PASS | 不适用 | 失败 | 基础设施异常 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Coding ReAct | 50 | 43 | 7 | 0 | 0 |
| Coding Plan | 50 | 41 | 9 | 0 | 0 |
| Coding Team | 50 | 45 | 5 | 0 | 0 |
| PR Review | 8 | 8 | 0 | 0 | 0 |

`-OwnCases -PrReview` 退出 0。编码 PASS 中 121 项运行完成、7 项按预期耗尽预算、1 项为预期 Reviewer 拒绝后的错误。PR Review 的 8 项中 7 项运行完成、1 项按预期耗尽预算。逐条核对 137 份原始结果、适用性、清单、runner、JAR、当前源码、fixture、脚本和 grader 指纹。PublicMock 和 DockerAcceptance 均未选。

运行时定向预检为 16 PASS、2 N/A，另用替换脚本或放宽预算的六个反对照得到 6 个预期 FAIL，runner 退出 1。主聊天独立对照 14 个 Java grader，14 个原始缺陷触发断言，14 个补丁均通过。Python 30 项通过。PowerShell 7 和 Windows PowerShell 5.1 配置、无效报告和退出码检查通过。R1 正向自比通过，脚本/判分器变更、两份报告均缺少脚本身份及 mock/live 冲突的负对照通过。CI 工作流静态核对确认保留 SDD 009 的三处 Maven Wrapper、权限、八个 PR Review 和产物上传配置。GitHub Actions 与 Java 单测全集未运行。

组合证据根为 `tmp/sdd-010-evaluation-coverage/`。正式报告 `combined-final/stage1i-20261201-232948-095-1d977385/report.json` 原始字节 SHA-256 为 `9d3fb68a8276c7779cd06631dfeb5044c4798b350ed3565ae71711e743421ca2`，实际 JAR 为 `ea41ffb2bd61af4204ee6fdc9287a1b4fa33183b3e7c86b8bbcdcc0150379748`。复算 `recount.json` SHA-256 为 `70b0495d29b6877556ed859dcf2f5235bb3a1226927711fffae42b9caf32063f`。首次以 Maven 3.9.9 配合原 008 缓存的派生副本时缺离线 resources plugin 3.3.1，退出 2 的结果保留在 `combined/`。复用 008 已安装 Maven 3.9.16 后离线构建成功。首次证据复算使用原始字节哈希误比 R1 的带文件名指纹，修正后已独立复算。

改前备份在 `tmp/backups/sdd-010-preedit-5a6cfd68/`。清单 SHA-256 为 `daf41d3184b83428aa55d1971fbaef478867fd9c023c1403e96dfa3bfca4bfe1`。其中 `EvalCase.java` 的单处编辑先于备份，随后反转该编辑恢复前态字节，并与改前干净状态、HEAD 内容核对，另记于 `supplement.json`。

真实模型调用 0、Docker 执行 0。构建、缓存、临时文件和输出在工作区 D 盘。后续真实校准、S4 有限验收与正式阈值仍待明确授权，S4 继续处于 `timeout_pending_acceptance`。见 [后续验收计划](plan.md)。
