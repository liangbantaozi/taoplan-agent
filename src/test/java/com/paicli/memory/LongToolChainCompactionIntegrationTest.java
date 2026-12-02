package com.paicli.memory;

import com.paicli.agent.Agent;
import com.paicli.agent.AgentMessage;
import com.paicli.agent.AgentRole;
import com.paicli.agent.PlanExecuteAgent;
import com.paicli.agent.SubAgent;
import com.paicli.llm.LlmClient;
import com.paicli.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 离线 8k 上下文窗口下的三模式（ReAct / Plan / Team SubAgent）长工具链压缩集成对照测试。
 */
class LongToolChainCompactionIntegrationTest {

    private static final String SUMMARY_SYSTEM_PROMPT = "你是一个对话摘要助手，只输出摘要本身，不输出元描述。";

    @Test
    void reactModeSingleTurnLongToolChainTriggersCompactionAndPreservesGoalAndPairing(@TempDir Path tempDir)
            throws Exception {
        withIsolatedStateDirs(tempDir, () -> {
            Path workspace = Files.createDirectories(tempDir.resolve("react-ws"));
            writeAsciiFile(workspace.resolve("f1.txt"), "FILE_ONE_", 12_000);
            writeAsciiFile(workspace.resolve("f2.txt"), "FILE_TWO_", 4_000);
            writeAsciiFile(workspace.resolve("f3.txt"), "FILE_THREE_", 4_000);
            writeAsciiFile(workspace.resolve("f4.txt"), "FILE_FOUR_", 14_000);

            Scripted8kLlmClient llm = new Scripted8kLlmClient(
                    List.of(
                            toolCallResponse("rc1", "read_file", "{\"path\":\"f1.txt\"}"),
                            toolCallResponse("rc2", "read_file", "{\"path\":\"f2.txt\"}"),
                            toolCallResponse("rc3", "read_file", "{\"path\":\"f3.txt\"}"),
                            toolCallResponse("rc4", "read_file", "{\"path\":\"f4.txt\"}"),
                            new LlmClient.ChatResponse("assistant", "REACT_DONE_OK", null, 50, 20)
                    ),
                    null,
                    req -> "REACT_SUMMARY_COMPACTED"
            );

            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(workspace.toString());
            Agent agent = new Agent(llm, registry);

            String answer = agent.run("GOAL_REACT_SENTINEL: 请依次读取 f1.txt 到 f4.txt 并汇总结论");

            assertTrue(answer.contains("REACT_DONE_OK"), "ReAct 应正常返回最终答案: " + answer);
            assertEquals(5, llm.mainRequests.size(), "4 轮工具调用 + 1 轮最终回答应产生 5 次主请求");

            // 每次主请求均满足 tool_call/tool_result 严格配对且保留原始任务目标哨兵
            for (int i = 0; i < llm.mainRequests.size(); i++) {
                List<LlmClient.Message> req = llm.mainRequests.get(i);
                assertStrictToolPairing(req, "ReAct main request #" + (i + 1));
                assertTrue(containsText(req, "GOAL_REACT_SENTINEL"),
                        "ReAct 第 " + (i + 1) + " 次主请求必须保留原始任务目标哨兵");
            }

            // 第 4 次主请求：已读完 f1/f2/f3，8k 窗口（trigger=5000）下由 Tier-1 裁剪 f1 降载，0 次摘要
            List<LlmClient.Message> req4 = llm.mainRequests.get(3);
            assertTrue(containsText(req4, "[已裁剪的历史工具输出"),
                    "第 4 次主请求应实证 Tier-1 确定性裁剪旧工具输出");
            assertEquals(0, llm.summaryCallsBeforeMainRequest.get(3),
                    "Tier-1 降载后低于 trigger 不应触发 LLM 摘要");

            // 第 5 次主请求：读完 f4 后 Tier-1 仍超阈值，应实证 Tier-2 单轮长工具链 LLM 摘要
            List<LlmClient.Message> req5 = llm.mainRequests.get(4);
            assertTrue(containsText(req5, "[已压缩的历史对话摘要]"),
                    "第 5 次主请求应实证 Tier-2 单轮长工具链摘要生效");
            assertTrue(containsText(req5, "REACT_SUMMARY_COMPACTED"));
            assertEquals(1, llm.historySummaryCalls.get(), "整个 ReAct 流程应触发 1 次历史摘要 LLM 调用");
        });
    }

