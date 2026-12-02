# T02: 安全 Diff 收集器与结构化 `ReviewReport` 核心模型

- **所属规格**：[../spec.md](../spec.md)（G1、G2、G4、AC1、AC3）

## 执行步骤
1. 实现 `ReviewOptions`：
   - 支持空参数（`WORKING_TREE`）、`--staged`、`--base <ref>`、`<base>...<head>` 简写、`--patch <relative-path>` 及尾随自然语言关注点 `focusPrompt`；
   - 拒绝未知 `--` 选项；校验 Git ref 仅含安全字符 `[A-Za-z0-9._/~^-]+`、不以 `-` 开头、不含 `..` 连续控制异常（`<base>...<head>` 拆成两个独立合法 ref 校验）；
   - 校验 `--patch` 为项目根内相对路径（拒绝绝对路径、`..`、符号链接逃逸及敏感 `.env*` 路径）。
2. 实现 `ReviewDiffBundle` 与 `ReviewDiffCollector`：
   - 通过 `ProcessBuilder` 参数数组调用只读 `git` 命令收集变更文件与 unified diff；`WORKING_TREE` 模式下同时包含 staged + unstaged diff 及未跟踪普通文本文件的受限预览；
   - 过滤 `.env`、`.env.*`、`target/`、`.home/`、`.m2/`、`tmp/`、`backups/`、`.git/`；
   - 实施默认 64 KiB diff 长度上限，超限时按行安全截断并置 `truncated=true`。
3. 实现 `ReviewFinding`、`ReviewReport`、`ReviewReportParser`、`ReviewReportFormatter`：
   - 支持提取 JSON 对象或 ```json 围栏；解析异常时安全回退为 `COMMENT` 级单摘要报告；
   - 强制不变式：存在 `CRITICAL` 或 `HIGH` finding 时，`verdict` 必为 `REQUEST_CHANGES`；findings 按严重度降序稳定排序；
   - 渲染清晰易读的终端 Markdown（结论与高危发现先行，带 `[SEVERITY] file:lineRange — title`，末尾输出残余风险与测试缺口）。

## 完成标准
- 参数解析、Git 收集（含临时 Git 仓库测试）、`.env` 过滤、64 KiB 截断与报告解析/渲染全部通过单测。
