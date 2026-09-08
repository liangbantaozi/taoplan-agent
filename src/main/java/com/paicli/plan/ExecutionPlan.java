package com.paicli.plan;

import org.jline.utils.AttributedString;
import com.paicli.util.TerminalGlyphs;

import java.util.*;

/**
 * 执行计划 - 包含一组有依赖关系的任务
 */
public class ExecutionPlan {
    private static final int MAX_TASK_COUNT = 50;
    private static final int MAX_DESCRIPTION_LENGTH_WARNING = 160;
    private static final int PLAN_BOX_INNER_COLUMNS = 58;

    private final String id;
    private final String goal;                    // 计划目标
    private final Map<String, Task> tasks;        // 所有任务
    private final List<String> executionOrder;    // 执行顺序（拓扑排序后）
    private final Set<String> duplicateTaskIds;   // addTask 时发现的重复任务 ID
    private PlanStatus status;
    private String summary;                       // 计划摘要
    private long startTime;
    private long endTime;

    public enum PlanStatus {
        CREATED,      // 刚创建
        RUNNING,      // 执行中
        COMPLETED,    // 全部完成
        FAILED,       // 有任务失败
        CANCELLED     // 被取消
    }

    public ExecutionPlan(String id, String goal) {
        this.id = id;
        this.goal = goal;
        this.tasks = new LinkedHashMap<>();  // 保持插入顺序
        this.executionOrder = new ArrayList<>();
        this.duplicateTaskIds = new LinkedHashSet<>();
        this.status = PlanStatus.CREATED;
    }

    public enum ValidationSeverity {
        ERROR,
        WARNING
    }

    public enum ValidationCode {
        EMPTY_PLAN,
        EMPTY_TASK,
        DUPLICATE_TASK_ID,
        ILLEGAL_DEPENDENCY,
        CYCLE_DEPENDENCY,
        SELF_DEPENDENCY,
        TOO_MANY_TASKS,
        NO_ROOT_TASK,
        TASK_GRANULARITY
    }

    public record ValidationIssue(ValidationSeverity severity, ValidationCode code, String message) {
    }

    public record ValidationResult(List<ValidationIssue> issues) {
        public ValidationResult {
            issues = List.copyOf(issues == null ? List.of() : issues);
        }

        public boolean isValid() {
            return errors().isEmpty();
        }

        public List<ValidationIssue> errors() {
            return issues.stream()
                    .filter(issue -> issue.severity() == ValidationSeverity.ERROR)
                    .toList();
        }

        public List<ValidationIssue> warnings() {
            return issues.stream()
                    .filter(issue -> issue.severity() == ValidationSeverity.WARNING)
                    .toList();
        }
    }

    // Getters
    public String getId() { return id; }
    public String getGoal() { return goal; }
    public PlanStatus getStatus() { return status; }
    public String getSummary() { return summary; }
    public long getStartTime() { return startTime; }
    public long getEndTime() { return endTime; }

    public void setSummary(String summary) { this.summary = summary; }
    public void setStatus(PlanStatus status) { this.status = status; }

    /**
     * 添加任务
     */
    public void addTask(Task task) {
        if (tasks.containsKey(task.getId())) {
            duplicateTaskIds.add(task.getId());
        }
        tasks.put(task.getId(), task);
        // 更新依赖关系
        for (String depId : task.getDependencies()) {
            Task dep = tasks.get(depId);
            if (dep != null) {
                dep.addDependent(task.getId());
            }
        }
    }

    /**
     * 获取任务
     */
    public Task getTask(String id) {
        return tasks.get(id);
    }

    /**
     * 获取所有任务
     */
    public Collection<Task> getAllTasks() {
        return tasks.values();
    }

    /**
     * 获取根任务（没有依赖的任务）
     */
    public List<Task> getRootTasks() {
        return tasks.values().stream()
                .filter(t -> t.getDependencies().isEmpty())
                .toList();
    }