    @Test
    void planModeSingleTaskLongToolChainTriggersCompactionAndPreservesGoalAndPairing(@TempDir Path tempDir)
            throws Exception {
        withIsolatedStateDirs(tempDir, () -> {
            Path workspace = Files.createDirectories(tempDir.resolve("plan-ws"));
            writeAsciiFile(workspace.resolve("p1.txt"), "PLAN_ONE_", 12_000);
            writeAsciiFile(workspace.resolve("p2.txt"), "PLAN_TWO_", 12_000);
            writeAsciiFile(workspace.resolve("p3.txt"), "PLAN_THREE_", 12_000);
            writeAsciiFile(workspace.resolve("p4.txt"), "PLAN_FOUR_", 12_000);

            String singleTaskPlanJson = """
                    {
                      "summary": "单任务多轮读取验证计划",
                      "tasks": [
                        {
                          "id": "task_1",
                          "description": "按顺序读取 p1.txt、p2.txt、p3.txt、p4.txt 并输出汇总",
                          "type": "FILE_READ",
                          "dependencies": []
                        }
                      ]
                    }
                    """;

            Scripted8kLlmClient llm = new Scripted8kLlmClient(
                    List.of(
                            toolCallResponse("pc1", "read_file", "{\"path\":\"p1.txt\"}"),
                            toolCallResponse("pc2", "read_file", "{\"path\":\"p2.txt\"}"),
                            toolCallResponse("pc3", "read_file", "{\"path\":\"p3.txt\"}"),
                            toolCallResponse("pc4", "read_file", "{\"path\":\"p4.txt\"}"),
                            new LlmClient.ChatResponse("assistant", "PLAN_DONE_OK", null, 50, 20)
                    ),
                    singleTaskPlanJson,
                    req -> "PLAN_SINGLE_TASK_SUMMARY"
            );

            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(workspace.toString());
            MemoryManager memoryManager = new MemoryManager(
                    llm,
                    3_600,
                    8_000,
                    new LongTermMemory(tempDir.resolve("plan-long-term").toFile())
            );
            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            PlanExecuteAgent planAgent = new PlanExecuteAgent(
                    llm,
                    registry,
                    memoryManager,
                    (goal, plan) -> PlanExecuteAgent.PlanReviewDecision.execute(),
                    new PrintStream(outBuf, true, StandardCharsets.UTF_8)
            );

            String result = planAgent.run(
                    "GOAL_PLAN_SENTINEL: 请先制定详细的多阶段排查计划，并在单个文件读取任务中依次分析四个模块文件后给出汇总结论");

            assertTrue(result.contains("计划执行完成"), "Plan 模式应正常完成: " + result);
            assertTrue(result.contains("PLAN_DONE_OK"), "Plan 模式应包含任务最终输出: " + result);
            assertEquals(5, llm.mainRequests.size());
            assertTrue(llm.historySummaryCalls.get() >= 1,
                    "PlanExecuteAgent 单 task（仅 1 条 user 消息）必须真实触发历史压缩");

            boolean observedSummaryInTaskRequest = false;
            for (int i = 0; i < llm.mainRequests.size(); i++) {
                List<LlmClient.Message> req = llm.mainRequests.get(i);
                assertStrictToolPairing(req, "Plan task main request #" + (i + 1));
                assertTrue(containsText(req, "GOAL_PLAN_SENTINEL"),
                        "Plan 第 " + (i + 1) + " 次任务主请求必须保留任务目标哨兵");
                if (containsText(req, "[已压缩的历史对话摘要]") && containsText(req, "PLAN_SINGLE_TASK_SUMMARY")) {
                    observedSummaryInTaskRequest = true;
                }
            }
            assertTrue(observedSummaryInTaskRequest,
                    "PlanExecuteAgent 任务循环发出的请求中应真实包含单轮长工具链摘要");
        });
    }

