package com.paicli.tool;

import java.util.Locale;

/**
 * Per-call tool access context. ReAct / Plan use unrestricted access; Team SubAgent
 * calls attach their role so ToolRegistry can filter exposure and enforce policy.
 */
public record ToolAccessContext(String roleName) {
    private static final ToolAccessContext UNRESTRICTED = new ToolAccessContext("");

    public static ToolAccessContext unrestricted() {
        return UNRESTRICTED;
    }

    public static ToolAccessContext role(String roleName) {
        if (roleName == null || roleName.isBlank()) {
            return UNRESTRICTED;
        }
        return new ToolAccessContext(roleName.trim().toUpperCase(Locale.ROOT));
    }

    public boolean isUnrestricted() {
        return roleName == null || roleName.isBlank();
    }
}
