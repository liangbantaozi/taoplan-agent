# Spec 001: 评测目录布局与扩展边界规范 (`001-evaluation-layout`)

- **状态**：`APPROVED（已批准，2026-11-30）`
- **基线快照**：`D:\codextest\taoplan-eval-work\baseline-sdd-20261129`（`codex/evaluation-system@1abc686`，独立还原核对通过；前态标记为 `unverified_pre_state`）
- **后续依赖**：本规格获批并完成后，按顺序推进 `002-pr-review` 与 `003-review-evaluation`

---

## 1. 背景与设计原则

TaoPlanAgent 的离线评测平台首版已交付，当前自有评测资产分散在 `evaluation/cases/`、`evaluation/fixtures/`、`evaluation/graders/` 三个顶层目录中，公共基准模板在 `evaluation/public/`，编排脚本在 `evaluation/runner/`。

随着后续 `003-review-evaluation`（PR Review 评测套件）的引入，本规格确立一项核心工程原则：

> **单一结构来源（Single Source of Truth）**：同一类评测资产不得按“老版本 / 新版本”拆成两套并存的目录结构。所有自有领域评测套件统一收口到 `evaluation/suites/<suite-id>/`，旧的顶层 `evaluation/{cases,fixtures,graders}/` 同步迁干净，不留新旧双轨。

### 当前现状与受影响引用盘点

1. **待统一迁移的自有评测资产**：
   - `evaluation/cases/`（30 个冻结 mock 案例 + 1 个 `read-only-locate-live.json`）
   - `evaluation/fixtures/{tiny-java,mvp-java}/`（注意当前 `mvp-java/` 下存在本地构建残留 `target/`，迁移时绝不带入编译产物）
   - `evaluation/graders/{tiny-java,mvp-java}/`
2. **需要同步更新路径引用的受控文件**：
   - 31 个案例 JSON 内部的 `fixture` 与 `grader` 相对路径字段
   - `src/main/java/com/paicli/eval/EvalCase.java`（相对路径前缀白名单校验）
   - `src/main/java/com/paicli/eval/PublicBenchmarkAgentMain.java`（`FIXTURE` 常量，需与 `EvalCase` 白名单保持一致）
   - `src/test/java/com/paicli/eval/` 下 9 个引用自有案例/夹具/判分器路径的单元测试类（`EvalDatasetTest`、`EvalLiveMainProcessTest`、`EvalMainProcessTest`、`EvalThreeModeIsolationTest`、`EvalTrialRunnerTest`、`FixtureGraderTest`、`ReactTrialRunnerTest`、`Stage3bFixtureGraderTest`、`Stage3bSafetyGraderTest`）
   - `evaluation/runner/run_offline_evaluation.ps1`（从 CI 工作流解析 30 案例清单的正则）
   - `.github/workflows/evaluation-deterministic.yml`（30 案例显式清单 + 布局守护测试接入）
   - 文档引用：`AGENTS.md`、`README.zh-CN.md`、`docs/evaluation-publication.md`、`docs/evaluation-public-benchmark-subset.md`（历史快照段落保留当时语境，仅更新现行路径口径）
3. **保持职责独立、不迁入 `suites/` 的资产**：
   - `evaluation/public/`：公共 SWE 基准离线 Dockerfile 模板（属于外部公共基准，不是自有套件）
   - `evaluation/runner/`：统一薄执行器、schema 3.0 对比器、Windows 离线入口与 Python 测试

---

## 2. 目标（Goals）与非目标（Non-Goals）

### Goals

- **G1 — 统一 `evaluation/suites/` 拓扑，消除新旧双轨**：将既有自有编码评测整体迁入 `evaluation/suites/coding/`，移除旧的顶层 `evaluation/{cases,fixtures,graders}/` 目录，做到一套目录规范覆盖全部自有评测领域。
- **G2 — 预留对称扩展槽位**：明确 `evaluation/suites/<suite-id>/` 契约，为后续 `003-review-evaluation` 预留 `evaluation/suites/pr-review/`，与 `evaluation/suites/coding/` 结构完全对称且相互隔离。
- **G3 — 保持既有离线验收矩阵全部通过**：迁移后既有 30 案例三模式 mock 矩阵（90 记录 = 71 PASS + 19 N/A）、全部 Java 评测单测、Python runner 单测与 Windows 离线配置检查全部通过。
- **G4 — 三层存储与公开/私有边界清晰化**：明确区分「仓库受控源码」「仓库内 D 盘临时目录」「工作区外 D 盘证据/缓存/快照」，清理/杜绝 `evaluation/` 树下 `target/`、`__pycache__/` 等产物污染。
- **G5 — 离线只读布局守护（Python 单元测试）**：在 `evaluation/runner/` 下新增只读布局校验测试（`test_evaluation_layout.py`），接入 `.github/workflows/evaluation-deterministic.yml`，持续防止新旧双轨回流、路径失效或构建/私密文件误入库。