    @Test
    void subAgentUses8kWindowAndFallsBackToTier1WithCooldownOnSummaryFailure(@TempDir Path tempDir)
            throws Exception {
        withIsolatedStateDirs(tempDir, () -> {
            Path workspace = Files.createDirectories(tempDir.resolve("team-ws"));
            // s1=12k (~3000t), s2/s3=1k (~250t, <1200 不再触发 Tier-1), s4=24k (~6000t 保留在最近 2 组), s5=1k (~250t)
            writeAsciiFile(workspace.resolve("s1.txt"), "SUB_ONE_", 12_000);
            writeAsciiFile(workspace.resolve("s2.txt"), "SUB_TWO_", 900);
            writeAsciiFile(workspace.resolve("s3.txt"), "SUB_THREE_", 900);
            writeAsciiFile(workspace.resolve("s4.txt"), "SUB_FOUR_", 24_000);
            writeAsciiFile(workspace.resolve("s5.txt"), "SUB_FIVE_", 900);

            Scripted8kLlmClient llm = new Scripted8kLlmClient(
                    List.of(
                            toolCallResponse("sc1", "read_file", "{\"path\":\"s1.txt\"}"),
                            toolCallResponse("sc2", "read_file", "{\"path\":\"s2.txt\"}"),
                            toolCallResponse("sc3", "read_file", "{\"path\":\"s3.txt\"}"),
                            toolCallResponse("sc4", "read_file", "{\"path\":\"s4.txt\"}"),
                            toolCallResponse("sc5", "read_file", "{\"path\":\"s5.txt\"}"),
                            new LlmClient.ChatResponse("assistant", "SUBAGENT_DONE_OK", null, 50, 20)
                    ),
                    null,
                    req -> {
                        throw new SummaryIoFailure("simulated summary provider outage");
                    }
            );

            // 刻意不调用 registry.setContextProfile(...)，验证独立 SubAgent 能直接依据 llmClient 8k 窗口触发压缩
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(workspace.toString());
            SubAgent worker = new SubAgent("worker-8k", AgentRole.WORKER, llm, registry);

            ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
            PrintStream ps = new PrintStream(outBuf, true, StandardCharsets.UTF_8);
            AgentMessage reply = worker.execute(
                    AgentMessage.task("orchestrator", "GOAL_TEAM_SENTINEL: 连续读取五个文件并总结"), ps);
            ps.flush();

            assertEquals(AgentMessage.Type.RESULT, reply.type(), "SubAgent 应正常产出结果");
            assertTrue(reply.content().contains("SUBAGENT_DONE_OK"), "SubAgent 结果应包含最终答案: " + reply.content());
            assertEquals(6, llm.mainRequests.size(), "5 轮工具调用 + 1 轮最终回答应产生 6 次主请求");

            // 1) 摘要仅尝试 1 次（迭代 5 前），失败后进入冷却退避，迭代 6 前即使仍超 8k 阈值也不再重试摘要
            assertEquals(1, llm.historySummaryCalls.get(),
                    "摘要抛 IOException 后应进入冷却退避，避免后续迭代发生摘要重试风暴");

            // 2) 第 5 次与第 6 次主请求均保留 Tier-1 确定性裁剪兜底结果（s1 被裁剪）
            assertTrue(containsText(llm.mainRequests.get(4), "[已裁剪的历史工具输出"),
                    "摘要失败时 Tier-1 确定性裁剪应作为兜底生效");
            assertTrue(containsText(llm.mainRequests.get(5), "[已裁剪的历史工具输出"),
                    "进入冷却期后后续迭代应继续保留 Tier-1 兜底结果");

            // 3) 每次主请求均满足工具配对完整且任务目标保真
            for (int i = 0; i < llm.mainRequests.size(); i++) {
                List<LlmClient.Message> req = llm.mainRequests.get(i);
                assertStrictToolPairing(req, "SubAgent main request #" + (i + 1));
                assertTrue(containsText(req, "GOAL_TEAM_SENTINEL"),
                        "SubAgent 第 " + (i + 1) + " 次主请求必须保留任务目标哨兵");
            }
        });
    }

