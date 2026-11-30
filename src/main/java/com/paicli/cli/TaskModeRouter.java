package com.paicli.cli;

import java.util.Locale;
import java.util.regex.Pattern;

/** Pure, opt-in task routing. No model calls, tool execution or mutable mode state. */
public final class TaskModeRouter {
    public static final String VERSION = "T8-rule-v1";
    public static final String AUTO_PROPERTY = "paicli.routing.auto";
    public enum Mode { REACT, PLAN, TEAM }
    public record Decision(Mode mode, String reason, String ruleVersion,
                           int inputCharacters, int actionCategories) { }

    /** CLI-local one-shot selection; the most recent explicit selection wins. */
    public static final class Selection {
        private Mode pending;
        public void select(Mode mode) { pending = mode; }
        public boolean hasPending() { return pending != null; }
        public Mode pending() { return pending; }
        public void clear() { pending = null; }
        public Decision consume(String input, Mode explicit, boolean automatic) {
            Mode selected = pending;
            clear();
            return decide(input, explicit, selected, automatic);
        }
    }

    private static final Pattern TEAM = Pattern.compile(
            "多智能体|团队协作|不同角色|另一个审查者|分别由三个角色|不同执行者|独立规划者|两名执行者"
            + "|separate agents|another reviewer|independent (planner|worker|reviewer)"
            + "|规划者.*执行者.*(审查者|检查者)|planner.*worker.*reviewer");
    private static final Pattern DEPENDENCY = Pattern.compile(
            "先.*(再|然后|接着)|后.*再|根据|\\b(first|then|before|after|finally)\\b");
    private static final Pattern[] ACTIONS = {
            Pattern.compile("读取|分析|定位|复现|收集|\\b(inspect|read|reproduc\\w*)\\b"),
            Pattern.compile("修改|修复|实现|升级|迁移|生成|更新|\\b(patch|fix|implement\\w*)\\b"),
            Pattern.compile("测试|验证|检查|编译|复核|\\b(test\\w*|verify|check|compil\\w*)\\b"),
            Pattern.compile("文档|\\bdocument\\w*\\b")
    };

    private TaskModeRouter() { }

    /** Explicit current command wins over pending one-shot mode, then opt-in rules. */
    public static Decision decide(String input, Mode explicit, Mode pending, boolean automatic) {
        String text = input == null ? "" : input.toLowerCase(Locale.ROOT);
        int actions = 0;
        for (Pattern action : ACTIONS) {
            if (action.matcher(text).find()) actions++;
        }
        if (explicit != null) return decision(explicit, "explicit-command", text, actions);
        if (pending != null) return decision(pending, "pending-one-shot", text, actions);
        if (!automatic) return decision(Mode.REACT, "auto-disabled", text, actions);
        if (TEAM.matcher(text).find()) return decision(Mode.TEAM, "independent-role-collaboration", text, actions);
        if (actions >= 2 && DEPENDENCY.matcher(text).find()) {
            return decision(Mode.PLAN, "dependent-multiple-actions", text, actions);
        }
        return decision(Mode.REACT, "simple-or-no-explicit-dependency", text, actions);
    }

    private static Decision decision(Mode mode, String reason, String text, int actions) {
        return new Decision(mode, reason, VERSION, text.length(), actions);
    }
}
