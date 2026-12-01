# Spec 005: `google__gson-2479` 契约门禁收紧与独立三控制绑定补齐 (`005-gson-legacy-controls`)

- **状态**：`APPROVED（用户批准并完成验收，2026-11-30）`
- **前置依赖**：[004-review-windows-hardening](../004-review-windows-hardening/STATUS.md)
- **问题来源**：`AGENTS.md` 与 `docs/evaluation-public-benchmark-subset.md` 阶段十核对登记待办（“Gson legacy 缺独立 baseline / 三控制绑定”）

---

## 1. 背景与目标

在阶段十（2026-10-07）五任务核对矩阵中，JavaParser-4538、Lombok-3422、RxJava-7597、Druid-13704 均已完成 `public-task-preparation.json` 源码范围审查、`tests.json` 哈希固定，以及绑定 `taskSpecFingerprint` 与固定 verifier `sha256:<64hex>` 的独立 `baseline` / `gold` / `mock-candidate` 三控制验收；唯独最早期的 `google__gson-2479` 仍停留在 1A–1J 之前的 legacy fallback 状态：

1. **代码门禁缺口**：`PublicBenchmarkTaskSpec.requireAgentControls(String imageId)` 当前判断为 `if (identity.equals(CATALOG.get(0)) && baselineResult == null && goldResult == null && candidateControlResult == null) return;`。这导致即使为 Gson 创建了带 `public-task-preparation.json` 的新任务目录，若三项控制路径填空字符串 `""`（解析为 `null`），`requireAgentControls` 仍会按 legacy 静默放行，未能像其余四任务一样 fail-closed 拦截未绑定控制的准备目录。
2. **控制证据缺口**：历史 Gson pilot 目录（`D:\codextest\taoplan-eval-work\pilot\google__gson-2479-archive-fallback`）缺少 `public-task-preparation.json`、缺少独立 `baseline` 控制运行，且历史 `gold`/`candidate` 控制早于 1J 固定镜像身份（verifier `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815`）与 JUnit XML 方法身份判分器。

### Goals

- **G1 — 收紧 `PublicBenchmarkTaskSpec` 对已准备 Gson 副本的控制门禁（兼容旧 pilot 测试）**：
  - 仅无 `public-task-preparation.json` 的 `PublicBenchmarkTaskSpec.pilot()`（`testsSha256 = "legacy-pilot-selectors"`）保留既有 legacy 回退行为，不破坏既有离线回归测试与历史目录。
  - 任何包含 `public-task-preparation.json` 的 `google__gson-2479` 任务目录（`!"legacy-pilot-selectors".equals(testsSha256)`）在调用 `requireAgentControls(imageId)` 时，必须与其余四任务完全一致地强制校验 `baseline` / `gold` / `mock-candidate` 三份结果 JSON 的状态、`taskSpecFingerprint` 与 `imageId`（空路径立即 fail-closed 抛异常）。
- **G2 — 在新外部 D 盘目录建立独立 Gson 任务副本并完成离线 Docker 三控制绑定（不触碰历史 pilot 目录）**：
  - 在新目录 `D:\codextest\taoplan-eval-work\stage1l-gson-controls-20261130\` 下原样复制 `pilot\google__gson-2479-archive-fallback` 的固定输入文件（`task.yaml`、`tests.json`、`test.patch`、`gold.patch`、`problem_statement.md`），编写 `public-task-preparation.json`（固定 `productionRoots: ["gson/src/main/java/"]`、`smokeSource` 与 `testsSha256`）及独立复制的 `candidate-control/candidate.patch`。
  - 复用本机已存在且经 `docker image inspect` 核对的固定 verifier 镜像 `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815`（`--pull=never`、`--network none`、零真实模型调用），使用最新宿主 JAR 串行执行 `baseline`、`gold`、`mock-candidate` 三控制。
  - 独立核验三份新鲜 Surefire XML 的 3 个精确方法身份（`baseline`: 1 通过 + 2 预期 F2P 失败 → control `PASS`；`gold` 与 `mock-candidate`: 3/3 通过 → control `PASS`），确认全部 3 个新容器 `Running=false` 保留后，将三项结果路径回填绑定至新副本 `public-task-preparation.json` 并通过生产 `requireAgentControls` 校验。
- **G3 — 同步更新阶段文档记录**：
  - 在 `AGENTS.md`、`ROADMAP.md` 与 `docs/evaluation-public-benchmark-subset.md` 如实登记 Gson 新任务副本三控制绑定结果与边界（仍保持 `scoreEligible=false`、非官方来源认证、不改写历史 pilot 目录与历史结果）。

### Non-Goals

- 不修改或删除历史 `pilot\google__gson-2479-archive-fallback` 目录及任何历史 `stage*` 证据。
- 不拉取新镜像、不联网下载依赖、不重建历史 Agent 镜像、不重跑三模式 Agent mock、不触发任何付费 live 调用。
- 不删除任何新建或历史 Docker 容器（全部确认 `Running=false` 后审计保留）。

---

## 2. 外部目录、引擎与预算边界（需用户显式批准）

| 项目 | 设定值 |
| --- | --- |
| 新增代码备份目录 | `D:\codextest\taoplan-eval-work\sdd-backups-20261130\005-gson-legacy-controls\` |
| 新增控制工作与证据目录 | `D:\codextest\taoplan-eval-work\stage1l-gson-controls-20261130\` |
| Verifier 镜像固定身份 | `taoplan-eval/sweb-gson-2479:pilot-offline` → `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815`（`--pull=never`） |
| 真实模型（Provider）调用预算 | `0`（纯模型无关离线控制） |
| 新增容器上限与处置 | `3` 个（`baseline`、`gold`、`mock-candidate` 各 1 个），单次超时 `300s`，结束后独立核验 `Running=false` 并保留 |
| 暂估执行耗时与 D 盘空间上限 | 约 `180–420s`；暂估写入 `< 500 MiB`（复用既有 15 GiB 告警阈值） |

---

## 3. 验收标准（Acceptance Criteria）

- **AC1（离线契约单测通过）**：`PublicBenchmarkTaskSpecTest` 新增用例验证：无 `public-task-preparation.json` 的 legacy Gson pilot 保持兼容，而带未绑定 `public-task-preparation.json` 的 Gson 目录调用 `requireAgentControls` 必抛异常拦截；公共基准离线单测 100% 通过。
- **AC2（三控制运行与 XML 独立核验通过）**：新目录串行完成 `baseline` / `gold` / `mock-candidate` 三控制，均为 `completed` / `pass`；独立解析容器导出日志/XML 确认 3 个方法级选择器无漏测/零测/重复/skip。
- **AC3（生产门禁绑定与容器静止确认）**：绑定后的 `stage1l-gson-controls-20261130/task/public-task-preparation.json` 通过生产 `PublicBenchmarkTaskSpec.load(...).requireAgentControls(imageId)` 校验；3 个新容器全部 `Running=false` 保留；历史 pilot 与 `stage*` 文件哈希零变化。
