---
name: agent-debug
description: "触发场景：用户要求调试 Agent 行为、追踪 ReAct/Plan/Team 工具调用、分析 prompt/Skill/Memory/MCP 注入、排查模型没有按预期调用工具时，先加载本手册。"
version: "0.1.0"
tags: [agent, debug, prompt, tool-calls, mcp]
---

# agent-debug Skill

## 适用场景

- Agent 没有调用预期工具、重复调用工具、上下文注入缺失或输出与系统提示不一致。
- 需要排查 ReAct、Plan-and-Execute、Multi-Agent 三条路径的提示词、工具或状态差异。
- 涉及 Skill、Memory、MCP resource、LSP 诊断、图片输入或历史压缩的上下文问题。

## 操作流程

1. 先确定问题发生在哪条路径：ReAct、Plan task executor、Team Planner/Worker/Reviewer 或 CLI 命令。
2. 读取对应入口的 prompt 组装、上下文注入、工具定义获取和工具结果回灌代码。
3. 对比 `PromptAssembler` 输入：project memory、long-term memory、external context、skill index、runtime context。
4. 检查工具调用链：tool schema 是否暴露、参数是否被 parser 接收、执行结果是否回灌给模型。
5. 对 Skill 问题，检查 `SkillRegistry`、`SkillIndexFormatter`、`load_skill`、`SkillContextBuffer.drain()` 的顺序。
6. 用最小测试或编译验证复现路径；无法复现时输出具体观察点和下一步日志位置。

## 检查清单

- system prompt 是否在状态变化后刷新。
- `load_skill` 是否写入和当前执行路径同一个 `SkillContextBuffer`。
- `/clear` 是否清理 pending Skill、短期记忆和会话历史。
- 并行任务是否会共享不该共享的 mutable state。
- 工具执行失败是否以模型可读文本回灌，而不是只写日志。

## 停止条件

- 找到明确根因并给出低风险修正，或定位到需要用户提供日志/复现步骤的边界。
- 已说明受影响路径和不受影响路径。
- 验证命令已运行，或说明环境缺失导致无法运行。

## 输出要求

- 先给根因和影响范围，再给修复与验证。
- 对注入链路用顺序表达，例如 `load_skill -> buffer -> next user message`。
- 区分代码事实、日志事实和推断。

## 禁止事项

- 不把模型选择问题直接归因于代码 bug，除非工具 schema 或上下文确实缺失。
- 不为单一路径问题重写三条执行路径。
- 不在调试时输出 API key、Bearer token、用户隐私内容或完整超长 prompt。
