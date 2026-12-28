package com.paicli.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.paicli.config.PaiCliConfig;
import com.paicli.llm.LlmClient;
import com.paicli.llm.LlmClientFactory;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

/** An immutable, explicitly authorized client pool for one interactive Team run. */
final class TeamModelRouting {
    enum Tier { STANDARD, EXPERT }
    private enum Level { LOW, MEDIUM, HIGH }

    record Target(String alias, LlmClient client, Tier tier) {
        TeamRunBudget.ModelIdentity usageIdentity() {
            return new TeamRunBudget.ModelIdentity(alias, client.getProviderName(), client.getModelName());
        }
    }

    record Assignment(Target worker, Target reviewer, String acceptance) {}
    record Plan(Map<String, Assignment> assignments, Target finalReviewer) {}

    private final Map<String, Target> targets;

    private TeamModelRouting(Map<String, Target> targets) {
        this.targets = Collections.unmodifiableMap(targets);
    }

    static TeamModelRouting fromConfig(PaiCliConfig config, LlmClient planner) {
        return resolve(config.getTeamModels(), planner,
                (provider, model) -> LlmClientFactory.createExplicitModel(provider, model, config));
    }

    static TeamModelRouting resolve(PaiCliConfig.TeamModels config, LlmClient planner,
                                    BiFunction<String, String, LlmClient> create) {
        if (config == null || !config.enabled()) return null;
        if (config.aliases() == null || config.aliases().isEmpty() || config.aliases().size() > 16) {
            throw invalid("需显式配置 1 至 16 个别名");
        }
        if (planner.maxContextWindow() < 1024) throw invalid("Planner 窗口过小");
        Map<String, Target> targets = new LinkedHashMap<>();
        for (var entry : config.aliases().entrySet()) {
            String alias = entry.getKey();
            PaiCliConfig.TeamModel spec = entry.getValue();
            if (alias == null || !alias.matches("[a-z][a-z0-9_-]{0,31}") || alias.equals("planner")
                    || spec == null || spec.provider() == null || spec.provider().isBlank()
                    || spec.model() == null || spec.model().isBlank() || spec.model().equalsIgnoreCase("auto")) {
                throw invalid("别名和固定供应商、模型必须有效");
            }
            Tier tier = switch (spec.tier() == null ? "" : spec.tier()) {
                case "standard" -> Tier.STANDARD;
                case "expert" -> Tier.EXPERT;
                default -> throw invalid("别名 " + alias + " 需配置 standard 或 expert");
            };
            String provider = LlmClientFactory.normalizeProvider(spec.provider());
            if (!provider.equals(planner.getProviderName()) && !spec.allowCrossProvider()) {
                throw invalid("别名 " + alias + " 缺少跨供应商授权");
            }
            LlmClient client = create.apply(spec.provider(), spec.model());
            if (client == null || !provider.equals(client.getProviderName())
                    || !spec.model().equals(client.getModelName()) || client.maxContextWindow() < 1024) {
                throw invalid("别名 " + alias + " 无法解析为授权客户端");
            }
            targets.put(alias, new Target(alias, client, tier));
        }
        if (targets.values().stream().noneMatch(target -> target.client().supportsTools())) {
            throw invalid("至少需要一个支持工具调用的别名");
        }
        return new TeamModelRouting(targets);
    }

    String instructions() {
        String choices = String.join("\n", targets.values().stream().map(target ->
                "- %s tier=%s tools=%s images=%s window=%d".formatted(target.alias(),
                        target.tier().name().toLowerCase(Locale.ROOT), target.client().supportsTools(),
                        target.client().supportsImageInput(), target.client().maxContextWindow())).toList());
        return """
                请仅返回一个 JSON 对象，使用 steps 数组和顶层 finalReviewerAlias。
                每个步骤保留 id、description、type、dependencies，并提供 complexity、risk
                （均为 low、medium、high 之一）、workerAlias、reviewerAlias 和一条可核验的 acceptance。
                授权别名如下。选 Worker 和步骤 Reviewer 时必须支持工具调用。
                如果某步 complexity 或 risk 为 high，该步须选择 expert。
                任何步骤为 high 时，finalReviewerAlias 也须为 expert。最终审查仅使用执行证据。
                """ + choices;
    }

    Plan validate(JsonNode root, List<AgentOrchestrator.ExecutionStep> steps) {
        JsonNode nodes = root.path("steps");
        if (!nodes.isArray() || nodes.isEmpty() || nodes.size() > 64 || nodes.size() != steps.size()) {
            throw invalid("计划需要 1 至 64 个步骤");
        }
        Map<String, Assignment> assignments = new LinkedHashMap<>();
        var ids = new java.util.HashSet<String>();
        boolean expert = false;
        for (int i = 0; i < nodes.size(); i++) {
            JsonNode node = nodes.get(i);
            if (!ids.add(requiredText(node, "id")) || !node.path("dependencies").isArray()) {
                throw invalid("步骤编号或依赖无效");
            }
            requiredText(node, "description");
            requiredText(node, "type");
            Level complexity = level(node, "complexity");
            Level risk = level(node, "risk");
            Tier minimum = complexity == Level.HIGH || risk == Level.HIGH ? Tier.EXPERT : Tier.STANDARD;
            expert |= minimum == Tier.EXPERT;
            assignments.put(steps.get(i).id(), new Assignment(
                    target(node, "workerAlias", minimum, true),
                    target(node, "reviewerAlias", minimum, true),
                    requiredText(node, "acceptance")));
        }
        for (JsonNode node : nodes) {
            for (JsonNode dependency : node.path("dependencies")) {
                if (!dependency.isTextual() || !ids.contains(dependency.textValue())) {
                    throw invalid("计划包含未知依赖");
                }
            }
        }
        var completed = new java.util.HashSet<String>();
        while (completed.size() < steps.size()) {
            int before = completed.size();
            for (var step : steps) {
                if (completed.containsAll(step.dependencies())) completed.add(step.id());
            }
            if (completed.size() == before) throw invalid("计划包含依赖环");
        }
        return new Plan(Map.copyOf(assignments),
                target(root, "finalReviewerAlias", expert ? Tier.EXPERT : Tier.STANDARD, false));
    }

    Target largerWindow(Target current, int toolWindow) {
        return targets.values().stream()
                .filter(target -> target.tier().compareTo(current.tier()) >= 0 && target.client().supportsTools())
                .filter(target -> target.client().getProviderName().equals(current.client().getProviderName()))
                .filter(target -> Math.min(target.client().maxContextWindow(), toolWindow)
                        > Math.min(current.client().maxContextWindow(), toolWindow))
                .min(Comparator.comparingInt((Target target) -> target.client().maxContextWindow())
                        .thenComparing(Target::alias)).orElse(null);
    }

    private Target target(JsonNode node, String field, Tier minimum, boolean toolsRequired) {
        Target target = targets.get(requiredText(node, field));
        if (target == null || target.tier().compareTo(minimum) < 0
                || (toolsRequired && !target.client().supportsTools())) {
            throw invalid(field + " 需要已授权且能力匹配的别名");
        }
        return target;
    }

    private static Level level(JsonNode node, String field) {
        return switch (requiredText(node, field)) {
            case "low" -> Level.LOW;
            case "medium" -> Level.MEDIUM;
            case "high" -> Level.HIGH;
            default -> throw invalid(field + " 需要 low、medium 或 high");
        };
    }

    private static String requiredText(JsonNode node, String field) {
        String value = node.path(field).textValue();
        if (value == null || value.isBlank() || value.length() > 1000) throw invalid(field + " 无效");
        return value;
    }

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Team 模型路由：" + reason);
    }
}