### Non-Goals

- **不修改**既有 30 个案例的评测语义、提示词、fixture 业务代码、grader 判分逻辑、schema 3.0 报告格式或公共基准五任务控制绑定。
- **不改写**既有历史报告或历史本地证据（`D:\codextest\taoplan-eval-work\...`）；路径统一后新生成的 schema 3.0 报告将自然携带新路径身份，不伪造与旧路径历史报告的可比性。
- **不实现** PR Review 功能（归 `002-pr-review`）或 PR Review 评测案例/判分器（归 `003-review-evaluation`）。
- **不执行**真实模型（live）调用、不重建 Docker 镜像、不改动 `PublicBenchmarkMain` 既有的本地 `.env` 路径边界、不自动执行 `git commit` / `git push`。

---

## 3. 规范化目录布局（Canonical Layout）

### 3.1 仓库内受控资产

```text
TaoPlanAgent/
├── specs/                                      # SDD 规格与治理文档（按编号顺序推进）
│   └── <NNN>-<slug>/
│       ├── spec.md                             # 规格说明（审批前仅存在此文件）
│       ├── plan.md                             # 规格获批后编写
│       ├── STATUS.md                           # 规格获批后编写
│       └── tasks/                              # 规格获批后拆分的任务卡
├── evaluation/
│   ├── suites/                                 # [统一套件区] 所有自有领域评测套件的唯一存放位置
│   │   ├── coding/                             # 既有自有编码/安全/稳健性评测套件（由旧顶层目录迁入）
│   │   │   ├── cases/                          # 30 个冻结 mock 案例 + read-only-locate-live.json
│   │   │   ├── fixtures/                       # tiny-java/, mvp-java/（禁止含 target/）
│   │   │   └── graders/                        # tiny-java/, mvp-java/（与 Agent 工作区严格隔离）
│   │   └── <future-suite-id>/                  # 扩展约定（如 003-review-evaluation -> pr-review/）
│   │       ├── cases/                          # 套件案例定义
│   │       ├── fixtures/                       # 套件输入夹具
│   │       └── graders/                        # 套件独立判分器
│   ├── public/                                 # [公共基准模板区] 离线 Dockerfile 模板（不含上游源码/镜像/缓存）
│   └── runner/                                 # [统一执行器] run_trials.py, compare_results.py, run_offline_evaluation.ps1 及单测
├── src/main/java/com/paicli/eval/              # 评测核心契约、预算、工具策略、执行器与公共适配器
├── src/test/java/com/paicli/eval/              # 评测单元测试与显式 opt-in Docker 测试
├── .github/workflows/
│   └── evaluation-deterministic.yml            # 无密钥确定性 CI（显式 30 案例清单 + 布局守护）
└── docs/
    ├── evaluation-publication.md               # 公开范围与边界声明
    ├── evaluation-delivery-status.md           # 首版交付状态与当前真实闭环口径
    ├── evaluation-offline-quickstart.md        # 离线统一入口与报告对比手册
    └── evaluation-public-benchmark-subset.md   # 公共基准契约、控制与历史审计记录
```

> **禁止回流规则**：本规格实施完成后，仓库内不再存在旧的 `evaluation/cases/`、`evaluation/fixtures/`、`evaluation/graders/` 顶层目录；任何新增自有评测套件必须落位在 `evaluation/suites/<suite-id>/` 下。

### 3.2 非入库运行时与本地私有分层

