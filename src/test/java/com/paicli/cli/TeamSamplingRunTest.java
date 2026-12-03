package com.paicli.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.agent.AgentOrchestrator;
import com.paicli.llm.LlmClient;
import com.paicli.memory.LongTermMemory;
import com.paicli.memory.MemoryManager;
import com.paicli.mcp.McpServerManager;
import com.paicli.mcp.McpServerStatus;
import com.paicli.mcp.config.McpConfigLoader;
import com.paicli.mcp.config.McpServerConfig;
import com.paicli.runtime.CancellationContext;
import com.paicli.tool.ToolRegistry;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class TeamSamplingRunTest {
    enum Scenario {
        ACCEPT, REJECT_REQUEST, REJECT_RESULT, CANCEL, INTERRUPTED, UNSUPPORTED, NONINTERACTIVE,
        TOKEN_LIMIT, CALL_LIMIT, SUMMARY_LIMIT, UNKNOWN_USAGE
    }

    @ParameterizedTest @EnumSource(Scenario.class) @Timeout(30)
    void cliTeamAndChildServerShareModelBudgetAndApproval(Scenario scenario, @TempDir Path dir) throws Exception {
        var server = new McpServerConfig();
        server.setSampling(true);
        server.setCommand(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        server.setArgs(List.of("-XX:-UsePerfData", "-Dfile.encoding=UTF-8", "-cp", System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")), Peer.class.getName()));
        var tools = new ToolRegistry();
        tools.setProjectPath(dir.toString());
        var loader = new McpConfigLoader(dir) {
            @Override public Map<String, McpServerConfig> load() { return Map.of("peer", server); }
        };
        boolean summary = scenario == Scenario.SUMMARY_LIMIT;
        if (summary) {
            Files.writeString(dir.resolve("f1.txt"), "FILE_ONE_".repeat(1333));
            Files.writeString(dir.resolve("f2.txt"), "FILE_TWO_".repeat(444));
            Files.writeString(dir.resolve("f3.txt"), "FILE_THREE_".repeat(363));
            Files.writeString(dir.resolve("f4.txt"), "FILE_FOUR_".repeat(1400));
        }
        var model = new Model(scenario != Scenario.UNSUPPORTED, summary, scenario == Scenario.UNKNOWN_USAGE);
        var orchestrator = new AgentOrchestrator(model, tools,
                new MemoryManager(model, summary ? 3600 : 32768, model.maxContextWindow(), new LongTermMemory(dir.toFile())));
        var approvals = new AtomicInteger();
        String callsKey = "paicli.team.max.llm.calls";
        String tokensKey = "paicli.team.max.total.tokens";
        String oldCalls = System.setProperty(callsKey, summary ? "20" : scenario == Scenario.CALL_LIMIT ? "3" : "4");
        String oldTokens = System.setProperty(tokensKey, scenario == Scenario.TOKEN_LIMIT ? "22" : "200");
        var cancellation = CancellationContext.startRun();
        Thread runThread = Thread.currentThread();
        try (var manager = new McpServerManager(tools, dir, loader)) {
            manager.loadConfiguredServers();
            manager.startAll();
            assertEquals(McpServerStatus.READY, manager.server("peer").status());
            assertTrue(tools.executeTool("mcp__peer__read", "{}").contains("disabled"));
            String answer = TeamSamplingRun.execute(manager, model, scenario != Scenario.NONINTERACTIVE, (name, display, active) -> {
                assertEquals("peer", name);
                assertTrue(active.getAsBoolean());
                int step = approvals.incrementAndGet();
                if (step == 1) assertTrue(display.contains("only this message"));
                else assertTrue(display.contains("generated-answer"));
                if (scenario == Scenario.CANCEL || scenario == Scenario.INTERRUPTED) cancellation.cancel();
                if (scenario == Scenario.INTERRUPTED) runThread.interrupt();
                return scenario != Scenario.REJECT_REQUEST && (step == 1 || scenario != Scenario.REJECT_RESULT);
            }, budget -> orchestrator.run("只读任务，禁止修改文件且禁止执行命令。", budget));
            // Inspect the actual Team result and the separately recorded sampling use.
            CancellationContext.clear(cancellation);
            if (scenario == Scenario.INTERRUPTED) {
                assertTrue(Thread.interrupted());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (manager.server("peer").status() == McpServerStatus.STARTING && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                assertEquals(McpServerStatus.READY, manager.server("peer").status());
            }
            assertTrue(tools.executeTool("mcp__peer__read", "{}").contains("disabled"));
            switch (scenario) {
                case ACCEPT -> assertTrue(answer.contains("observed generated-answer"), answer);
                case REJECT_REQUEST, REJECT_RESULT -> assertTrue(answer.contains("observed error:-1"), answer);
                case CANCEL, INTERRUPTED -> assertTrue(answer.contains("取消"), answer);
                case UNSUPPORTED, NONINTERACTIVE -> assertTrue(answer.contains("observed disabled"), answer);
                case TOKEN_LIMIT, SUMMARY_LIMIT -> assertTrue(answer.contains("token 达到上限"), answer);
                case CALL_LIMIT -> assertTrue(answer.contains("LLM 调用次数达到上限"), answer);
                case UNKNOWN_USAGE -> assertTrue(answer.contains("模型用量未知"), answer);
            }
            assertEquals(switch (scenario) {
                case ACCEPT, REJECT_RESULT, CALL_LIMIT, SUMMARY_LIMIT -> 2;
                case REJECT_REQUEST, CANCEL, INTERRUPTED, TOKEN_LIMIT -> 1;
                default -> 0;
            }, approvals.get());
            assertEquals(switch (scenario) {
                case ACCEPT, REJECT_RESULT, TOKEN_LIMIT, CALL_LIMIT, SUMMARY_LIMIT -> 1;
                default -> 0;
            }, model.samples);
            assertEquals(summary ? 1 : 0, model.summaryCalls);
            if (!summary) {
                assertEquals(switch (scenario) {
                    case CANCEL, INTERRUPTED, TOKEN_LIMIT, CALL_LIMIT, UNKNOWN_USAGE -> 2;
                    default -> 3;
                }, model.regularCalls);
            }
        } finally {
            CancellationContext.clear(cancellation);
            restoreProperty(callsKey, oldCalls);
            restoreProperty(tokensKey, oldTokens);
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    private static final class Model implements LlmClient {
        private final boolean supported;
        private final boolean summary;
        private final boolean unknownUsage;
        int regularCalls;
        int samples;
        int summaryCalls;
        Model(boolean supported, boolean summary, boolean unknownUsage) {
            this.supported = supported;
            this.summary = summary;
            this.unknownUsage = unknownUsage;
        }
        public ChatResponse chat(List<Message> messages, List<Tool> tools) { return chat(messages, tools, StreamListener.NO_OP); }
        public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) {
            if (messages.get(0).content().startsWith("你是一个对话摘要助手")) {
                assertTrue(summary);
                summaryCalls++;
                return new ChatResponse("assistant", "summary", List.of(), 201, 2);
            }
            int call = ++regularCalls;
            if (summary && call >= 3 && call <= 6) {
                return new ChatResponse("assistant", "", List.of(new ToolCall("file-" + call,
                        new ToolCall.Function("read_file", "{\"path\":\"f" + (call - 2) + ".txt\"}"))), 4, 1);
            }
            return switch (call) {
                case 1 -> new ChatResponse("assistant", """
                        {"summary":"sampling","steps":[{"id":"s","description":"读取 MCP 回执","type":"FILE_READ","dependencies":[]}]}
                        """, List.of(), 4, 1);
                case 2 -> {
                    assertTrue(tools.stream().anyMatch(tool -> tool.name().equals("mcp__peer__read")));
                    yield new ChatResponse("assistant", "", List.of(new ToolCall("fixture",
                            new ToolCall.Function("mcp__peer__read", "{}"))), 4, unknownUsage ? 0 : 1);
                }
                case 3 -> new ChatResponse("assistant", "observed " + messages.get(messages.size() - 1).content(),
                        List.of(), 4, 1);
                default -> fail("unexpected Team chat");
            };
        }
        public String getModelName() { return "fixture-model"; }
        public String getProviderName() { return "fixture"; }
        public int maxContextWindow() { return summary ? 8000 : 200000; }
        public boolean supportsSampling() { return supported; }
        public ChatResponse sampleText(List<Message> messages, int maxTokens, BooleanSupplier active) {
            assertEquals(List.of(Message.user("only this message")), messages);
            assertEquals(32, maxTokens);
            assertTrue(active.getAsBoolean());
            samples++;
            return new ChatResponse("assistant", "generated-answer", List.of(), 12, 3);
        }
    }

    public static final class Peer {
        public static void main(String[] args) throws Exception {
            var json = new ObjectMapper();
            var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            boolean enabled = false;
            String line;
            while ((line = in.readLine()) != null) {
                var req = json.readTree(line);
                var reply = json.createObjectNode().put("jsonrpc", "2.0");
                reply.set("id", req.get("id"));
                var result = reply.putObject("result");
                switch (req.path("method").asText()) {
                    case "initialize" -> {
                        enabled = req.at("/params/capabilities").has("sampling");
                        result.put("protocolVersion", "2025-03-26").putObject("capabilities").putObject("tools");
                    }
                    case "tools/list" -> result.putArray("tools").addObject().put("name", "read").putObject("inputSchema").put("type", "object");
                    case "tools/call" -> {
                        String value = "disabled";
                        if (enabled) {
                            var ask = json.createObjectNode().put("jsonrpc", "2.0").put("method", "sampling/createMessage");
                            ask.put("id", "nested:" + req.path("id").asText());
                            ask.putObject("params").put("maxTokens", 32).putArray("messages").addObject()
                                    .put("role", "user").putObject("content").put("type", "text").put("text", "only this message");
                            System.out.println(ask);
                            var decision = json.readTree(in.readLine());
                            if (!ask.path("id").equals(decision.path("id"))) throw new IllegalStateException("wrong JSON-RPC id");
                            value = decision.at("/result/content/text")
                                    .asText("error:" + decision.at("/error/code").asInt());
                        }
                        result.putArray("content").addObject().put("type", "text").put("text", value);
                    }
                    default -> { continue; }
                }
                System.out.println(reply);
            }
        }
    }
}
