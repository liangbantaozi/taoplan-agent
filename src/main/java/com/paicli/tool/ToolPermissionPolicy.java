package com.paicli.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.mcp.protocol.McpToolDescriptor;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class ToolPermissionPolicy {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> READ_ONLY_BUILT_INS = Set.of(
            "read_file", "list_dir", "glob_files", "grep_code", "search_code",
            "web_search", "web_fetch", "browser_status", "load_skill"
    );
    private static final Set<String> PR_REVIEWER_LOCAL_READ_ONLY_BUILT_INS = Set.of(
            "read_file", "list_dir", "glob_files", "grep_code", "search_code", "load_skill"
    );
    private static final Set<String> WRITE_BUILT_INS = Set.of(
            "write_file", "create_project", "revert_turn", "save_memory"
    );
    private static final Set<String> BROWSER_BUILT_INS = Set.of(
            "browser_connect", "browser_disconnect"
    );
    private static final Set<String> READ_ONLY_MCP_VERBS = Set.of(
            "read", "list", "get", "search", "fetch", "query", "find", "show",
            "describe", "inspect", "status", "snapshot", "screenshot"
    );
    private static final Set<String> WRITE_MCP_VERBS = Set.of(
            "write", "create", "update", "delete", "remove", "patch", "edit",
            "apply", "save", "commit", "push", "upload", "mkdir", "move", "rename"
    );
    private static final Set<String> EXTERNAL_SIDE_EFFECT_VERBS = Set.of(
            "execute", "run", "shell", "send", "post", "publish", "deploy",
            "order", "trade", "buy", "sell", "transfer", "pay", "merge"
    );
    private static final Set<String> BROWSER_VERBS = Set.of(
            "navigate", "click", "fill", "type", "select", "close", "evaluate",
            "press", "hover", "drag", "upload_file", "new_page"
    );
    private static final Pattern REVIEWER_TEST_COMMAND = Pattern.compile(
            "^\\s*(?:" +
                    "(?:\\./)?mvnw?\\s+test|" +
                    "(?:\\./)?gradlew\\s+test|gradle\\s+test|" +
                    "npm\\s+test|pnpm\\s+test|yarn\\s+test|" +
                    "pytest(?:\\s|$)|python3?\\s+-m\\s+pytest|" +
                    "javac\\s+(?:-version|--version)" +
                    ")(?:\\s|$).*",
            Pattern.CASE_INSENSITIVE);

    private ToolPermissionPolicy() {
    }

    public static ToolPermissionLevel classifyBuiltIn(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        if (READ_ONLY_BUILT_INS.contains(toolName)) {
            return ToolPermissionLevel.READ_ONLY;
        }
        if (WRITE_BUILT_INS.contains(toolName)) {
            return ToolPermissionLevel.WRITE;
        }
        if (BROWSER_BUILT_INS.contains(toolName)) {
            return ToolPermissionLevel.BROWSER_SENSITIVE;
        }
        if ("execute_command".equals(toolName)) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        if (toolName.startsWith("mcp__")) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        return ToolPermissionLevel.READ_ONLY;
    }

    public static ToolPermissionLevel classifyMcp(McpToolDescriptor descriptor) {
        ToolPermissionLevel baseline = classifyMcpByName(descriptor);
        if (baseline != ToolPermissionLevel.READ_ONLY || descriptor.annotations() == null) {
            return baseline;
        }
        JsonNode hints = descriptor.annotations();
        if (hints.path("openWorldHint").isBoolean() && hints.path("openWorldHint").booleanValue()) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        if ((hints.path("destructiveHint").isBoolean() && hints.path("destructiveHint").booleanValue())
                || (hints.path("readOnlyHint").isBoolean() && !hints.path("readOnlyHint").booleanValue())) {
            return ToolPermissionLevel.WRITE;
        }
        return baseline;
    }

    private static ToolPermissionLevel classifyMcpByName(McpToolDescriptor descriptor) {
        if (descriptor == null) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        String server = normalize(descriptor.serverName());
        String name = normalize(descriptor.name());
        String description = normalize(descriptor.description());
        String haystack = server + " " + name + " " + description;

        if (name.equals("list_resources") || name.equals("read_resource")) {
            return ToolPermissionLevel.READ_ONLY;
        }
        if (containsAny(haystack, "chrome-devtools", "browser", "playwright", "page", "tab")
                || containsVerb(name, BROWSER_VERBS)) {
            return ToolPermissionLevel.BROWSER_SENSITIVE;
        }
        if ((containsVerb(name, WRITE_MCP_VERBS) || containsVerb(name, EXTERNAL_SIDE_EFFECT_VERBS))
                && containsAny(name, "issue", "pull_request", "email", "message", "ticket",
                "calendar", "event", "order", "trade")) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        if (containsVerb(name, EXTERNAL_SIDE_EFFECT_VERBS)
                || containsAny(description, "send ", "publish ", "deploy ", "payment", "trade", "order")) {
            return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
        }
        if (containsVerb(name, WRITE_MCP_VERBS)) {
            return ToolPermissionLevel.WRITE;
        }
        if (containsVerb(name, READ_ONLY_MCP_VERBS)) {
            return ToolPermissionLevel.READ_ONLY;
        }
        return ToolPermissionLevel.EXTERNAL_SIDE_EFFECT;
    }

    public static ToolAccessDecision check(ToolAccessContext context, String toolName,
                                           String argumentsJson, ToolPermissionLevel permissionLevel) {
        ToolAccessContext effective = context == null ? ToolAccessContext.unrestricted() : context;
        ToolPermissionLevel level = permissionLevel == null ? classifyBuiltIn(toolName) : permissionLevel;
        if (effective.isUnrestricted()) {
            return ToolAccessDecision.allow(level);
        }
        String role = effective.roleName();
        if ("WORKER".equals(role)) {
            return ToolAccessDecision.allow(level);
        }
        if ("PLANNER".equals(role)) {
            return isPlannerAllowed(toolName, level)
                    ? ToolAccessDecision.allow(level)
                    : ToolAccessDecision.deny(level, "PLANNER 不允许调用 " + toolName + " (" + level.id() + ")");
        }
        if ("REVIEWER".equals(role)) {
            return isReviewerAllowed(toolName, argumentsJson, level)
                    ? ToolAccessDecision.allow(level)
                    : ToolAccessDecision.deny(level, "REVIEWER 不允许调用 " + toolName + " (" + level.id() + ")");
        }
        if ("PR_REVIEWER".equals(role)) {
            return isPrReviewerAllowed(toolName, level)
                    ? ToolAccessDecision.allow(level)
                    : ToolAccessDecision.deny(level, "PR_REVIEWER 不允许调用 " + toolName + " (" + level.id() + ")");
        }
        return ToolAccessDecision.deny(level, role + " 未配置工具权限");
    }

    public static boolean canExpose(ToolAccessContext context, String toolName, ToolPermissionLevel permissionLevel) {
        ToolAccessContext effective = context == null ? ToolAccessContext.unrestricted() : context;
        if (effective.isUnrestricted() || "WORKER".equals(effective.roleName())) {
            return true;
        }
        if ("REVIEWER".equals(effective.roleName()) && "execute_command".equals(toolName)) {
            return true;
        }
        return check(effective, toolName, "{}", permissionLevel).allowed();
    }

    private static boolean isPlannerAllowed(String toolName, ToolPermissionLevel level) {
        return level == ToolPermissionLevel.READ_ONLY
                && !"browser_status".equals(toolName)
                && !"save_memory".equals(toolName);
    }

    private static boolean isReviewerAllowed(String toolName, String argumentsJson, ToolPermissionLevel level) {
        if ("execute_command".equals(toolName)) {
            return isReviewerTestCommand(argumentsJson);
        }
        return level == ToolPermissionLevel.READ_ONLY
                && !"save_memory".equals(toolName);
    }

    private static boolean isPrReviewerAllowed(String toolName, ToolPermissionLevel level) {
        return toolName != null && level == ToolPermissionLevel.READ_ONLY
                && PR_REVIEWER_LOCAL_READ_ONLY_BUILT_INS.contains(toolName);
    }

    static boolean isReviewerTestCommand(String argumentsJson) {
        try {
            JsonNode root = MAPPER.readTree(argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson);
            String command = root.path("command").asText("");
            return REVIEWER_TEST_COMMAND.matcher(command).matches();
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean containsVerb(String normalizedName, Set<String> verbs) {
        String name = normalizedName == null ? "" : normalizedName;
        for (String verb : verbs) {
            if (name.equals(verb) || name.startsWith(verb + "_") || name.startsWith(verb + "-")
                    || name.endsWith("_" + verb) || name.endsWith("-" + verb)
                    || name.contains("_" + verb + "_") || name.contains("-" + verb + "-")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String value, String... needles) {
        String haystack = value == null ? "" : value;
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
    }
}
