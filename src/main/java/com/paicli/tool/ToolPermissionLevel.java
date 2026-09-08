package com.paicli.tool;

public enum ToolPermissionLevel {
    READ_ONLY("read-only"),
    WRITE("write"),
    BROWSER_SENSITIVE("browser-sensitive"),
    EXTERNAL_SIDE_EFFECT("external-side-effect");

    private final String id;

    ToolPermissionLevel(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }
}
