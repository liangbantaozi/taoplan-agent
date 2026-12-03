# T01: `PR_REVIEWER` 只读权限策略与系统提示词

- **所属规格**：[../spec.md](../spec.md)（G3、AC2）

## 执行步骤
1. 修改前备份 `PromptMode.java`、`ToolPermissionPolicy.java`、`AuditLog.java`（及相关已存在测试文件）至 `D:\codextest\taoplan-eval-work\sdd-backups-20261130\002-pr-review\`。
2. 在 `PromptMode.java` 新增 `PR_REVIEW("modes/pr-review.md")`，并新建 `src/main/resources/prompts/modes/pr-review.md`：
   - 明确纯只读审查职责、优先按需调用 `read_file`/`grep_code`/`load_skill`（如 `java-code-review`）核实上下文、严禁猜测未读取代码或把风格偏好当成 bug；
   - 定义标准 JSON 输出结构（`verdict`、`summary`、`findings`、`residualRisks`）。
3. 在 `ToolPermissionPolicy.java` 中支持 `"PR_REVIEWER"` 角色：
   - 仅允许内置本地只读工具：`read_file`、`list_dir`、`glob_files`、`grep_code`、`search_code`、`load_skill`，以及非浏览器/非联网的 `READ_ONLY` 级 MCP 资源读取；
   - 显式拒绝 `web_search`、`web_fetch`、`browser_*`、`execute_command`、`write_file`、`create_project`、`revert_turn`、`save_memory` 及其他非只读工具。
4. 在 `AuditLog.java` 角色已知集合中加入 `"PR_REVIEWER"`。

## 完成标准
- `ToolPermissionPolicy` 在暴露与执行两层均对 `PR_REVIEWER` 生效，单测验证只读放行与写/命令/联网拒绝。
