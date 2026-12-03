# T01: Git `quotePath=false`、重命名路径解析与异常边界加固

## 步骤
1. 将 `ReviewDiffCollector.java` 与 `ReviewOptions.java` 原始字节备份至已批准的 `004-review-windows-hardening` 备份目录并记录 SHA-256。
2. 在 `ReviewDiffCollector` 的所有 `git` 命令参数列表中统一加入 `-c`, `core.quotePath=false`。
3. 在 `extractPathFromSection` 中优先识别 `+++ b/`、`rename to `、`--- a/`、`rename from `，兼容含空格与引号路径。
4. 在 `collectUntrackedFiles` 与 `ReviewOptions.validatePatchPath` 中捕获 `InvalidPathException` 并分别归入 `skippedPaths` 或 `IllegalArgumentException`。
