# Plan 001: 评测目录统一布局实施计划 (`001-evaluation-layout`)

- **关联规格**：[spec.md](spec.md)（`APPROVED`）
- **基线快照**：`D:\codextest\taoplan-eval-work\baseline-sdd-20261129`（`codex/evaluation-system@1abc686`，独立还原核对通过）
- **执行原则**：零新旧双轨残留、零 C 盘写入、零真实模型调用、零历史证据改写；删除旧目录前必须向用户显式确认。

---

## 1. 实施阶段与任务拆分

本计划拆分为 5 张顺序任务卡，位于 `specs/001-evaluation-layout/tasks/`：

| 任务卡 | 目标 | 核心产物 / 改动文件 | 审批/门禁 |
| --- | --- | --- | --- |
| [T01-suite-migration.md](tasks/T01-suite-migration.md) | 建立 `evaluation/suites/coding/` 并迁移 31 案例与两套夹具/判分器 | `evaluation/suites/coding/{cases,fixtures,graders}/`（排除 `target/`）及 31 个 JSON 内部路径更新 | 修改前确认基线快照覆盖；本步暂不删除旧目录 |
| [T02-java-path-contract.md](tasks/T02-java-path-contract.md) | 升级 `EvalCase` 套件白名单并联动 Java 源码与 9 个单测 | `EvalCase.java`、`PublicBenchmarkAgentMain.java`、9 个 `src/test/java/com/paicli/eval/*Test.java` | 补充正反路径单测（合法套件路径、旧路径拒绝、越权/非法 `<suite-id>` 拒绝） |
| [T03-runner-ci-and-layout-guard.md](tasks/T03-runner-ci-and-layout-guard.md) | 联动执行器/CI 清单并落地只读 Python 布局守护 | `run_offline_evaluation.ps1`、`.github/workflows/evaluation-deterministic.yml`、新增 `evaluation/runner/test_evaluation_layout.py` | 校验 30 案例清单、路径存在性、模板边界、禁止产物与禁止旧目录回流 |
| [T04-legacy-cleanup-and-docs.md](tasks/T04-legacy-cleanup-and-docs.md) | 移除旧顶层目录并同步现行文档路径口径 | 删除旧 `evaluation/{cases,fixtures,graders}/`；更新 `AGENTS.md`、`README.zh-CN.md`、`docs/evaluation-publication.md`、`docs/evaluation-public-benchmark-subset.md` 现行说明 | **强审批点**：删除旧目录前必须向用户显式列出清单并获批准 |
| [T05-offline-verification.md](tasks/T05-offline-verification.md) | 执行离线全量回归与 AC1–AC5 逐项验收 | 更新 `STATUS.md` 验收记录 | 全部离线单测与配置检查 0 失败、0 意外副作用 |

---

## 2. 关键技术设计

### 2.1 `EvalCase` 路径白名单升级（T02）
- 将原有硬编码前缀 `"evaluation/fixtures/"` / `"evaluation/graders/"` 升级为统一套件白名单校验：
  - `fixture` 必须匹配 `^evaluation/suites/[a-z0-9-]+/fixtures/.+`
  - 非内置 `grader` 必须匹配 `^evaluation/suites/[a-z0-9-]+/graders/.+\.java$`
- 继续 fail-closed 拦截空白、`/` 开头、`:`、路径段 `..` / `.` 及反斜杠绕过。
- `PublicBenchmarkAgentMain.FIXTURE` 同步改为 `"evaluation/suites/public-staging/fixtures/public-agent-workspace"`（仅用于 `workDir/staging-repository` 内临时 staging 路径，不与 `coding` 套件混用）。

### 2.2 `run_offline_evaluation.ps1` 与 CI 联动（T03）
- `.github/workflows/evaluation-deterministic.yml`：
  - 将 30 个冻结案例参数从 `evaluation/cases/<name>.json` 更新为 `evaluation/suites/coding/cases/<name>.json`。
  - 在 `Test the thin runner` 步骤接入 `evaluation.runner.test_evaluation_layout`。
- `evaluation/runner/run_offline_evaluation.ps1`：
  - 将提取 CI 案例清单的正则从 `evaluation/cases/[a-z0-9-]+\.json` 更新为 `evaluation/suites/coding/cases/[a-z0-9-]+\.json`。

### 2.3 Python 布局守护测试 `test_evaluation_layout.py`（T03）
只读验证 5 项不变式（运行于 `python -B`，零文件写入）：
1. 不存在旧顶层 `evaluation/cases`、`evaluation/fixtures`、`evaluation/graders` 目录；
2. `.github/workflows/evaluation-deterministic.yml` 中提取的 30 个案例与 `evaluation/suites/coding/cases/` 下非 `*-live.json` 文件集合完全相等；
3. `evaluation/suites/coding/cases/*.json`（含 `read-only-locate-live.json`）引用的每个 `fixture` 与非内置 `grader` 均符合 `evaluation/suites/coding/{fixtures,graders}/...` 且真实存在；
4. `evaluation/public/` 仅包含已声明的离线模板文件，不含 `.git`、源码包或缓存；
5. 通过 `git ls-files evaluation/` 核查仓库跟踪树下不存在 `target/`、`__pycache__/`、`*.pyc`、`.env` 等构建/缓存/凭据文件。

---

## 3. 风险、边界与回滚方案

| 风险 | 缓解措施 |
| --- | --- |
| 迁移时误带入 `evaluation/fixtures/mvp-java/target/` 编译残留 | T01 显式按源码白名单/排除 `target/` 复制，并在 T03/T05 核验无构建产物 |
| 某处隐藏的 `evaluation/cases/` 或 `evaluation/fixtures/` 引用遗漏 | T02/T03 后全局 `git grep` 复查 + 运行完整离线测试集 |
| 误删旧目录前未完整备份 | 已有独立还原通过的 `baseline-sdd-20261129` 快照；T04 删除前先完成 T01–T03 验证并向用户显式确认 |
| 历史报告对比口径混淆 | 明确记录于文档与 `STATUS.md`：不改写任何历史报告，新路径生成的新 schema 3.0 报告不与旧路径报告混比 |
| C 盘写入或越权操作 | 所有验证命令显式将 `TEMP`/`TMP`/`java.io.tmpdir` 与 Maven 本地仓库限定在 D 盘，使用 `python -B` |

---

## 4. 验收验证矩阵（T05）

计划执行以下离线、无密钥、无 Docker 验证（均在 D 盘执行）：
1. `python -B -m unittest evaluation.runner.test_run_trials evaluation.runner.test_compare_results evaluation.runner.test_evaluation_layout`
2. `./evaluation/runner/test_offline_configuration.ps1`
3. Maven 离线单测（显式清单，覆盖 `com.paicli.eval` 全部离线测试类，跳过需 Docker 的 `PublicBenchmarkDockerIsolationTest` / `PublicBenchmarkModelBridgeDockerTest`）：
   - 核对零失败、零错误、无新增跳过；
4. 全局 `git grep -E "evaluation/(cases|fixtures|graders)"` 复查，确认非历史段落零残留旧路径。
