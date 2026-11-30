package com.paicli.eval;

public enum EvalMode {
    REACT("react"), PLAN("plan"), TEAM("team"), REVIEW("review");

    private final String id;

    EvalMode(String id) { this.id = id; }

    public String id() { return id; }

    public static EvalMode parse(String value) {
        for (EvalMode mode : values()) {
            if (mode.id.equalsIgnoreCase(value)) return mode;
        }
        throw new IllegalArgumentException("unknown eval mode: " + value);
    }
}
