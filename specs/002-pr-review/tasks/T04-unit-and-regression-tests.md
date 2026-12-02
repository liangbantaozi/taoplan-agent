# T04: 单元测试与离线回归验证

- **所属规格**：[../spec.md](../spec.md)（AC1–AC5）

## 执行步骤
1. 编写 `src/test/java/com/paicli/review/` 下的完整离线测试（临时目录均使用 JUnit `@TempDir` 且运行期 `java.io.tmpdir` 指向 D 盘）：
   - `ReviewOptionsTest`：4 种模式、关注点文本、未知选项、恶意 `-ref`、路径逃逸 `--patch`；
   - `ReviewDiffCollectorTest`：在 `@TempDir` 初始化本地 Git 仓库，测试工作区变更、`--staged`、`--base`、`.env` 过滤、空 diff、64 KiB 截断与 `--patch` 读取；
   - `ReviewReportParserTest`：标准 JSON、Markdown 围栏 JSON、严重度排序、`CRITICAL`/`HIGH` 强制升级 `REQUEST_CHANGES`、残缺文本优雅降级；
   - `PrReviewRunnerTest`：使用内存 `LlmClient` 测试桩验证：① 空 diff 0 次 LLM 调用；② 截断 diff 触发 `read_file` 补读后产出精确报告；③ 模型尝试调用 `write_file` / `execute_command` / `web_search` 被 `PR_REVIEWER` 策略层拒绝且工作区零改动。
2. 补充 CLI 与权限联动测试（`CliCommandParserTest`、`PaiCliCompleterTest`、权限策略测试）。
3. 运行 D 盘离线验证命令（Java 17 + `mvn -o`）：
   - 新增测试与 CLI/Policy/Agent 回归测试；
   - `001` 的 Python 布局守护与 Java `eval` 测试回归；
   - `mvn -o -B -DskipTests package` 确认整包构建成功。

## 完成标准
- 所有新增与既有离线测试 0 失败、0 错误，零 C 盘写入，零真实模型调用。
