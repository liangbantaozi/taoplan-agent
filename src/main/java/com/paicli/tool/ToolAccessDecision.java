package com.paicli.tool;

public record ToolAccessDecision(boolean allowed, ToolPermissionLevel permissionLevel, String reason) {
    public static ToolAccessDecision allow(ToolPermissionLevel permissionLevel) {
        return new ToolAccessDecision(true, permissionLevel, null);
    }

    public static ToolAccessDecision deny(ToolPermissionLevel permissionLevel, String reason) {
        return new ToolAccessDecision(false, permissionLevel, reason);
    }
}
