package com.paicli.eval;

public enum EvalBackend {
    MOCK("mock"), LIVE("live");

    private final String id;
    EvalBackend(String id) { this.id = id; }
    public String id() { return id; }

    public static EvalBackend parse(String value) {
        for (EvalBackend backend : values()) {
            if (backend.id.equalsIgnoreCase(value)) return backend;
        }
        throw new IllegalArgumentException("unsupported evaluation backend: " + value);
    }
}