    /**
     * 校验计划结构，避免非法 DAG 进入执行阶段。
     */
    public ValidationResult validate() {
        List<ValidationIssue> issues = new ArrayList<>();
        if (tasks.isEmpty()) {
            issues.add(error(ValidationCode.EMPTY_PLAN, "计划没有任务"));
            return new ValidationResult(issues);
        }

        if (tasks.size() > MAX_TASK_COUNT) {
            issues.add(error(ValidationCode.TOO_MANY_TASKS,
                    "任务数 " + tasks.size() + " 超过上限 " + MAX_TASK_COUNT));
        }

        for (String duplicateTaskId : duplicateTaskIds) {
            issues.add(error(ValidationCode.DUPLICATE_TASK_ID,
                    "存在重复 task id: " + displayId(duplicateTaskId)));
        }

        for (Task task : tasks.values()) {
            String taskId = task.getId();
            if (isBlank(taskId) || isBlank(task.getDescription())) {
                issues.add(error(ValidationCode.EMPTY_TASK,
                        "任务 id 或描述为空: " + displayId(taskId)));
            }

            String description = task.getDescription() == null ? "" : task.getDescription().trim();
            if (description.length() > MAX_DESCRIPTION_LENGTH_WARNING) {
                issues.add(warning(ValidationCode.TASK_GRANULARITY,
                        "任务描述过长，建议拆细或收敛粒度: " + displayId(taskId)));
            }

            for (String depId : task.getDependencies()) {
                if (isBlank(depId)) {
                    issues.add(error(ValidationCode.ILLEGAL_DEPENDENCY,
                            displayId(taskId) + " 存在空依赖 id"));
                    continue;
                }
                if (Objects.equals(taskId, depId)) {
                    issues.add(error(ValidationCode.SELF_DEPENDENCY,
                            displayId(taskId) + " 不能依赖自身"));
                    continue;
                }
                if (!tasks.containsKey(depId)) {
                    issues.add(error(ValidationCode.ILLEGAL_DEPENDENCY,
                            displayId(taskId) + " 依赖不存在的任务 " + displayId(depId)));
                }
            }
        }

        if (getRootTasks().isEmpty()) {
            issues.add(error(ValidationCode.NO_ROOT_TASK, "计划没有无依赖的起点任务"));
        }

        if (hasCycle()) {
            issues.add(error(ValidationCode.CYCLE_DEPENDENCY, "计划中存在循环依赖"));
        }

        return new ValidationResult(issues);
    }

    /**
     * 获取可执行的任务（依赖都已完成）
     */
    public List<Task> getExecutableTasks() {
        return tasks.values().stream()
                .filter(t -> t.isExecutable(tasks))
                .toList();
    }

    /**
     * 计算拓扑排序执行顺序
     */
    public boolean computeExecutionOrder() {
        executionOrder.clear();
        Set<String> visited = new HashSet<>();
        Set<String> visiting = new HashSet<>();

        for (Task task : tasks.values()) {
            if (!visited.contains(task.getId())) {
                if (!topologicalSort(task, visited, visiting)) {
                    return false;  // 有环
                }
            }
        }

        return true;
    }

    private boolean topologicalSort(Task task, Set<String> visited, Set<String> visiting) {
        String id = task.getId();

        if (visiting.contains(id)) {
            return false;  // 有环
        }
        if (visited.contains(id)) {
            return true;
        }

        visiting.add(id);

        for (String depId : task.getDependencies()) {
            Task dep = tasks.get(depId);
            if (dep != null) {
                if (!topologicalSort(dep, visited, visiting)) {
                    return false;
                }
            }
        }

        visiting.remove(id);
        visited.add(id);
        executionOrder.add(id);
        return true;
    }

    /**
     * 获取执行顺序
     */
    public List<String> getExecutionOrder() {
        if (executionOrder.isEmpty()) {
            computeExecutionOrder();
        }
        return new ArrayList<>(executionOrder);
    }

