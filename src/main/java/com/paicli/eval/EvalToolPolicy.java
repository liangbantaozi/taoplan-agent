package com.paicli.eval;

import java.util.Set;

public enum EvalToolPolicy {
    MOCK_CASE(Set.of("read_file", "write_file", "execute_command")),
    /** Local, workspace-confined, read-only discovery; no subprocess, network or index tools. */
    READ_ONLY_LIVE(Set.of("read_file", "list_dir", "glob_files")),
    PUBLIC_SOLVE(Set.of("read_file", "list_dir", "glob_files", "write_file"));

    private final Set<String> allowedTools;
    EvalToolPolicy(Set<String> allowedTools) { this.allowedTools = allowedTools; }
    public boolean allows(String tool) { return allowedTools.contains(tool); }
    public Set<String> allowedTools() { return allowedTools; }
}