| 存储层 | 路径约定 | 允许内容 | 约束 |
| --- | --- | --- | --- |
| 仓库内临时输出 | `tmp/evaluation/`、`tmp/evaluation-ci/` | 本地离线运行输出、CI 临时运行目录 | 位于 D 盘工作区内，被 `.gitignore` 忽略；不入库、不作为发布输入 |
| 工作区外 D 盘证据根 | `D:\codextest\taoplan-eval-work\` | 历史验收证据、Maven 离线缓存、公共任务准备目录、基线快照（如 `baseline-sdd-20261129`） | 任何新建或修改必须先说明路径/用途/范围并获用户批准；绝不覆写历史证据与快照 |
| C 盘与个人凭据 | `.env`、`C:\*` | 个人 API Key / 系统目录 | 禁止在 C 盘主动生成临时文件、缓存或构建输出；禁止将 `.env` 或密钥写入代码、日志或提交 |

---

## 4. 关键契约与不变式（Invariants）

1. **I1 — 单一结构来源不变式**：
   - 自有评测套件统一位于 `evaluation/suites/<suite-id>/`；旧顶层 `evaluation/{cases,fixtures,graders}/` 不得与新结构并存。
   - 新增套件（如 `evaluation/suites/pr-review/`）与 `evaluation/suites/coding/` 相互隔离，不得被既有 30 案例 CI 清单隐式扫描。
2. **I2 — 路径白名单与判分隔离不变式**：
   - `EvalCase` 的路径前缀校验更新为支持 `evaluation/suites/<suite-id>/fixtures/` 与 `evaluation/suites/<suite-id>/graders/`（对 `<suite-id>` 做严格字符白名单校验，如 `[a-z0-9-]+`），同时继续 fail-closed 拦截 `..`、绝对路径和符号链接逃逸。
   - 公开 grader 用于源码审查，绝不授权挂载进 Agent 可写工作区或上传至模型供应商。
3. **I3 — 30 案例验收语义不变式**：
   - `.github/workflows/evaluation-deterministic.yml` 与 `run_offline_evaluation.ps1` 的显式 30 案例清单（排除 `*-live.json`）更新为 `evaluation/suites/coding/cases/<name>.json`，三模式 mock 矩阵结果保持 90 记录 = 71 PASS + 19 N/A。
4. **I4 — Windows D 盘与零 C 盘写入不变式**：
   - 所有离线执行器、测试和布局校验均遵守 D 盘路径约束，拒绝 C 盘路径与 symlink/junction 祖先；运行 Python 校验时禁用字节码写入（`-B` / `PYTHONDONTWRITEBYTECODE=1`）。
5. **I5 — 备份、删除审批与协作不变式**：
   - 严格沿用 `AGENTS.md` 规则：修改前保留可恢复前态（基线快照 `baseline-sdd-20261129` 已就绪，必要时按阶段追加文件级备份）；**删除旧的顶层 `evaluation/{cases,fixtures,graders}/` 目录及任何文件前，必须在执行阶段向用户显式确认**；未获授权不提交、不推送、不运行付费 live。

---

## 5. 验收标准（Acceptance Criteria）

本规格实施完成并交付时，须满足以下全部可核验标准：

- **AC1（单一结构落地，无新旧并存）**：
  - `evaluation/suites/coding/{cases,fixtures,graders}/` 包含全部既有 31 个案例文件与两套夹具/判分器（不含 `target/` 等编译产物）；
  - 旧顶层 `evaluation/{cases,fixtures,graders}/` 已在用户显式确认后移除，仓库内无失效的旧路径代码或 CI 引用。
- **AC2（Python 布局守护测试通过）**：
  - 新增 `evaluation/runner/test_evaluation_layout.py` 并接入 `.github/workflows/evaluation-deterministic.yml`，离线只读校验：
    1. 不存在旧顶层 `evaluation/{cases,fixtures,graders}/`；
    2. `evaluation/suites/coding/cases/` 与 CI 显式 30 案例清单一一对应，且排除 `*-live.json`；
    3. 每个案例引用的 `fixture` / `grader` 均真实存在且符合白名单路径规范；
    4. `evaluation/public/` 仅含预期模板文件；
    5. `evaluation/` 下不存在被 Git 跟踪的 `target/`、`__pycache__/`、`*.pyc`、`.env` 等构建/缓存/密钥文件。
- **AC3（既有离线回归全通过）**：
  - `python -B -m unittest evaluation.runner.test_run_trials evaluation.runner.test_compare_results evaluation.runner.test_evaluation_layout` 全部通过；
  - `./evaluation/runner/test_offline_configuration.ps1` 通过；
  - `com.paicli.eval` 离线单元测试（含 9 个路径联动测试与 `EvalCase` 白名单正反测试）全部通过，零新增失败或错误。
- **AC4（扩展槽位就绪）**：
  - `evaluation/suites/<suite-id>/` 规范与 `EvalCase` 套件前缀校验已就绪，后续 `003-review-evaluation` 可直接落位至 `evaluation/suites/pr-review/`。
- **AC5（副作用边界满足）**：
  - 全程零真实模型调用、零 Docker 容器/镜像新增、零 C 盘写入、零历史证据或基线快照改写。

---

## 6. 已确认决策记录

- **目录统一方式**：采用 **方案 A** — 统一收口到 `evaluation/suites/`（既有自有编码评测迁入 `evaluation/suites/coding/`，未来 PR Review 评测落位 `evaluation/suites/pr-review/`，不保留旧顶层双轨目录）。
- **布局守护测试语言**：维持 **Python 只读单元测试**（`evaluation/runner/test_evaluation_layout.py`），与既有 `evaluation/runner/test_*.py` 及 CI Python 测试步骤对齐。
