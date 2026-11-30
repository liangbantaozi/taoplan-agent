# Status 001: `001-evaluation-layout`

- **当前阶段**：`COMPLETED（主控独立复核验收通过，2026-11-30）`
- **规格状态**：[spec.md](spec.md) — `APPROVED`
- **计划状态**：[plan.md](plan.md) — `COMPLETED`
- **基线快照**：`D:\codextest\taoplan-eval-work\baseline-sdd-20261129`（前后哈希零漂移）
- **阶段备份**：`D:\codextest\taoplan-eval-work\sdd-backups-20261130\001-evaluation-layout\backup-manifest.json`（83 文件，SHA-256 `1fc10dcee043ff047ac1cb90c9d8808db39fd4e1f15d858c1797bb75f683e6cb`，`unverified_pre_state`）

---

## 任务卡进度

| ID | 任务 | 状态 | 结果摘要 |
| --- | --- | --- | --- |
| T01 | [T01-suite-migration.md](tasks/T01-suite-migration.md) | `completed` | 31 案例与 `{tiny-java,mvp-java}` 夹具/判分器迁入 `evaluation/suites/coding/`，无 `target/` |
| T02 | [T02-java-path-contract.md](tasks/T02-java-path-contract.md) | `completed` | `EvalCase` 升级套件白名单正则，联动 `PublicBenchmarkAgentMain` 与 9 个单测 |
| T03 | [T03-runner-ci-and-layout-guard.md](tasks/T03-runner-ci-and-layout-guard.md) | `completed` | 更新 PS1/CI 清单，落地只读 `test_evaluation_layout.py`（5 项布局断言） |
| T04 | [T04-legacy-cleanup-and-docs.md](tasks/T04-legacy-cleanup-and-docs.md) | `completed` | 按预授权移除旧顶层 `evaluation/{cases,fixtures,graders}`，同步 4 份现行文档路径 |
| T05 | [T05-offline-verification.md](tasks/T05-offline-verification.md) | `completed` | 离线全矩阵与单测全部通过，主控独立复核无误 |

---

## 验收与主控独立复核记录（AC1–AC5）

1. **Python 执行器与布局守护测试**：`python -B -m unittest evaluation.runner.test_run_trials evaluation.runner.test_compare_results evaluation.runner.test_evaluation_layout` → **24 pass / 0 fail**（主控独立重跑确认）。
2. **离线配置检查**：`./evaluation/runner/test_offline_configuration.ps1` → **PASS**。
3. **Java 评测与编排单测（18 类，离线 `-o`）**：**93 pass / 0 skip / 0 fail / 0 error**。
4. **公共基准离线回归（16 类，离线 `-o`）**：**187 pass / 8 default-skip / 0 fail / 0 error**。
5. **冻结 30 案例三模式 mock 矩阵**：`D:\codextest\taoplan-eval-work\tmp\sdd-001\matrix\process-summary-1795972862.json` → **90 记录 = 71 pass（react 23, plan 22, team 26）+ 19 N/A / 0 fail**，`successRate = 1.0`。
6. **历史报告可比性说明**：路径统一至 `evaluation/suites/coding/` 后，新生成的 schema 3.0 报告携带新路径身份，不改写历史报告，不伪造新旧路径报告的跨布局可比性。
7. **安全边界**：零真实模型调用、零 Docker 容器/镜像变更、零 C 盘写入、历史证据与 `baseline-sdd-20261129` 哈希零变化。
