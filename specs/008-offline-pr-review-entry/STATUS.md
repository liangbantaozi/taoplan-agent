# 008 状态

2026-12-01 完成。本阶段修改 `evaluation/runner/run_offline_evaluation.ps1`、`evaluation/runner/test_offline_configuration.ps1`、`evaluation/README.md` 和 `docs/evaluation-offline-quickstart.md`。新增本目录的 spec、plan、tasks 和状态记录。CI 与案例文件无本阶段改动。

## 验收

- 独立 `-PrReview` 退出 0，8/8 通过。7 项运行状态为 `completed`，预算用例为 `budget_exceeded`，8 项进程状态均为 `completed`。
- 组合 `-OwnCases -PrReview` 退出 0。编码 suite 90 条记录，其中 71 项通过、19 项不适用。PR Review 8/8 通过，预算用例仍为预期停止。两次运行均明确标记 PublicMock 和 DockerAcceptance 未选择。
- PowerShell 7.6.9 和 5.1.19041.6456 均通过定向检查，包括 7 个配置拒绝、4 个无效 summary 拒绝、11 个 PR Review 退出码场景。5.1 首次受默认执行策略阻止，使用本次子进程的 `RemoteSigned` 重跑通过。Python runner 27/27 通过，相关文件通过 `git diff --check`。
- 使用独立脚本逐项对照报告、runner summary 和原始 result JSON。两轮 review 的案例、fixture、grader 标识一致。组合运行期间共享工作树发生并行改动，组合 review 的源码指纹由 runner 在启动时记录为 `ead2425f…`，独立 review 和组合编码的指纹为 `fb8403c4…`。两轮实际 JAR 的 8,944 个文件条目中 8,943 个逐字节一致，差异仅为内嵌 POM 的运行输出目录，归一化后 POM 一致。原先假设源码指纹相同的复核失败留存；最终按实际 JAR 和用例产物核验。并行 CI 改动前后的有序 30 案例列表一致，007 冻结源码的 6 个哈希全部匹配。

## 证据

- 改前原始字节备份在 `D:/codextest/TaoPlanAgent/tmp/backups/sdd-008-preedit-98510fab/`，清单 SHA-256 为 `796ddd1f6a65315f788d0a7b9711280aea0f25b02a994be32e4a10161147e65a`。四个既有文件在改前与 HEAD 一致，本阶段未单独重跑改前工作树。
- 新证据在 `D:/codextest/TaoPlanAgent/tmp/sdd-008-pr-review-b1371f46/`。独立报告 `standalone/stage1i-20261201-230049-735-1470a6c7/report.json` 的 SHA-256 为 `eb75fb2ae09836c7d551318db024e0d17aa169a257f9bfb3db985de9e1464e42`。组合报告 `combo/stage1i-20261201-230145-991-6f54b543/report.json` 的 SHA-256 为 `5d53721282023e899d3c587dcf1b7884aeb482fcd4dc51b7a7ec14f879f7ac57`。
- 复核 `recount-final.json` 的 SHA-256 为 `5eb53a71cb26dcc96e88288b3151ec0f7e3486add450cf73dd217dac634a13dd`，包含报告、summary、JAR 哈希和逐套件复算结果。JAR 条目对照、PowerShell 和 Python 日志随证据保留。

真实模型调用 0，Docker 执行 0。Maven 通过工作区内的 Maven 缓存副本离线构建，生成物落在工作区 D 盘。无主动 C 盘写入、无提交推送。
