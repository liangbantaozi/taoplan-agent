# Spec 004: `/review` Windows 路径加固与审查套件句柄隔离 (`004-review-windows-hardening`)

- **状态**：`APPROVED（用户批准并完成验收，2026-11-30）`
- **前置完成**：[002-pr-review](../002-pr-review/STATUS.md)（`COMPLETED`）、[003-review-evaluation](../003-review-evaluation/STATUS.md)（`COMPLETED`）
- **问题来源**：`d7d9ef9` 提交后阶段二 `/review` 离线专项验收复核实测与代码走查发现

---

## 1. 背景与缺陷根因

在阶段二对已入库的 `/review`（`002-pr-review`）与 `pr-review` 评测套件（`003-review-evaluation`）做真实工作区与 Windows 实测复核时，定位到以下三项平台边界问题：

1. **[High] Git 默认 `core.quotePath=true` 导致中文/非 ASCII 路径在 Windows 下触发未捕获 `InvalidPathException`**：
   - `ReviewDiffCollector` 执行 `git diff` 与 `git ls-files --others --exclude-standard` 时未显式传入 `-c core.quotePath=false`。
   - 当仓库存在中文或非 ASCII 文件名（例如工作区存在中文 `.md` 未跟踪文件或变更文件）时，Git 输出带首尾双引号与八进制转义的路径（如 `"TaoPlanAgent\344\270\216...md"`）。
   - `collectUntrackedFiles` 调用 `PathGuard.resolveSafe(rel)` 时，`Paths.get(input)` 在 Windows 上对首字符 `"` 直接抛出 `java.nio.file.InvalidPathException`（`RuntimeException` 子类，非 `PolicyException`），导致 `/review` 直接崩溃中断。
2. **[Medium] `PrReviewEvalSuiteTest` 使用 JUnit `@TempDir` 与进程内 Logback 文件句柄锁冲突**：
   - 同一测试 JVM 内首次执行 `EvalTrialRunner.run(...)` 时，SLF4J/Logback 会按当时 `user.home` 初始化全局日志文件 `<trialRoot>/home/.paicli/logs/paicli.log` 并持有句柄直至 JVM 退出。
   - `PrReviewEvalSuiteTest` 使用默认 `CleanupMode.ALWAYS` 的 `@TempDir`，在测试方法返回时立即递归删除临时目录，Windows 因文件句柄仍被当前测试 JVM 持有而抛出 `java.nio.file.FileSystemException: 另一个程序正在使用此文件`，造成 96 项业务断言全过但构建误报 Error。
3. **[Low] `ReviewDiffCollector.extractPathFromSection` 对 Git 100% 重命名（`rename to`）与含空格路径解析不足**：
   - 当提交包含无内容差异的 100% 重命名（无 `--- a/` / `+++ b/` 行，仅有 `rename from ...` / `rename to ...`）时，原回退逻辑使用 `line.split("\\s+")` 切分 `diff --git` 头，遇到含空格路径会截断且未优先读取 `rename to `。

---

## 2. 目标与非目标

### Goals

- **G1 — Git 原始 UTF-8 路径无转义读取与异常兜底**：
  - `ReviewDiffCollector` 所有只读 `git` 调用统一前置 `-c core.quotePath=false`；`git ls-files` 支持稳定解析含中文、空格的相对路径。
  - `collectUntrackedFiles` 与 `ReviewOptions.validatePatchPath` 同时捕获 `PolicyException | InvalidPathException`，非法路径安全记入 `skippedPaths` 或转为清晰的 `IllegalArgumentException`，绝不向顶层泄漏未处理运行时异常。
- **G2 — 纯重命名与含空格 Diff Section 路径精确提取**：
  - `extractPathFromSection` 在无 `+++ b/` 时优先解析 `rename to <path>`（及删除场景的 `--- a/` / `rename from <path>`），兼容双引号包裹与含空格路径。
- **G3 — Windows 评测单测目录与既有 `eval` 套件对齐**：
  - `PrReviewEvalSuiteTest` 移除 `@TempDir` 方法级即时删除，对齐 `Stage3bSafetyGraderTest` / `FixtureGraderTest` 改为在 `target/eval-pr-review/<case>-<uuid>` 下创建隔离目录，彻底消除 Windows Logback 句柄占用误报。
- **G4 — 真实场景回归覆盖**：
  - 在 `ReviewDiffCollectorTest` 补充中文未跟踪文件、中文已跟踪文件 diff、100% `git mv` 重命名及真实多提交区间 diff 收集单测。

### Non-Goals

- 不改变 `/review` 命令语法、`PR_REVIEWER` 权限矩阵或 `ReviewReport` JSON 契约。
- 不修改冻结的 `evaluation/suites/{coding,pr-review}` 案例或判分器。
- 不触发任何真实模型（live）调用或 Docker 运行。

---

## 3. 验收标准（Acceptance Criteria）

- **AC1**：含中文文件名（未跟踪 + 已跟踪修改）与 `git mv` 纯重命名的临时 Git 仓库下，`ReviewDiffCollector.collect(...)` 零异常返回完整 UTF-8 文件名与 diff 内容。
- **AC2**：在当前真实仓库（含根部中文未跟踪 `.md` 文件及 `HEAD~3...HEAD` 62 项重命名提交）上调用 `ReviewDiffCollector`（工作区模式与 `BASE_REF` 模式）均稳定成功，零 `InvalidPathException`。
- **AC3**：离线连续运行 `PrReviewEvalSuiteTest` 与 `com.paicli.review.*Test`（≥ 2 次）均 **100% PASS、0 Error**，无 Windows `paicli.log` 删除冲突。
- **AC4**：修改前完成待改文件原始字节备份并记录 SHA-256；Python 双套件布局守护（27 项）保持全绿，零 C 盘写入。
