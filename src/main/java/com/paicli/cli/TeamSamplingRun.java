package com.paicli.cli;

import com.paicli.agent.TeamRunBudget;
import com.paicli.llm.LlmClient;
import com.paicli.mcp.McpServerManager;
import com.paicli.mcp.sampling.McpSampling;
import com.paicli.runtime.CancellationContext;
import com.paicli.runtime.CancellationToken;

import java.util.function.Function;

/** CLI Team 任务和同一任务内的反向请求使用同一份预算。 */
final class TeamSamplingRun implements McpSampling.Run {
    private final LlmClient model;
    private final TeamRunBudget budget;
    private final CancellationToken cancellation;
    private boolean open = true;

    private TeamSamplingRun(LlmClient model, TeamRunBudget budget) {
        this.model = model;
        this.budget = budget;
        cancellation = CancellationContext.current();
    }

    static String execute(McpServerManager manager, LlmClient model, boolean interactive,
                          McpSampling.Confirmation confirm, Function<TeamRunBudget, String> task) {
        TeamRunBudget budget = TeamRunBudget.fromSystemProperties();
        if (!interactive || !model.supportsSampling() || manager.servers().stream().noneMatch(server ->
                server.config().isStdio() && server.config().isSampling() && !server.config().isDisabled())) {
            return task.apply(budget);
        }
        budget.requireMeteredResponses();
        TeamSamplingRun run = new TeamSamplingRun(model, budget);
        McpSampling sampling = new McpSampling(name -> run.active() ? run : null, confirm);
        try {
            manager.setSampling(sampling);
            return task.apply(budget);
        } finally {
            run.end();
            manager.clearSampling(sampling);
        }
    }

    private synchronized void end() { open = false; }
    public LlmClient model() { return model; }
    public synchronized boolean active() {
        return open && (cancellation == null || !cancellation.isCancelled()) && budget.checkWithinBudget();
    }
    public synchronized boolean reserveCall() { return active() && budget.tryReserveLlmCall(); }
    public boolean recordUsage(LlmClient.ChatResponse response) { return budget.recordLlmResponse(response); }
    public void unknownUsage() { budget.stopForUnknownUsage(); }
}
