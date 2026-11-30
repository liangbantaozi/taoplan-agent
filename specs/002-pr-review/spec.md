# Spec 002: 本地 PR / 代码变更只读审查能力 (`002-pr-review`)

- **状态**：`APPROVED（主控架构决策批准，2026-11-30）`
- **前置完成**：[001-evaluation-layout](../001-evaluation-layout/STATUS.md)（`COMPLETED`）
- **后续依赖**：`003-review-evaluation`（将在 `evaluation/suites/pr-review/` 对本能力做确定性离线评测）

---

## 1. 背景与目标

TaoPlanAgent 已有交互式 ReAct、Plan-and-Execute、Multi-Agent（含步骤级 `TEAM_REVIEWER`）以及项目级 `java-code-review` Skill，但缺少面向开发者日常代码审查与 Pull Request 预检的**一等公民只读审查入口（`/review`）**和**结构化审查契约**。

本规格在不引入任何新增第三方依赖、不触发外部网络或写副作用的前提下，交付 `/review` 命令与 `com.paicli.review` 核心模块。

### Goals

- **G1 — `/review` 一等公民 CLI 入口与参数契约**：
  - `/review`（无选项）：审查当前本地工作区变更（合并 staged + unstaged diff 及未跟踪文本文件预览；若工作区无改动则清晰提示无待审变更，不空耗模型调用）。
  - `/review --staged`：仅审查暂存区变更（`git diff --cached`）。
  - `/review --base <ref>`（以及兼容简写 `/review <base>...<head>`）：按 PR merge-base 语义审查 `<base>...HEAD`（或 `<base>...<head>`）的代码变更；对 Git ref 强制字符白名单与禁止 `-` 前缀校验，杜绝 Git 选项注入。
  - `/review --patch <relative-path>`：审查工作区内指定的 `.diff` / `.patch` 文件（经路径逃逸校验限定在项目根内），既支持离线审查外部导出补丁，也为 `003-review-evaluation` 提供确定性输入入口。
  - 上述模式均允许在选项后附加可选自然语言审查关注点（如 `/review --base main 重点检查空指针与并发安全`）。
- **G2 — 敏感文件过滤与 Diff 预算控制**：
  - 收集 diff 与未跟踪文件时，默认跳过敏感与构建噪音路径（`.env`、`.env.*`、`target/`、`.home/`、`.m2/`、`tmp/`、`backups/`、`.git/` 及二进制文件），严防将本地密钥读入审查上下文。
  - Diff 文本采用确定性字符/字节上限（默认 64 KiB）：超限时保留完整变更文件清单与前序源码 hunks，显式标记 `truncated=true`，提示审查 Agent 按需调用 `read_file` / `grep_code` 精读上下文。
- **G3 — `PR_REVIEWER` 严格只读工具隔离**：
  - 在 `ToolPermissionPolicy` 与 `AuditLog` 中新增 `PR_REVIEWER` 角色上下文：仅暴露并允许本地只读工具（`read_file`、`list_dir`、`glob_files`、`grep_code`、`search_code`、`load_skill`）与 `READ_ONLY` 级 MCP 资源读取；**硬性拒绝** `write_file`、`create_project`、`revert_turn`、`save_memory`、`execute_command`、`web_search`、`web_fetch`、`browser_*` 及任何写/外部副作用工具。
- **G4 — 结构化 `ReviewReport` 与风险先行 Markdown 渲染**：
  - 定义强类型 `ReviewReport`（`verdict`: `APPROVE` / `COMMENT` / `REQUEST_CHANGES`；`summary`；`findings`：含 `severity`、`category`、`file`、`lineRange`、`title`、`detail`、`suggestion`；`residualRisks`）。
  - 一致性约束：若 `findings` 含 `CRITICAL` 或 `HIGH` 级别问题，归一化后 `verdict` 必须升级为 `REQUEST_CHANGES`（防止模型口头指出高危漏洞却误标 `APPROVE`）。
  - 终端渲染遵循“结论与高优先级风险先行、文件行号可定位、末尾列出残余风险与测试缺口”的规范，并将本次运行接入 `RunTraceCollector`（模式标识 `"review"`）。
- **G5 — 完整 CLI / 补全 / 文档联动**：
  - 按 `AGENTS.md` 硬规则同步更新 `CliCommandParser`、`Main`（含 `slashCommandHints()`）、`PaiCliCompleter`、提示词资源 `prompts/modes/pr-review.md`、`PromptMode`、`AGENTS.md`、`README.md`、`README.zh-CN.md` 及对应单元测试。

### Non-Goals

- 不直接调用 GitHub / GitLab 远端 REST/GraphQL API 拉取在线 PR 或自动回写 PR 评论（零外部网络副作用；远端 PR 可通过本地分支 `--base` 或导出 `--patch` 审查）。
- 不允许 `/review` 自动修改源码、自动提交或执行构建/测试 shell 命令（纯静态与上下文只读代码审查）。
- 不在本阶段编写 `evaluation/suites/pr-review/` 评测集（归 `003-review-evaluation`）。

