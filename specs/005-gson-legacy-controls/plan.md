# Plan 005: `google__gson-2479` 独立三控制绑定实施计划 (`005-gson-legacy-controls`)

- **关联规格**：[spec.md](spec.md)（`APPROVED`）
- **阶段状态**：`COMPLETED`
- **前置基线**：`004-review-windows-hardening` 完成验收；已备份待改文件至 `D:\codextest\taoplan-eval-work\sdd-backups-20261130\005-gson-legacy-controls\`（SHA-256 `3897715f2056b858827de2b1e67ae8b533a09ca413da519d726cca926fc155b6`）

---

## 1. 任务卡拆分

| ID | 任务卡 | 核心改动 |
| --- | --- | --- |
| T01 | [T01-gson-control-gate-contract.md](tasks/T01-gson-control-gate-contract.md) | 离线收紧 `PublicBenchmarkTaskSpec.requireAgentControls` 对含 `public-task-preparation.json` 的 Gson 目录校验，补齐 `PublicBenchmarkTaskSpecTest` 单测并离线打包宿主 JAR |
| T02 | [T02-gson-docker-three-controls.md](tasks/T02-gson-docker-three-controls.md) | 在 `D:\codextest\taoplan-eval-work\stage1l-gson-controls-20261130\` 建立新任务副本，核验本地 Docker 与固定 verifier `sha256:9de316ef...`，串行跑三控制、独立核验 XML 与容器 `Running=false`、绑定 `public-task-preparation.json` 并同步文档 |

---

## 2. 涉及仓库内与外部路径清单

### 仓库内修改文件（修改前备份至 `sdd-backups-20261130\005-gson-legacy-controls\`）
- `src/main/java/com/paicli/eval/PublicBenchmarkTaskSpec.java`
- `src/test/java/com/paicli/eval/PublicBenchmarkTaskSpecTest.java`
- `AGENTS.md`、`ROADMAP.md`、`docs/evaluation-public-benchmark-subset.md`

### 仓库外新增目录（只增不改历史目录，需用户显式批准）
- `D:\codextest\taoplan-eval-work\sdd-backups-20261130\005-gson-legacy-controls\`
- `D:\codextest\taoplan-eval-work\stage1l-gson-controls-20261130\`