    /**
     * 获取执行进度
     */
    public double getProgress() {
        if (tasks.isEmpty()) return 1.0;
        long completed = tasks.values().stream()
                .filter(t -> t.getStatus() == Task.TaskStatus.COMPLETED)
                .count();
        return (double) completed / tasks.size();
    }

    /**
     * 是否全部完成
     */
    public boolean isAllCompleted() {
        return tasks.values().stream()
                .allMatch(t -> t.getStatus() == Task.TaskStatus.COMPLETED);
    }

    /**
     * 是否有失败任务
     */
    public boolean hasFailed() {
        return tasks.values().stream()
                .anyMatch(t -> t.getStatus() == Task.TaskStatus.FAILED);
    }

    /**
     * 标记开始执行
     */
    public void markStarted() {
        this.status = PlanStatus.RUNNING;
        this.startTime = System.currentTimeMillis();
    }

    /**
     * 标记完成
     */
    public void markCompleted() {
        this.status = PlanStatus.COMPLETED;
        this.endTime = System.currentTimeMillis();
    }

    /**
     * 标记失败
     */
    public void markFailed() {
        this.status = PlanStatus.FAILED;
        this.endTime = System.currentTimeMillis();
    }

    /**
     * 获取总耗时
     */
    public long getDuration() {
        if (startTime == 0) return 0;
        if (endTime == 0) return System.currentTimeMillis() - startTime;
        return endTime - startTime;
    }

    /**
     * 可视化计划
     */
    public String visualize() {
        StringBuilder sb = new StringBuilder();
        sb.append('╔').append("═".repeat(PLAN_BOX_INNER_COLUMNS)).append("╗\n");
        appendWrappedBoxLine(sb, "  执行计划: " + goal, "            ");
        sb.append('╠').append("═".repeat(PLAN_BOX_INNER_COLUMNS)).append("╣\n");

        List<String> order = getExecutionOrder();
        for (int i = 0; i < order.size(); i++) {
            String taskId = order.get(i);
            Task task = tasks.get(taskId);
            String statusIcon = getStatusIcon(task.getStatus());
            String deps = task.getDependencies().isEmpty() ? "无" :
                    String.join(",", task.getDependencies());

            appendWrappedBoxLine(sb,
                    "  " + (i + 1) + ". " + statusIcon + " " + task.getId() + " [" + task.getType() + "]",
                    "     ");
            appendWrappedBoxLine(sb, "     依赖: " + deps, "           ");
            appendWrappedBoxLine(sb, "     " + task.getDescription(), "     ");
        }

        sb.append('╚').append("═".repeat(PLAN_BOX_INNER_COLUMNS)).append("╝\n");
        sb.append(String.format("   进度: %.0f%% | 状态: %s%n",
                getProgress() * 100, status));

        return sb.toString();
    }

    private static void appendWrappedBoxLine(StringBuilder sb, String content, String continuationIndent) {
        String compatible = TerminalGlyphs.compatibleText(content == null ? "" : content);
        String normalized = compatible.replace('\r', ' ').replace('\n', ' ');
        String remaining = normalized;
        boolean firstLine = true;
        do {
            String prefix = firstLine ? "" : continuationIndent;
            int available = PLAN_BOX_INNER_COLUMNS - columnWidth(prefix);
            String part = takeColumns(remaining, Math.max(1, available));
            appendBoxLine(sb, prefix + part);
            remaining = remaining.substring(part.length()).stripLeading();
            firstLine = false;
        } while (!remaining.isEmpty());
    }

    private static void appendBoxLine(StringBuilder sb, String content) {
        String compatible = TerminalGlyphs.compatibleText(content == null ? "" : content);
        int width = columnWidth(compatible);
        sb.append('║').append(compatible)
                .append(" ".repeat(Math.max(0, PLAN_BOX_INNER_COLUMNS - width)))
                .append("║\n");
    }

