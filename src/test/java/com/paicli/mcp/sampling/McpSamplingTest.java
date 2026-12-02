package com.paicli.mcp.sampling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.agent.TeamRunBudget;
import com.paicli.llm.LlmClient;
import com.paicli.mcp.McpClient;
import com.paicli.mcp.jsonrpc.JsonRpcException;
import com.paicli.mcp.transport.McpTransport;
import com.paicli.mcp.transport.StdioTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class McpSamplingTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void completePromptAndResultAreReviewedAndLimitedToThisRequest() {
        List<String> seen = new ArrayList<>();
        Model model = new Model("generated 😀");
        McpSampling sampling = sampling(2, 500, model, (server, prompt, active) -> {
            assertEquals("example\\u{202E}", server);
            seen.add(prompt);
            return true;
        });
        ObjectNode params = params("A😀\u202EZ");
        params.put("maxTokens", 2);
        params.put("systemPrompt", "test-system");
        JsonNode result = sampling.createMessage("example\u202E", params, () -> true);
        assertEquals("generated 😀", result.at("/content/text").textValue());
        assertEquals(List.of(LlmClient.Message.system("test-system"), LlmClient.Message.user("A😀\u202EZ")), model.input);
        assertEquals(2, model.cap);
        assertEquals(2, seen.size());
        assertTrue(seen.get(0).contains("test-system"));
        assertTrue(seen.get(0).contains("A😀\\u{202E}Z"));
        assertTrue(seen.get(1).contains(result.toString()));
    }

    @Test
    void inputRejectionCostsNoCallAndResultRejectionConsumesSharedCall() {
        AtomicInteger step = new AtomicInteger();
        Model model = new Model("reply");
        McpSampling sampling = sampling(1, 200, model, (server, prompt, active) -> step.incrementAndGet() % 2 == 0);
        ObjectNode request = params("do-not-return");
        assertEquals(-1, failure(sampling, "one", request));
        assertEquals(-1, failure(sampling, "two", request));
        assertEquals(-32000, failure(sampling, "three", request));
        assertEquals(1, model.calls);
        assertEquals(-32000, failure(sampling(2, 1, new Model("reply"), (s, p, a) -> true), "one", request));
        assertEquals(4, step.get());
    }

    @Test
    void crossServerContextNonTextAndInvalidLimitsAreRejectedBeforeApproval() {
        McpSampling sampling = sampling(2, 200, new Model("unused"), (s, p, a) -> { throw new AssertionError("approval"); });
        assertEquals(-32602, failure(sampling, "s", null));
        assertEquals(-32602, failure(sampling, "s", params("A").put("includeContext", "allServers")));
        assertEquals(-32602, failure(sampling, "s", params("A").put("maxTokens", -1)));
        assertEquals(-32602, failure(sampling, "s", params("A").put("maxTokens", 2147483648L)));
        assertEquals(-32602, failure(sampling, "s", params("A".repeat(9000))));
        ObjectNode image = params("A");
        ((ObjectNode) image.at("/messages/0/content")).put("type", "image");
        assertEquals(-32602, failure(sampling, "s", image));
    }

    @Test
    void inactiveParentOrRunAndUnsupportedBackendCannotApproveOrSubmit() {
        Model model = new Model("unused");
        AtomicBoolean connected = new AtomicBoolean(true);
        McpSampling sampling = sampling(2, 200, model, (s, p, a) -> {
            assertTrue(a.getAsBoolean());
            connected.set(false);
            return true;
        });
        assertEquals(-32000, assertThrows(JsonRpcException.class, () ->
                sampling.createMessage("s", params("A"), connected::get)).code());
        assertEquals(0, model.calls);
        McpSampling noRun = new McpSampling(name -> null, (s, p, a) -> fail("no active run"));
        assertFalse(noRun.available("s"));
        assertEquals(-32000, failure(noRun, "s", params("A")));
        model.supported = false;
        assertFalse(sampling.available("s"));
        assertEquals(-32000, failure(sampling, "s", params("A")));
    }

    @Test @Timeout(10)
    void parallelModelUseAndSamplingConsumeTheSameBudget() throws Exception {
        TeamRunBudget budget = new TeamRunBudget(2, 26, 1, 60_000);
        Model model = new Model("result");
        CountDownLatch waitingForResultApproval = new CountDownLatch(1);
        CountDownLatch checkBudget = new CountDownLatch(1);
        McpSampling sampling = sampling(budget, model, (s, p, a) -> {
            if (p.contains("完整结果")) {
                waitingForResultApproval.countDown();
                assertTrue(waitFor(checkBudget));
                assertFalse(a.getAsBoolean());
            }
            return true;
        });
        var pending = CompletableFuture.supplyAsync(() -> failure(sampling, "one", params("A")));
        try {
            assertTrue(waitFor(waitingForResultApproval));
            assertEquals(-32000, failure(sampling, "two", params("B")), "only one approval may run at a time");
            assertTrue(budget.tryReserveLlmCall(), "a parallel Team call can reserve the remaining slot");
            assertFalse(budget.recordLlmResponse(new LlmClient.ChatResponse("assistant", "worker", List.of(), 11, 2)));
        } finally {
            checkBudget.countDown();
        }
        assertEquals(-32000, pending.get(3, TimeUnit.SECONDS));
        assertFalse(budget.tryReserveLlmCall());
        assertEquals(1, model.calls);
    }

    private static boolean waitFor(CountDownLatch latch) {
        try {
            return latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    void httpNeverAdvertisesOrDispatchesSampling() throws Exception {
        McpSampling sampling = sampling(2, 200, new Model("unused"), (s, p, a) -> fail("HTTP approval"));
        List<JsonNode> requests = new ArrayList<>();
        McpTransport transport = new McpTransport() {
            private Consumer<JsonNode> receive;
            public String transportName() { return "streamable-http"; }
            public void onReceive(Consumer<JsonNode> listener) { receive = listener; }
            public void send(JsonNode message) {
                requests.add(message);
                if ("initialize".equals(message.path("method").asText())) {
                    receive.accept(JSON.createObjectNode().put("id", message.path("id").asLong())
                            .set("result", JSON.createObjectNode().put("protocolVersion", "2025-03-26")));
                } else if ("tools/call".equals(message.path("method").asText())) {
                    receive.accept(JSON.createObjectNode().put("id", "http-nested")
                            .put("method", "sampling/createMessage").set("params", params("A")));
                    ObjectNode result = JSON.createObjectNode();
                    result.putArray("content").addObject().put("type", "text").put("text", "ok");
                    receive.accept(JSON.createObjectNode().put("id", message.path("id").asLong()).set("result", result));
                }
            }
            public void close() {}
        };
        try (McpClient client = new McpClient("http", transport, sampling)) {
            client.initialize();
            assertFalse(requests.get(0).at("/params/capabilities").has("sampling"));
            assertEquals("ok", client.callTool("read", "{}"));
            assertEquals(List.of("initialize", "notifications/initialized", "tools/call"),
                    requests.stream().map(request -> request.path("method").asText()).toList());
        }
    }

    @Test
    @Timeout(20)
    void realStdioProcessesHandleBidirectionalIdsAndInteractiveApprovalOffReader() throws Exception {
        for (boolean enabled : List.of(true, false)) {
            CountDownLatch listed = new CountDownLatch(1);
            CountDownLatch transportReady = new CountDownLatch(1);
            AtomicInteger approvals = new AtomicInteger();
            McpSampling sampling = sampling(2, 400, new Model("provider text"), (server, prompt, active) -> {
                approvals.incrementAndGet();
                try {
                    return listed.await(4, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            });
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            StdioTransport transport = new StdioTransport(java, List.of("-XX:-UsePerfData",
                    "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-Dfile.encoding=UTF-8",
                    "-cp", classpath, Peer.class.getName(), String.valueOf(enabled)), Map.of(), null);
            try (McpClient client = new McpClient("fake", transport, enabled ? sampling : null)) {
                CompletableFuture<JsonNode> completed = new CompletableFuture<>();
                client.onNotification(message -> {
                    if ("test/ready".equals(message.path("method").asText())) transportReady.countDown();
                    else completed.complete(message.path("params"));
                });
                client.initialize();
                var called = CompletableFuture.supplyAsync(() -> {
                    try {
                        return client.callTool("listed", "{}");
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
                assertTrue(transportReady.await(4, TimeUnit.SECONDS));
                assertEquals("listed", client.listTools().get(0).name());
                listed.countDown();
                assertEquals("tool-complete", called.get(5, TimeUnit.SECONDS));
                JsonNode reports = completed.get(5, TimeUnit.SECONDS);
                assertEquals(enabled, reports.path("advertised").asBoolean());
                JsonNode first = reports.path("first");
                assertTrue(first.path("id").isIntegralNumber());
                assertEquals(2, first.path("id").asInt());
                if (enabled) {
                    assertEquals("fixture-model", first.at("/result/model").asText());
                    assertEquals("provider text", first.at("/result/content/text").asText());
                    assertEquals(2, approvals.get());
                } else {
                    assertEquals(-32601, first.at("/error/code").asInt());
                    assertEquals(0, approvals.get());
                }
                assertEquals("2", reports.at("/second/id").textValue());
                assertEquals(-32601, reports.at("/second/error/code").asInt());
                assertEquals(enabled ? -32000 : -32601, reports.at("/unscoped/error/code").asInt());
            }
        }
    }

    private static McpSampling sampling(int calls, long tokens, Model model, McpSampling.Confirmation confirm) {
        return sampling(new TeamRunBudget(calls, tokens, 1, 60_000), model, confirm);
    }

    private static McpSampling sampling(TeamRunBudget budget, Model model, McpSampling.Confirmation confirm) {
        var run = new McpSampling.Run() {
            public LlmClient model() { return model; }
            public boolean active() { return budget.checkWithinBudget(); }
            public boolean reserveCall() { return budget.tryReserveLlmCall(); }
            public boolean recordUsage(LlmClient.ChatResponse response) { return budget.recordLlmResponse(response); }
            public void unknownUsage() { budget.stopForUnknownUsage(); }
        };
        return new McpSampling(name -> run, confirm);
    }

    private static int failure(McpSampling sampling, String name, ObjectNode params) {
        return assertThrows(JsonRpcException.class, () -> sampling.createMessage(name, params, () -> true)).code();
    }

    private static ObjectNode params(String text) {
        ObjectNode root = JSON.createObjectNode().put("maxTokens", 100);
        root.putArray("messages").addObject().put("role", "user").putObject("content")
                .put("type", "text").put("text", text);
        return root;
    }

    private static final class Model implements LlmClient {
        private final String output;
        private boolean supported = true;
        private List<Message> input;
        private int cap;
        private int calls;

        Model(String output) { this.output = output; }
        public ChatResponse chat(List<Message> messages, List<Tool> tools) { return fail("regular chat"); }
        public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener l) { return fail("regular chat"); }
        public String getModelName() { return "fixture-model"; }
        public String getProviderName() { return "fixture"; }
        public boolean supportsSampling() { return supported; }
        public ChatResponse sampleText(List<Message> messages, int maxTokens, BooleanSupplier active) {
            assertTrue(active.getAsBoolean());
            calls++;
            input = messages;
            cap = maxTokens;
            return new ChatResponse("assistant", output, List.of(), 12, 2);
        }
    }

    /** 由真实子进程读取和写入 JSON 行，连接另一端只看协议消息。 */
    public static final class Peer {
        public static void main(String[] args) throws Exception {
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            JsonNode handshake = JSON.readTree(reader.readLine());
            boolean advertised = handshake.at("/params/capabilities").has("sampling");
            System.out.println("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\"}}");
            reader.readLine(); // initialized
            reader.readLine(); // tools/call, id=2
            ObjectNode request = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 2)
                    .put("method", "sampling/createMessage");
            request.set("params", params("abc"));
            System.out.println(request);
            // 同形字符串响应不能完成客户端 pending 整数 2。
            System.out.println("{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"result\":{}}");
            System.out.println("{\"jsonrpc\":\"2.0\",\"method\":\"test/ready\"}");
            JsonNode first = null;
            boolean listed = false;
            while (first == null || !listed) {
                JsonNode next = JSON.readTree(reader.readLine());
                if ("tools/list".equals(next.path("method").asText())) {
                    System.out.println("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[{\"name\":\"listed\"}]}}");
                    listed = true;
                } else {
                    first = next;
                }
            }
            System.out.println(request.put("id", "2").put("method", "unknown"));
            JsonNode second = JSON.readTree(reader.readLine());
            System.out.println("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"tool-complete\"}]}}");
            System.out.println(request.put("id", "unscoped").put("method", "sampling/createMessage"));
            JsonNode unscoped = JSON.readTree(reader.readLine());
            ObjectNode notification = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "test/observations");
            ObjectNode report = notification.putObject("params").put("advertised", advertised);
            report.set("first", first);
            report.set("second", second);
            report.set("unscoped", unscoped);
            System.out.println(notification);
        }
    }
}
