package com.paicli.trace;

import com.paicli.plan.ExecutionPlan;
import com.paicli.plan.Task;

import java.util.Collection;
import java.util.List;

public record PlanTraceMetrics(
        Boolean planValid,
        int taskCount,
        int dependencyCount,
        int parallelBatchCount
) {
    public static PlanTraceMetrics from(ExecutionPlan plan, ExecutionPlan.ValidationResult validation) {
        if (plan == null) {
            return new PlanTraceMetrics(null, 0, 0, 0);
        }
        Collection<Task> tasks = plan.getAllTasks();
        int dependencies = tasks.stream()
                .mapToInt(task -> task.getDependencies() == null ? 0 : task.getDependencies().size())
                .sum();
        int parallelBatches = (int) plan.getExecutionBatches().stream()
                .filter(batch -> batch.size() > 1)
                .count();
        Boolean valid = validation == null ? null : validation.isValid();
        return new PlanTraceMetrics(valid, tasks.size(), dependencies, parallelBatches);
    }

    public static PlanTraceMetrics fromTeamSteps(List<? extends TeamStepView> steps) {
        if (steps == null || steps.isEmpty()) {
            return new PlanTraceMetrics(null, 0, 0, 0);
        }
        int dependencies = steps.stream()
                .mapToInt(step -> step.dependencies() == null ? 0 : step.dependencies().size())
                .sum();
        int parallelBatches = countParallelBatches(steps);
        return new PlanTraceMetrics(true, steps.size(), dependencies, parallelBatches);
    }

    private static int countParallelBatches(List<? extends TeamStepView> steps) {
        java.util.Map<String, TeamStepView> remaining = new java.util.LinkedHashMap<>();
        for (TeamStepView step : steps) {
            remaining.put(step.id(), step);
        }
        java.util.Set<String> completed = new java.util.HashSet<>();
        int parallelBatches = 0;
        while (!remaining.isEmpty()) {
            List<TeamStepView> batch = remaining.values().stream()
                    .filter(step -> completed.containsAll(step.dependencies()))
                    .toList();
            if (batch.isEmpty()) {
                break;
            }
            if (batch.size() > 1) {
                parallelBatches++;
            }
            for (TeamStepView step : batch) {
                remaining.remove(step.id());
                completed.add(step.id());
            }
        }
        return parallelBatches;
    }

    public interface TeamStepView {
        String id();
        List<String> dependencies();
    }
}
