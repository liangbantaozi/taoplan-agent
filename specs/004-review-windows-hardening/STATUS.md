# Status 004: `004-review-windows-hardening`

- **当前阶段**：`COMPLETED（离线双轮回归验收通过，2026-11-30）`
- **规格状态**：[spec.md](spec.md) — `APPROVED`
- **计划状态**：[plan.md](plan.md) — `COMPLETED`
- **阶段备份**：`D:\codextest\taoplan-eval-work\sdd-backups-20261130\004-review-windows-hardening\backup-manifest.json`（4 文件，SHA-256 `e4847a1b1e19b4c1d4cf991b21d418aa61834fde7148890a285795c3ce032cc9`）

---

## 任务卡进度

| ID | 任务 | 状态 | 结果摘要 |
| --- | --- | --- | --- |
| T01 | [T01-git-quotepath-and-rename.md](tasks/T01-git-quotepath-and-rename.md) | `completed` | `ReviewDiffCollector` 全量 `git` 调用加 `-c core.quotePath=false`，支持中文/空格/八进制补丁与 `100% rename` 解析，兜底 `InvalidPathException` |
| T02 | [T02-eval-tempdir-and-regression.md](tasks/T02-eval-tempdir-and-regression.md) | `completed` | `PrReviewEvalSuiteTest` 改用 `target/eval-pr-review/` 消除 Windows Logback 文件句柄锁冲突，新增 3 项路径回归测试 |

---

## 验收记录（AC1–AC4）

1. **Python 双套件布局与执行器测试**：**27 pass / 0 fail**。
2. **连续两轮离线 Maven 单测（8 类 99 项）**：
   - Round 1：**99 pass / 0 fail / 0 error / 0 skip**；
   - Round 2：**99 pass / 0 fail / 0 error / 0 skip**（彻底消除 `paicli.log` 删除冲突，覆盖真实当前工作区含中文未跟踪文件收集）。
3. **安全边界**：零真实模型调用、零 Docker 运行、零 C 盘写入。
