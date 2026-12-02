package com.paicli.prompt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptAssemblerTest {

    @TempDir
    Path tempDir;

    @Test
    void assemblesBuiltinPromptWithDynamicSections() {
        PromptAssembler assembler = PromptAssembler.createDefault();

        String prompt = assembler.assemble(PromptMode.AGENT, PromptContext.builder()
                .projectMemoryContext("## PAI.md 项目记忆\n- 项目规则")
                .memoryContext("## 相关记忆\n用户偏好中文。")
                .externalContext("## MCP Resources\n- demo://resource")
                .skillIndex("## 可用 Skills\n- web-access")
                .build());

        assertTrue(prompt.contains("## Language"));
        assertTrue(prompt.contains("## Runtime Context"));
        assertTrue(prompt.contains("当前日期"));
        assertFalse(prompt.contains("## Freshness Policy（强制规则）"));
        assertFalse(prompt.contains("禁止**直接基于训练知识回答"));
        assertTrue(prompt.contains("## Mode: ReAct Agent"));
        assertTrue(prompt.contains("项目规则"));
        assertTrue(prompt.contains("用户偏好中文"));
        assertTrue(prompt.contains("demo://resource"));
        assertTrue(prompt.contains("web-access"));
        assertTrue(prompt.indexOf("项目规则") < prompt.indexOf("用户偏好中文"));
    }

    @Test
    void projectOverrideReplacesBuiltinModePrompt() throws Exception {
        Path projectPrompts = tempDir.resolve("project");
        Files.createDirectories(projectPrompts.resolve("modes"));
        Files.writeString(projectPrompts.resolve("modes/agent.md"), "## Mode: Override\n\n项目覆盖 prompt");

        PromptAssembler assembler = new PromptAssembler(new PromptRepository(
                tempDir.resolve("user"),
                projectPrompts
        ));

        String prompt = assembler.assemble(PromptMode.AGENT, PromptContext.empty());

        assertTrue(prompt.contains("项目覆盖 prompt"));
        assertTrue(prompt.contains("## Language"));
    }

    @Test
    void omitsToolInstructionsWhenToolsAreDisabled() {
        PromptAssembler assembler = PromptAssembler.createDefault();

        String prompt = assembler.assemble(PromptMode.AGENT, PromptContext.builder()
                .toolsEnabled(false)
                .build());

        assertTrue(prompt.contains("## Language"));
        assertTrue(prompt.contains("## Tool Availability"));
        assertTrue(prompt.contains("当前模型不支持 PaiCLI 原生工具调用"));
        assertTrue(prompt.contains("绝对不要输出伪造的工具标签"));
        assertTrue(prompt.contains("<toolcall>"));
        assertFalse(prompt.contains("## Tools"));
        assertFalse(prompt.contains("## Tool Policy"));
        assertFalse(prompt.contains("`read_file` - 读取文件内容"));
        assertFalse(prompt.contains("当需要操作文件、执行命令或创建项目时，请使用工具调用"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void projectBaseRespectsToolAvailabilityAcrossLineEndings(String newline) throws Exception {
        String base = String.join(newline, "## Language", "language-marker", "## Tools", "tools-marker",
                "## Tool Policy", "policy-marker", "## Browser Policy", "browser-marker");
        Files.writeString(tempDir.resolve("base.md"), base);
        PromptAssembler assembler = new PromptAssembler(new PromptRepository(null, tempDir));
        String enabled = assembler.assemble(PromptMode.AGENT, PromptContext.builder().toolsEnabled(true).build());
        assertTrue(enabled.startsWith(base));
        assertFalse(enabled.contains("## Tool Availability"));

        String disabled = assembler.assemble(PromptMode.AGENT, PromptContext.builder().toolsEnabled(false).build());
        String expected = String.join(newline, "## Language", "language-marker", "", "## Browser Policy", "browser-marker");
        assertEquals(expected, disabled.substring(0, disabled.indexOf("\n\n## Tool Availability")));
        assertFalse(disabled.contains("tools-marker"));
        assertFalse(disabled.contains("policy-marker"));
    }

    @Test
    void teamPromptsPreserveTaskConstraintsAndRequireEvidenceBasedReview() {
        PromptAssembler assembler = PromptAssembler.createDefault();

        String workerPrompt = assembler.assemble(PromptMode.TEAM_WORKER, PromptContext.empty());
        String reviewerPrompt = assembler.assemble(PromptMode.TEAM_REVIEWER, PromptContext.empty());

        assertTrue(workerPrompt.contains("用户原始任务与约束"));
        assertTrue(workerPrompt.contains("不要调用 `execute_command`"));
        assertTrue(reviewerPrompt.contains("实际读取到的代码或工具结果"));
        assertTrue(reviewerPrompt.contains("必须 `approved=false`"));
    }

    @Test
    void assemblesPrReviewModePromptWithReadOnlyContract() {
        PromptAssembler assembler = PromptAssembler.createDefault();

        String prReviewPrompt = assembler.assemble(PromptMode.PR_REVIEW, PromptContext.empty());

        assertTrue(prReviewPrompt.contains("## Language"));
        assertTrue(prReviewPrompt.contains("PR_REVIEWER"));
        assertTrue(prReviewPrompt.contains("REQUEST_CHANGES"));
        assertTrue(prReviewPrompt.contains("\"findings\""));
    }

    @Test
    void baseOverrideMustKeepLanguageSection() throws Exception {
        Path projectPrompts = tempDir.resolve("project");
        Files.createDirectories(projectPrompts);
        Files.writeString(projectPrompts.resolve("base.md"), "## Identity\n\nmissing language");

        PromptAssembler assembler = new PromptAssembler(new PromptRepository(
                tempDir.resolve("user"),
                projectPrompts
        ));

        assertThrows(IllegalStateException.class,
                () -> assembler.assemble(PromptMode.AGENT, PromptContext.empty()));
    }
}
