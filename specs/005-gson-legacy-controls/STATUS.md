# Status 005: `005-gson-legacy-controls`

- **当前阶段**：`COMPLETED（离线门禁收紧、Docker 三控制与独立 XML/容器审计全部通过，2026-11-30）`
- **规格状态**：[spec.md](spec.md) — `APPROVED`
- **计划状态**：[plan.md](plan.md) — `COMPLETED`
- **阶段备份**：`D:\codextest\taoplan-eval-work\sdd-backups-20261130\005-gson-legacy-controls\backup-manifest.json`（5 文件，SHA-256 `3897715f2056b858827de2b1e67ae8b533a09ca413da519d726cca926fc155b6`）
- **控制证据根**：`D:\codextest\taoplan-eval-work\stage1l-gson-controls-20261130\`

---

## 任务卡进度

| ID | 任务 | 状态 | 结果摘要 |
| --- | --- | --- | --- |
| T01 | [T01-gson-control-gate-contract.md](tasks/T01-gson-control-gate-contract.md) | `completed` | `PublicBenchmarkTaskSpec.requireAgentControls` 仅对 `"legacy-pilot-selectors"` 保留旧回退，显式 `public-task-preparation.json` 副本未绑定时严格 fail-closed；16 类公共基准回归共 196 项，188 通过、8 跳过（6 个默认 Docker 用例、2 个 Windows 符号链接权限用例）、0 失败或错误；宿主 JAR SHA-256 `e0d817aab6581f0f2f054ceb60fcc20ece88079ce270ab614756bdbcff0b30ea` |
| T02 | [T02-gson-docker-three-controls.md](tasks/T02-gson-docker-three-controls.md) | `completed` | 新任务副本绑定 spec 指纹 `3e2db14685573dd36ad6538fdb5900c52fa2cce7397a222469afaabb2439beda` 与固定 verifier `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815`；三控制均 `completed / pass`；生产门禁放行 |

---

## 验收与独立审计摘要（AC1–AC3）

1. **三控制运行结果与独立 XML 方法身份解码**（审计文件：`independent-control-audit.json`，SHA-256 `d0468821433958350215162c8a6bdc0041a0e9a2f05b941bda73d480338fa39b`）：
   - `baseline`（`google__gson-2479-baseline-20261130-115212-610`）：`completed / pass`，3 个方法精确执行（`testModificationAfterCreate` 通过，2 个 F2P 用例按预期失败），容器 `taoplan-public-verifier-dd91d690b4c140b693a3a06a3950514f`（`Running=false`，`network=none`）。
   - `gold`（`google__gson-2479-gold-20261130-115332-810`）：`completed / pass`，3/3 方法通过，容器 `taoplan-public-verifier-f59de8e551e54e439df480dc602f9110`（`Running=false`，`network=none`）。
   - `mock-candidate`（`google__gson-2479-mock-candidate-20261130-115554-852`）：初始全量 `gold.patch` 因含 `UserGuide.md` 在容器启动前被源码范围门禁正确拒绝（0 容器产生，记录保留）；按 Druid 同口径使用 Java-only 子集 `candidate-java-only.patch`（`GsonBuilder.java`，SHA-256 `986950ea4eb46762b7716f90314c255b4005398db55d3cb3b775aabd7d303e3c`）执行，`completed / pass`，3/3 方法通过，容器 `taoplan-public-verifier-d609a1b7513b469eabbaf6a2d3904476`（`Running=false`，`network=none`）。
2. **门禁与边界确认**：
   - 未绑定前 `CheckGate` 拒绝，绑定后 `BOUND_ACCEPTED=true`；
   - 零真实模型调用、零镜像拉取/重建、零容器/文件删除、零 C 盘写入；历史 `pilot\google__gson-2479-archive-fallback` 与 `baseline-sdd-20261129` 哈希零变化。