    private static void writeAsciiFile(Path file, String prefix, int targetChars) throws IOException {
        StringBuilder sb = new StringBuilder(targetChars + 64);
        sb.append(prefix).append('\n');
        int line = 1;
        while (sb.length() < targetChars) {
            sb.append("L").append(line++).append(':').append("a".repeat(72)).append('\n');
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    private static LlmClient.ChatResponse toolCallResponse(String callId, String toolName, String argsJson) {
        return new LlmClient.ChatResponse(
                "assistant",
                "",
                List.of(new LlmClient.ToolCall(callId, new LlmClient.ToolCall.Function(toolName, argsJson))),
                50,
                20
        );
    }

    private static boolean containsText(List<LlmClient.Message> messages, String needle) {
        for (LlmClient.Message m : messages) {
            if (m != null && m.content() != null && m.content().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static void assertStrictToolPairing(List<LlmClient.Message> messages, String label) {
        assertFalse(messages.isEmpty(), label + ": 消息列表不应为空");
        assertEquals("system", messages.get(0).role(), label + ": 首条消息必须为 system");
        int i = 0;
        while (i < messages.size()) {
            LlmClient.Message m = messages.get(i);
            assertNotEquals("tool", m.role(), label + ": 发现未配对的孤儿 tool 消息于索引 " + i);
            if ("assistant".equals(m.role()) && m.toolCalls() != null && !m.toolCalls().isEmpty()) {
                int expected = m.toolCalls().size();
                for (int k = 0; k < expected; k++) {
                    int toolIdx = i + 1 + k;
                    assertTrue(toolIdx < messages.size(), label + ": assistant(tool_calls) 缺少对应的 tool 结果");
                    LlmClient.Message tm = messages.get(toolIdx);
                    assertEquals("tool", tm.role(), label + ": tool_call 后必须紧跟 tool 结果");
                    assertEquals(m.toolCalls().get(k).id(), tm.toolCallId(), label + ": toolCallId 必须严格配对");
                }
                i += 1 + expected;
                continue;
            }
            i++;
        }
    }

    private static void withIsolatedStateDirs(Path tempDir, ThrowingRunnable body) throws Exception {
        String prevMem = System.getProperty("paicli.memory.dir");
        String prevAudit = System.getProperty("paicli.audit.dir");
        String prevRag = System.getProperty("paicli.rag.dir");
        System.setProperty("paicli.memory.dir", tempDir.resolve("memory").toString());
        System.setProperty("paicli.audit.dir", tempDir.resolve("audit").toString());
        System.setProperty("paicli.rag.dir", tempDir.resolve("rag").toString());
        try {
            body.run();
        } finally {
            restoreProperty("paicli.memory.dir", prevMem);
            restoreProperty("paicli.audit.dir", prevAudit);
            restoreProperty("paicli.rag.dir", prevRag);
        }
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static final class SummaryIoFailure extends RuntimeException {
        SummaryIoFailure(String message) {
            super(message);
        }
    }

    /**
     * 离线 8k 窗口脚本化 LlmClient：按请求类型将主循环、HistoryCompactor 摘要、Planner 与短期记忆压缩精确分流。
     */
    private static final class Scripted8kLlmClient implements LlmClient {
        private final Queue<ChatResponse> mainResponses;
        private final String planJson;
        private final Function<List<Message>, String> summaryHandler;
        final List<List<Message>> mainRequests = new ArrayList<>();
        final List<Integer> summaryCallsBeforeMainRequest = new ArrayList<>();
        final AtomicInteger historySummaryCalls = new AtomicInteger();

        Scripted8kLlmClient(List<ChatResponse> mainResponses,
                            String planJson,
                            Function<List<Message>, String> summaryHandler) {
            this.mainResponses = new ArrayDeque<>(mainResponses);
            this.planJson = planJson;
            this.summaryHandler = summaryHandler;
        }

        @Override
        public int maxContextWindow() {
            return 8_000;
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Tool> tools) throws IOException {
            return chat(messages, tools, StreamListener.NO_OP);
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) throws IOException {
            if (isHistoryCompactorSummaryRequest(messages, tools)) {
                historySummaryCalls.incrementAndGet();
                try {
                    String summary = summaryHandler.apply(List.copyOf(messages));
                    return new ChatResponse("assistant", summary, null, 30, 15);
                } catch (SummaryIoFailure failure) {
                    throw new IOException(failure.getMessage());
                }
            }
            if (isPlannerRequest(messages, tools)) {
                return new ChatResponse("assistant", planJson, null, 30, 15);
            }
            if (tools == null) {
                // MemoryManager 短期记忆压缩等辅助请求：返回简短离线摘要，避免干扰主循环与历史压缩计数
                return new ChatResponse("assistant", "SHORT_TERM_SUMMARY", null, 20, 10);
            }

            mainRequests.add(List.copyOf(messages));
            summaryCallsBeforeMainRequest.add(historySummaryCalls.get());
            ChatResponse next = mainResponses.poll();
            if (next == null) {
                throw new IOException("主循环脚本响应已耗尽");
            }
            return next;
        }

        private static boolean isHistoryCompactorSummaryRequest(List<Message> messages, List<Tool> tools) {
            return tools == null
                    && messages != null
                    && messages.size() == 2
                    && "system".equals(messages.get(0).role())
                    && SUMMARY_SYSTEM_PROMPT.equals(messages.get(0).content());
        }

        private static boolean isPlannerRequest(List<Message> messages, List<Tool> tools) {
            return tools == null
                    && messages != null
                    && messages.size() == 2
                    && "user".equals(messages.get(1).role())
                    && messages.get(1).content() != null
                    && messages.get(1).content().startsWith("请为以下任务制定执行计划：");
        }

        @Override
        public String getModelName() {
            return "offline-scripted-8k";
        }

        @Override
        public String getProviderName() {
            return "offline-test";
        }
    }
}
