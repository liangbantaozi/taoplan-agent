package com.paicli.plan;

import org.junit.jupiter.api.Test;
import org.jline.utils.AttributedString;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionPlanTest {

    @Test
    void computeExecutionOrderRespectsDependencies() {
        ExecutionPlan plan = new ExecutionPlan("plan_1", "demo");
        Task task1 = new Task("task_1", "create project", Task.TaskType.COMMAND);
        Task task2 = new Task("task_2", "read pom", Task.TaskType.FILE_READ, List.of("task_1"));
        Task task3 = new Task("task_3", "verify structure", Task.TaskType.VERIFICATION, List.of("task_2"));

        plan.addTask(task1);
        plan.addTask(task2);
        plan.addTask(task3);

        assertEquals(List.of("task_1", "task_2", "task_3"), plan.getExecutionOrder());
    }

    @Test
    void executableTasksWaitUntilDependenciesComplete() {
        ExecutionPlan plan = new ExecutionPlan("plan_2", "demo");
        Task task1 = new Task("task_1", "create project", Task.TaskType.COMMAND);
        Task task2 = new Task("task_2", "read pom", Task.TaskType.FILE_READ, List.of("task_1"));

        plan.addTask(task1);
        plan.addTask(task2);

        assertEquals(List.of(task1), plan.getExecutableTasks());

        task1.markCompleted("done");

        assertEquals(List.of(task2), plan.getExecutableTasks());
    }

    @Test
    void addDependencyMutatesTaskState() {
        Task task = new Task("task_1", "read pom", Task.TaskType.FILE_READ);

        task.addDependency("task_0");

        assertEquals(List.of("task_0"), task.getDependencies());
    }

    @Test
    void addTaskBuildsDependentRelationship() {
        ExecutionPlan plan = new ExecutionPlan("plan_3", "demo");
        Task task1 = new Task("task_1", "create project", Task.TaskType.COMMAND);
        Task task2 = new Task("task_2", "read pom", Task.TaskType.FILE_READ, List.of("task_1"));

        plan.addTask(task1);
        plan.addTask(task2);

        assertTrue(plan.getTask("task_1").getDependents().contains("task_2"));
    }

    @Test
    void executableTasksCanExposeParallelBatch() {
        ExecutionPlan plan = new ExecutionPlan("plan_4", "demo");
        Task task1 = new Task("task_1", "read pom", Task.TaskType.FILE_READ);
        Task task2 = new Task("task_2", "list dir", Task.TaskType.COMMAND);
        Task task3 = new Task("task_3", "verify", Task.TaskType.VERIFICATION, List.of("task_1", "task_2"));

        plan.addTask(task1);
        plan.addTask(task2);
        plan.addTask(task3);

        assertEquals(List.of(task1, task2), plan.getExecutableTasks());

        task1.markCompleted("done");
        assertEquals(List.of(task2), plan.getExecutableTasks());

        task2.markCompleted("done");
        assertEquals(List.of(task3), plan.getExecutableTasks());
    }

    @Test
    void summarizeKeepsPlanPreviewCompact() {
        ExecutionPlan plan = new ExecutionPlan("plan_5",
                "请把任务拆成可并行的 DAG:\n1. 读取 pom.xml\n2. 列出 src/main/java");
        Task task1 = new Task("task_1", "read pom", Task.TaskType.FILE_READ);
        Task task2 = new Task("task_2", "list src main java", Task.TaskType.COMMAND);
        Task task3 = new Task("task_3", "summarize project", Task.TaskType.ANALYSIS, List.of("task_1", "task_2"));

        plan.addTask(task1);
        plan.addTask(task2);
        plan.addTask(task3);

        String summary = plan.summarize();

        assertTrue(summary.contains("任务数: 3 | 并行批次: 2 | 当前可执行: 2"));
        assertTrue(summary.contains("首批执行: task_1, task_2"));
        assertTrue(summary.contains("最终收敛: task_3"));
        assertTrue(!summary.contains("╔════════"));
    }

    @Test
    void visualizeWrapsCjkContentWithoutBreakingRightBorder() {
        ExecutionPlan plan = new ExecutionPlan("plan_visual",
                "只读分析 Agent、PlanExecuteAgent 和 AgentOrchestrator 三条执行路径之间的关系与依赖");
        plan.addTask(new Task("task_1",
                "查找 Agent、PlanExecuteAgent 和 AgentOrchestrator 的入口及共享依赖关系",
                Task.TaskType.FILE_READ));
        plan.addTask(new Task("task_2",
                "汇总三个 Agent 类之间的关系并生成适合截图的完整中文说明",
                Task.TaskType.ANALYSIS,
                List.of("task_1", "task_with_a_long_dependency_name")));

        String visualization = plan.visualize();
        List<String> boxLines = visualization.lines()
                .filter(line -> line.startsWith("║") || line.startsWith("╔")
                        || line.startsWith("╠") || line.startsWith("╚"))
                .toList();

        assertFalse(boxLines.isEmpty());
        assertTrue(boxLines.stream().allMatch(line -> new AttributedString(line).columnLength() == 60),
                visualization);
        assertTrue(boxLines.stream().filter(line -> line.startsWith("║"))
                .allMatch(line -> line.endsWith("║")), visualization);
        String compact = visualization.replaceAll("[\\s║╔╗╠╣═]", "");
        assertTrue(compact.contains("完整中文说明"), visualization);
        assertTrue(visualization.contains("task_with_a_long_dependency_name"), visualization);
    }

    @Test
    void visualizeMeasuresLegacyStatusLabelBeforeDrawingRightBorder() {
        String property = "paicli.render.emoji";
        String previous = System.getProperty(property);
        System.setProperty(property, "false");
        try {
            ExecutionPlan plan = new ExecutionPlan("plan_legacy_glyphs", "只读分析三条执行路径");
            plan.addTask(new Task("task_1", "搜索项目中 Agent 相关的文件", Task.TaskType.ANALYSIS));

            String visualization = plan.visualize();
            List<String> boxLines = visualization.lines()
                    .filter(line -> line.startsWith("║") || line.startsWith("╔")
                            || line.startsWith("╠") || line.startsWith("╚"))
                    .toList();

            assertTrue(visualization.contains("[WAIT]"), visualization);
            assertTrue(boxLines.stream().allMatch(line -> new AttributedString(line).columnLength() == 60),
                    visualization);
            assertTrue(boxLines.stream().filter(line -> line.startsWith("║"))
                    .allMatch(line -> line.endsWith("║")), visualization);
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    @Test
    void executionBatchesFollowDagLayers() {
        ExecutionPlan plan = new ExecutionPlan("plan_6", "demo");
        Task task1 = new Task("task_1", "read pom", Task.TaskType.FILE_READ);
        Task task2 = new Task("task_2", "list main", Task.TaskType.COMMAND);
        Task task3 = new Task("task_3", "list test", Task.TaskType.COMMAND);
        Task task4 = new Task("task_4", "read readme", Task.TaskType.FILE_READ);
        Task task5 = new Task("task_5", "summarize", Task.TaskType.ANALYSIS, List.of("task_1", "task_2", "task_3", "task_4"));

        plan.addTask(task1);
        plan.addTask(task2);
        plan.addTask(task3);
        plan.addTask(task4);
        plan.addTask(task5);

        List<List<Task>> batches = plan.getExecutionBatches();

        assertEquals(List.of(task1, task2, task3, task4), batches.get(0));
        assertEquals(List.of(task5), batches.get(1));
    }

    @Test
    void validateRejectsEmptyPlan() {
        ExecutionPlan plan = new ExecutionPlan("plan_empty", "demo");

        ExecutionPlan.ValidationResult result = plan.validate();

        assertFalse(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.EMPTY_PLAN);
    }

    @Test
    void validateReportsDuplicateTaskIds() {
        ExecutionPlan plan = new ExecutionPlan("plan_duplicate", "demo");
        plan.addTask(new Task("task_1", "read pom", Task.TaskType.FILE_READ));
        plan.addTask(new Task("task_1", "read README", Task.TaskType.FILE_READ));

        ExecutionPlan.ValidationResult result = plan.validate();

        assertFalse(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.DUPLICATE_TASK_ID);
    }

    @Test
    void validateRejectsIllegalDependencies() {
        ExecutionPlan plan = new ExecutionPlan("plan_missing_dep", "demo");
        plan.addTask(new Task("task_1", "verify", Task.TaskType.VERIFICATION, List.of("task_missing")));

        ExecutionPlan.ValidationResult result = plan.validate();

        assertFalse(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.ILLEGAL_DEPENDENCY);
        assertTrue(plan.formatValidationReport().contains("task_missing"));
    }

    @Test
    void validateRejectsSelfDependency() {
        ExecutionPlan plan = new ExecutionPlan("plan_self_dep", "demo");
        plan.addTask(new Task("task_1", "read pom", Task.TaskType.FILE_READ, List.of("task_1")));

        ExecutionPlan.ValidationResult result = plan.validate();

        assertFalse(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.SELF_DEPENDENCY);
    }

    @Test
    void validateRejectsCycleAndPlanWithoutRootTask() {
        ExecutionPlan plan = new ExecutionPlan("plan_cycle", "demo");
        plan.addTask(new Task("task_1", "read pom", Task.TaskType.FILE_READ, List.of("task_2")));
        plan.addTask(new Task("task_2", "verify", Task.TaskType.VERIFICATION, List.of("task_1")));

        ExecutionPlan.ValidationResult result = plan.validate();

        assertFalse(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.CYCLE_DEPENDENCY);
        assertHasIssue(result, ExecutionPlan.ValidationCode.NO_ROOT_TASK);
    }

    @Test
    void validateRejectsPlansWithTooManyTasks() {
        ExecutionPlan plan = new ExecutionPlan("plan_too_many", "demo");
        for (int i = 1; i <= 51; i++) {
            plan.addTask(new Task("task_" + i, "task " + i, Task.TaskType.ANALYSIS));
        }

        ExecutionPlan.ValidationResult result = plan.validate();

        assertFalse(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.TOO_MANY_TASKS);
    }

    @Test
    void validateWarnsAboutOverlongTaskDescription() {
        ExecutionPlan plan = new ExecutionPlan("plan_warning", "demo");
        String longDescription = "分析模块边界、补充测试、更新文档、验证命令输出，并整理风险和后续建议".repeat(8);
        plan.addTask(new Task("task_1", longDescription, Task.TaskType.ANALYSIS));

        ExecutionPlan.ValidationResult result = plan.validate();

        assertTrue(result.isValid());
        assertHasIssue(result, ExecutionPlan.ValidationCode.TASK_GRANULARITY);
    }

    @Test
    void mermaidDagExportsTaskStatusDescriptionsAndEdges() {
        ExecutionPlan plan = new ExecutionPlan("plan_mermaid", "demo");
        Task task1 = new Task("task_1", "read pom.xml and README", Task.TaskType.FILE_READ);
        Task task2 = new Task("task_2", "verify structure", Task.TaskType.VERIFICATION, List.of("task_1"));
        task1.markCompleted("done");
        task2.markFailed("missing file");

        plan.addTask(task1);
        plan.addTask(task2);

        String mermaid = plan.toMermaidDag();

        assertTrue(mermaid.startsWith("flowchart TD"));
        assertTrue(mermaid.contains("task_1"));
        assertTrue(mermaid.contains("COMPLETED / FILE_READ"));
        assertTrue(mermaid.contains("task_2"));
        assertTrue(mermaid.contains("FAILED / VERIFICATION"));
        assertTrue(mermaid.contains("t1 --> t2"));
    }

    @Test
    void mermaidDagShowsMissingDependencyAsDashedEdge() {
        ExecutionPlan plan = new ExecutionPlan("plan_mermaid_missing", "demo");
        plan.addTask(new Task("task_1", "verify", Task.TaskType.VERIFICATION, List.of("task_missing")));

        String mermaid = plan.toMermaidDag();

        assertTrue(mermaid.contains("missing: task_missing"));
        assertTrue(mermaid.contains("missing_1 -.-> t1"));
    }

    private void assertHasIssue(ExecutionPlan.ValidationResult result, ExecutionPlan.ValidationCode code) {
        assertTrue(result.issues().stream().anyMatch(issue -> issue.code() == code),
                "Expected issue code " + code + " in " + result.issues());
    }
}
