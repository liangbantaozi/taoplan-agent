# T02: `PrReviewEvalSuiteTest` 句柄隔离与 Windows 回归测试

## 步骤
1. 将 `PrReviewEvalSuiteTest.java` 与 `ReviewDiffCollectorTest.java` 原始字节备份至 `004-review-windows-hardening` 备份目录并记录 SHA-256。
2. 将 `PrReviewEvalSuiteTest` 的 `@TempDir Path tempDir` 替换为 `ROOT.resolve("target/eval-pr-review/" + name + "-" + UUID.randomUUID())`，消除 Windows 下 Logback `paicli.log` 句柄未释放导致的删除异常。
3. 在 `ReviewDiffCollectorTest` 新增中文未跟踪文件、中文修改文件、100% `git mv` 重命名以及当前仓库真实 `BASE_REF` 收集测试。
4. 在 D 盘离线模式下连续运行 2 轮 Maven 单测与 Python 布局守护测试并更新 `STATUS.md`。