    private static String takeColumns(String text, int maxColumns) {
        AttributedString attributed = new AttributedString(text);
        if (attributed.columnLength() <= maxColumns) {
            return text;
        }
        String candidate = attributed.columnSubSequence(0, maxColumns).toString();
        int wordBoundary = candidate.lastIndexOf(' ');
        if (wordBoundary > candidate.length() / 2) {
            return candidate.substring(0, wordBoundary);
        }
        return candidate;
    }

    private static int columnWidth(String text) {
        return new AttributedString(text == null ? "" : text).columnLength();
    }

    /**
     * 默认折叠展示，避免完整 DAG 占满终端。
     */
    public String summarize() {
        List<List<Task>> batches = getExecutionBatches();
        List<Task> readyTasks = getExecutableTasks();
        StringBuilder sb = new StringBuilder();
        sb.append("📋 计划摘要\n");
        sb.append("   - 目标: ").append(compactGoal(goal, 48)).append('\n');
        sb.append("   - 任务数: ").append(tasks.size())
                .append(" | 并行批次: ").append(batches.size())
                .append(" | 当前可执行: ").append(readyTasks.size())
                .append(" | 状态: ").append(status).append('\n');

        if (!batches.isEmpty()) {
            sb.append("   - 首批执行: ").append(formatTaskList(batches.get(0), 5)).append('\n');
            if (batches.size() > 1) {
                sb.append("   - 最终收敛: ")
                        .append(formatTaskList(batches.get(batches.size() - 1), 5))
                        .append('\n');
            }
        }

        return sb.toString();
    }

    public String formatValidationReport() {
        ValidationResult result = validate();
        StringBuilder sb = new StringBuilder();
        if (result.isValid()) {
            sb.append("🧪 规划校验: 通过");
            if (!result.warnings().isEmpty()) {
                sb.append("（").append(result.warnings().size()).append(" 个 warning）");
            }
            sb.append('\n');
        } else {
            sb.append("🧪 规划校验: 失败")
                    .append("（error: ").append(result.errors().size())
                    .append(", warning: ").append(result.warnings().size())
                    .append("）\n");
        }

        for (ValidationIssue issue : result.issues()) {
            sb.append("   - ")
                    .append(issue.severity())
                    .append(" ")
                    .append(issue.code())
                    .append(": ")
                    .append(issue.message())
                    .append('\n');
        }
        return sb.toString();
    }

    public String toMermaidMarkdown() {
        return "```mermaid\n" + toMermaidDag() + "```\n";
    }

    public String toMermaidDag() {
        StringBuilder sb = new StringBuilder();
        sb.append("flowchart TD\n");

        if (tasks.isEmpty()) {
            sb.append("    empty[\"empty plan<br/>")
                    .append(escapeMermaidLabel(status.name()))
                    .append("\"]\n");
            return sb.toString();
        }

        Map<String, String> nodeIds = new LinkedHashMap<>();
        int index = 1;
        for (Task task : tasks.values()) {
            nodeIds.put(task.getId(), "t" + index++);
        }

        for (Task task : tasks.values()) {
            sb.append("    ")
                    .append(nodeIds.get(task.getId()))
                    .append("[\"")
                    .append(escapeMermaidLabel(formatMermaidNodeLabel(task)))
                    .append("\"]\n");
        }

        Map<String, String> missingNodeIds = new LinkedHashMap<>();
        Set<String> edges = new LinkedHashSet<>();
        int missingIndex = 1;
        for (Task task : tasks.values()) {
            String toNode = nodeIds.get(task.getId());
            for (String depId : task.getDependencies()) {
                String fromNode = nodeIds.get(depId);
                String arrow = " --> ";
                if (fromNode == null) {
                    fromNode = missingNodeIds.get(depId);
                    if (fromNode == null) {
                        fromNode = "missing_" + missingIndex++;
                        missingNodeIds.put(depId, fromNode);
                    }
                    arrow = " -.-> ";
                }
                edges.add("    " + fromNode + arrow + toNode + "\n");
            }
        }

        for (Map.Entry<String, String> entry : missingNodeIds.entrySet()) {
            sb.append("    ")
                    .append(entry.getValue())
                    .append("[\"missing: ")
                    .append(escapeMermaidLabel(displayId(entry.getKey())))
                    .append("\"]\n");
        }

        if (edges.isEmpty()) {
            sb.append("    %% no dependencies\n");
        } else {
            for (String edge : edges) {
                sb.append(edge);
            }
        }

        return sb.toString();
    }