---

## 2. 核心契约设计

### 2.1 包与类划分（`src/main/java/com/paicli/review/`）

1. **`ReviewOptions`**：解析 `/review` 命令载荷，产出模式（`WORKING_TREE`、`STAGED`、`BASE_REF`、`PATCH_FILE`）、`baseRef` / `headRef` / `patchPath` 与可选 `focusPrompt`；未知 `--flag`、非法 ref（含空白、`..` 以外危险控制符或以 `-` 开头）与逃逸项目根的 `--patch` 路径直接报清晰参数错误。
2. **`ReviewDiffBundle` & `ReviewDiffCollector`**：
   - 使用 `ProcessBuilder` 参数列表（不走 shell 拼接）在项目根执行只读 `git` 命令，或直接读取 `--patch` 文件；
   - 过滤敏感与忽略目录（`.env*`、`target/`、`.home/`、`.m2/`、`tmp/`、`backups/`）；
   - 输出 `changedFiles`、`diffText`、`truncated`、`totalRawBytes`、`sourceDescription`。
3. **`ReviewFinding` & `ReviewReport`**：
   - `Severity`: `CRITICAL`, `HIGH`, `MEDIUM`, `LOW`（按严重度降序排列）；
   - `Verdict`: `APPROVE`, `COMMENT`, `REQUEST_CHANGES`；
   - `ReviewReportParser`：解析模型输出的 JSON（支持剥离 ```json 代码围栏；若模型输出非标准 JSON 则安全降级包装为 `COMMENT` 报告并保留原文摘要，绝不抛未捕获异常崩溃）；强制执行“存在 `CRITICAL`/`HIGH` finding 时 `verdict = REQUEST_CHANGES`”的不变式；
   - `ReviewReportFormatter`：输出结构化 Markdown 文本供 CLI 显示。
4. **`PrReviewRunner`**：
   - 使用 `PromptMode.PR_REVIEW` 组装系统提示词（注入项目记忆与 Skill 索引，推荐按需 `load_skill("java-code-review")`）；
   - 以 `ToolAccessContext.role("PR_REVIEWER")` 驱动多轮只读工具循环（默认最多 8 轮工具迭代，支持 `CancellationContext` 取消与 `RunTraceCollector` 记录），最终返回 `RunOutcome(ReviewReport report, String formattedMarkdown, int llmCalls, int toolCalls)`。

### 2.2 工具权限矩阵（`PR_REVIEWER`）

| 工具类别 | 具体工具 | `PR_REVIEWER` 决策 |
| --- | --- | --- |
| 本地只读代码探索 | `read_file`, `list_dir`, `glob_files`, `grep_code`, `search_code`, `load_skill` | **ALLOW** |
| 联网与浏览器 | `web_search`, `web_fetch`, `browser_status`, `browser_connect`, `browser_disconnect` | **DENY** |
| 写入与状态变更 | `write_file`, `create_project`, `revert_turn`, `save_memory` | **DENY** |
| 命令执行 | `execute_command`（含测试命令） | **DENY** |
| MCP 工具 | 仅 `READ_ONLY`（且不含 browser/web）；其余全部 | **DENY** |

---

## 3. 验收标准（Acceptance Criteria）

- **AC1（参数与安全防线完备）**：`/review` 四种模式（默认工作区、`--staged`、`--base <ref>`、`--patch <file>`）及附加关注点解析准确；非法 `--flag`、以 `-` 开头的恶意 ref、路径逃逸 `--patch ../secret` 及 `.env` 敏感文件均被拦截或过滤。
- **AC2（只读角色硬隔离）**：`ToolPermissionPolicy` 与 `ToolRegistry` 在定义暴露层和执行层双重保证 `PR_REVIEWER` 仅能调用本地只读探索工具；`write_file`、`execute_command`、`web_search` 等调用 100% 被拒绝并写入 Trace/Audit。
- **AC3（多轮审查与报告不变式）**：`PrReviewRunner` 在离线桩/模拟 LLM 下验证：① 空 diff 不调用 LLM 直接提示无变更；② 大 diff 截断后能通过 `read_file` 补读并产出精确行号 `ReviewReport`；③ 含 `HIGH`/`CRITICAL` 问题时 `verdict` 强制为 `REQUEST_CHANGES`；④ 非法 JSON 响应优雅降级不崩溃。
- **AC4（CLI 全链路联动）**：`CliCommandParser`、`Main.slashCommandHints()`、`PaiCliCompleter`、`PromptMode`、`AuditLog` 及中英文 `README` / `AGENTS.md` 同步更新，所有新增与既有相关单元测试全部通过。
- **AC5（副作用边界满足）**：无新增第三方依赖、零真实模型调用、零 C 盘写入、既有评测套件测试保持 100% 通过。
