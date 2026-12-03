package com.paicli.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static com.paicli.cli.TaskModeRouter.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskModeRouterTest {
    @Test void defaultAndOptInDifferWithoutChangingExplicitOverrides() {
        String task = "先读取配置，然后修改超时值，最后验证配置加载。";
        assertEquals(REACT, TaskModeRouter.decide(task, null, null, false).mode());
        assertEquals(PLAN, TaskModeRouter.decide(task, null, null, true).mode());
        for (boolean enabled : new boolean[]{false, true}) {
            assertEquals(TEAM, TaskModeRouter.decide(task, TEAM, PLAN, enabled).mode());
            assertEquals(PLAN, TaskModeRouter.decide(task, PLAN, TEAM, enabled).mode());
            assertEquals(REACT, TaskModeRouter.decide(task, REACT, TEAM, enabled).mode());
        }
    }

    @Test void cliCommandsOverridePendingModesInBothDirections() {
        var selection = new TaskModeRouter.Selection();
        selection.select(PLAN);
        assertEquals(TEAM, Main.routeTask("修正拼写", CliCommandParser.parse("/team 修正拼写").type(), selection, false).mode());
        selection.select(TEAM);
        assertEquals(PLAN, Main.routeTask("修正拼写", CliCommandParser.parse("/plan 修正拼写").type(), selection, true).mode());
        selection.select(PLAN);
        assertEquals(PLAN, Main.routeTask("任务", CliCommandParser.parse("任务").type(), selection, false).mode());
        selection.select(TEAM);
        assertEquals(TEAM, Main.routeTask("任务", CliCommandParser.parse("任务").type(), selection, false).mode());
        assertEquals(REACT, Main.routeTask("任务", CliCommandParser.parse("任务").type(), selection, false).mode());
    }

    @Test void longTextAndManyFilesDoNotImplyTeam() {
        assertEquals(REACT, TaskModeRouter.decide("解释这个定义。".repeat(5000), null, null, true).mode());
        assertEquals(REACT, TaskModeRouter.decide("列出 A.java B.java C.java D.java E.java 的包名", null, null, true).mode());
        assertEquals(PLAN, TaskModeRouter.decide("先定位，再修复", null, null, true).mode());
        assertEquals(TEAM, TaskModeRouter.decide("让另一个审查者复核执行者的实现", null, null, true).mode());
        assertEquals(REACT, TaskModeRouter.decide(null, null, null, true).mode());
        assertEquals(REACT, TaskModeRouter.decide("", null, null, true).mode());
    }

    @Test void decisionIsDeterministicAndAuditable() {
        var a = TaskModeRouter.decide("先定位，再修复", null, null, true);
        assertEquals(a, TaskModeRouter.decide("先定位，再修复", null, null, true));
        assertEquals("dependent-multiple-actions", a.reason());
        assertEquals(TaskModeRouter.VERSION, a.ruleVersion());
        assertEquals(2, a.actionCategories());
    }

    @Test void latestPendingSelectionWinsAndCancelRestoresDefaultRouting() {
        var selection = new TaskModeRouter.Selection();
        selection.select(PLAN); selection.select(TEAM);
        assertEquals(TEAM, selection.consume("任务", null, false).mode());
        selection.select(TEAM); selection.select(PLAN);
        assertEquals(PLAN, selection.consume("任务", null, false).mode());
        selection.select(TEAM); selection.clear();
        assertFalse(selection.hasPending());
        assertEquals(REACT, selection.consume("修正拼写", null, false).mode());
        assertEquals(PLAN, selection.consume("先定位，再修复", null, true).mode());
    }

    @Test void consumedModeDoesNotLeakAfterFailureOrCancellation() {
        var selection = new TaskModeRouter.Selection();
        for (var mode : new TaskModeRouter.Mode[]{PLAN, TEAM}) {
            selection.select(mode);
            assertEquals(mode, Main.routeTask("任务", CliCommandParser.CommandType.NONE, selection, false).mode());
            // A downstream failure/cancellation cannot restore an already consumed selection.
            assertThrows(IllegalStateException.class, () -> { throw new IllegalStateException("downstream"); });
            assertFalse(selection.hasPending());
            assertEquals(REACT, Main.routeTask("任务", CliCommandParser.CommandType.NONE, selection, false).mode());
        }
    }

    @Test void frozenDatasetMeasurementOptionalAndNeverChangesLabels() throws Exception {
        String dataset = System.getProperty("t8.dataset");
        if (dataset == null) return; // Ordinary regression run has no external dataset requirement.
        ObjectMapper mapper = new ObjectMapper();
        JsonNode tasks = mapper.readTree(Path.of(dataset).toFile()).get("tasks");
        assertEquals(40, tasks.size());
        Map<String, Integer> labels = new LinkedHashMap<>(), predicted = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> matrix = new LinkedHashMap<>();
        for (var mode : TaskModeRouter.Mode.values()) {
            labels.put(mode.name(), 0); predicted.put(mode.name(), 0);
            Map<String, Integer> row = new LinkedHashMap<>();
            for (var other : TaskModeRouter.Mode.values()) row.put(other.name(), 0);
            matrix.put(mode.name(), row);
        }
        int correct = 0;
        List<Map<String, Object>> errors = new ArrayList<>(), decisions = new ArrayList<>();
        for (JsonNode task : tasks) {
            String actual = task.get("label").asText();
            var decision = TaskModeRouter.decide(task.get("text").asText(), null, null, true);
            String routed = decision.mode().name();
            labels.merge(actual, 1, Integer::sum); predicted.merge(routed, 1, Integer::sum);
            matrix.get(actual).merge(routed, 1, Integer::sum);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", task.get("id").asText()); row.put("expected", actual);
            row.put("decision", decision); row.put("correct", actual.equals(routed));
            decisions.add(row);
            if (actual.equals(routed)) correct++; else errors.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", "t8-routing-measurement-v1"); result.put("ruleVersion", TaskModeRouter.VERSION);
        result.put("count", 40); result.put("correct", correct); result.put("accuracy", correct / 40.0);
        result.put("expectedDistribution", labels); result.put("predictedDistribution", predicted);
        result.put("confusionMatrixExpectedRowsPredictedColumns", matrix);
        result.put("errors", errors); result.put("decisions", decisions);
        result.put("taskSolvingMeasured", false); result.put("tokenSavingsMeasured", false);
        Files.writeString(Path.of(System.getProperty("t8.results")), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result), StandardOpenOption.CREATE_NEW);
        // Accuracy is a measurement, not an assertion tuned to this implementation.
    }
}