    public List<List<Task>> getExecutionBatches() {
        if (tasks.isEmpty()) {
            return List.of();
        }

        Map<String, Task> remaining = new LinkedHashMap<>(tasks);
        Set<String> completed = new HashSet<>();
        List<List<Task>> batches = new ArrayList<>();

        while (!remaining.isEmpty()) {
            List<Task> batch = remaining.values().stream()
                    .filter(task -> completed.containsAll(task.getDependencies()))
                    .toList();

            if (batch.isEmpty()) {
                break;
            }

            batches.add(batch);
            for (Task task : batch) {
                remaining.remove(task.getId());
                completed.add(task.getId());
            }
        }

        return batches;
    }

    private String compactGoal(String rawGoal, int maxLength) {
        String singleLineGoal = rawGoal
                .replace("\r\n", " ")
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
                .replaceAll(" {2,}", " ");
        if (singleLineGoal.length() <= maxLength) {
            return singleLineGoal;
        }
        return singleLineGoal.substring(0, maxLength - 3) + "...";
    }

    private String formatTaskList(List<Task> batch, int limit) {
        if (batch.isEmpty()) {
            return "无";
        }

        List<String> taskIds = batch.stream()
                .map(Task::getId)
                .toList();

        if (taskIds.size() <= limit) {
            return String.join(", ", taskIds);
        }

        return String.join(", ", taskIds.subList(0, limit)) + " 等 " + taskIds.size() + " 个任务";
    }

    private ValidationIssue error(ValidationCode code, String message) {
        return new ValidationIssue(ValidationSeverity.ERROR, code, message);
    }

    private ValidationIssue warning(ValidationCode code, String message) {
        return new ValidationIssue(ValidationSeverity.WARNING, code, message);
    }

    private boolean hasCycle() {
        Set<String> visited = new HashSet<>();
        Set<String> visiting = new HashSet<>();
        for (Task task : tasks.values()) {
            if (containsCycle(task.getId(), visited, visiting)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsCycle(String taskId, Set<String> visited, Set<String> visiting) {
        if (isBlank(taskId) || !tasks.containsKey(taskId)) {
            return false;
        }
        if (visiting.contains(taskId)) {
            return true;
        }
        if (visited.contains(taskId)) {
            return false;
        }

        visiting.add(taskId);
        Task task = tasks.get(taskId);
        for (String depId : task.getDependencies()) {
            if (containsCycle(depId, visited, visiting)) {
                return true;
            }
        }
        visiting.remove(taskId);
        visited.add(taskId);
        return false;
    }

    private String formatMermaidNodeLabel(Task task) {
        return displayId(task.getId())
                + "<br/>" + task.getStatus() + " / " + task.getType()
                + "<br/>" + compactGoal(task.getDescription() == null ? "" : task.getDescription(), 44);
    }

    private String escapeMermaidLabel(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("[", "&#91;")
                .replace("]", "&#93;");
    }

    private String displayId(String id) {
        return isBlank(id) ? "<empty>" : id;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String getStatusIcon(Task.TaskStatus status) {
        return switch (status) {
            case PENDING -> "⏳";
            case RUNNING -> "▶️";
            case COMPLETED -> "✅";
            case FAILED -> "❌";
            case SKIPPED -> "⏭️";
        };
    }

    @Override
    public String toString() {
        return String.format("ExecutionPlan[%s: %s] (%d tasks, %s)",
                id, goal, tasks.size(), status);
    }
}
