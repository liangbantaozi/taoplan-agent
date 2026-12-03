package com.paicli.eval;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.llm.LlmClient;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Offline-only, text-only model bridge. No process, network or credential discovery. */
public final class PublicBenchmarkModelProtocol {
    public static final String VERSION = "public-model-stdio-v1";
    public static final int MAX_FRAME = 2 * 1024 * 1024;
    public static final int MAX_STRING = 1024 * 1024;
    public static final Set<String> TOOL_NAMES = Set.of("read_file", "list_dir", "glob_files", "write_file");
    private static final int MAGIC = 0x54504c31;
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(MAX_STRING).maxNumberLength(20).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private PublicBenchmarkModelProtocol() { }

    public enum Reason { PROTOCOL, CLOSED, TIMEOUT, CANCELLED, BUDGET, TRANSPORT, USAGE, JOURNAL, DELIVERY }
    public enum UsageState { NOT_SENT, UNKNOWN, KNOWN }
    /** Deliberately contains no cause, untrusted field, provider error body or stack message. */
    public static final class BridgeException extends IOException {
        private final Reason reason;
        public BridgeException(Reason reason) { super("model_bridge_" + reason.name().toLowerCase(Locale.ROOT)); this.reason = reason; }
        public Reason reason() { return reason; }
    }
    static BridgeException failure(Reason reason) { return new BridgeException(reason); }
    static void require(boolean condition) throws BridgeException { if (!condition) throw failure(Reason.PROTOCOL); }

    /** Defensive snapshots: callers cannot change already validated frames. */
    public static final class Frame {
        private final ObjectNode value;
        private Frame(ObjectNode value) { this.value = value.deepCopy(); }
        public String type() { return value.path("type").textValue(); }
        public String sessionId() { return value.path("sessionId").textValue(); }
        public long requestId() { return value.path("requestId").asLong(0); }
        public ObjectNode value() { return value.deepCopy(); }
    }
    public record Request(List<LlmClient.Message> messages, List<LlmClient.Tool> tools) { }
    public record Usage(Long inputTokens, Long outputTokens, Long cachedInputTokens) {
        public boolean complete() {
            return inputTokens != null && outputTokens != null && inputTokens >= 0 && outputTokens >= 0
                    && inputTokens <= Integer.MAX_VALUE && outputTokens <= Integer.MAX_VALUE
                    && (cachedInputTokens == null || cachedInputTokens >= 0 && cachedInputTokens <= inputTokens);
        }
    }

    public static ObjectNode object() { return JSON.createObjectNode(); }
    public static Frame frame(String session, String type, ObjectNode fields) throws IOException {
        try {
            ObjectNode root = object().put("version", VERSION).put("sessionId", session).put("type", type);
            require(fields != null && !fields.has("version") && !fields.has("sessionId") && !fields.has("type"));
            root.setAll(fields);
            validate(root);
            return new Frame(root);
        } catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }
    public static Frame hello(String session, String identity) throws IOException {
        return frame(session, "hello", object().put("executionIdentitySha256", identity));
    }
    public static Frame ready(String session, String identity) throws IOException {
        return frame(session, "ready", object().put("executionIdentitySha256", identity));
    }
    public static Frame request(String session, long id, List<LlmClient.Message> messages,
                                List<LlmClient.Tool> tools) throws IOException {
        try {
            ObjectNode fields = object().put("requestId", id);
            fields.set("messages", JSON.valueToTree(messages));
            fields.set("tools", JSON.valueToTree(tools == null ? List.of() : tools));
            return frame(session, "request", fields);
        } catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }
    public static Frame response(String session, long id, LlmClient.ChatResponse response, Usage usage) throws IOException {
        try {
            if (usage == null || !usage.complete()) throw failure(Reason.USAGE);
            ObjectNode body = object().put("role", response.role());
            body.set("content", JSON.valueToTree(response.content()));
            body.set("reasoningContent", JSON.valueToTree(response.reasoningContent()));
            body.set("toolCalls", JSON.valueToTree(response.toolCalls()));
            ObjectNode fields = object().put("requestId", id).put("usageComplete", true);
            fields.set("response", body);
            fields.set("usage", JSON.valueToTree(usage));
            return frame(session, "response", fields);
        } catch (BridgeException e) { throw e; }
        catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }
    public static Frame error(String session, long id, Reason reason, UsageState usage) throws IOException {
        return frame(session, "error", object().put("requestId", id).put("reason", reason.name())
                .put("usageState", usage.name()));
    }
    public static Frame cancel(String session, long id) throws IOException {
        return frame(session, "cancel", object().put("requestId", id));
    }
    public static Request request(Frame frame) throws IOException {
        try {
            require("request".equals(frame.type()));
            ObjectNode value = frame.value;
            List<LlmClient.Message> messages = new ArrayList<>();
            for (JsonNode node : value.get("messages")) messages.add(JSON.treeToValue(node, LlmClient.Message.class));
            List<LlmClient.Tool> tools = new ArrayList<>();
            for (JsonNode node : value.get("tools")) tools.add(JSON.treeToValue(node, LlmClient.Tool.class));
            return new Request(List.copyOf(messages), List.copyOf(tools));
        } catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }
    public static LlmClient.ChatResponse response(Frame frame) throws IOException {
        try {
            require("response".equals(frame.type()));
            JsonNode body = frame.value.get("response");
            Usage usage = JSON.treeToValue(frame.value.get("usage"), Usage.class);
            List<LlmClient.ToolCall> calls = null;
            if (!body.get("toolCalls").isNull()) {
                calls = new ArrayList<>();
                for (JsonNode node : body.get("toolCalls")) calls.add(JSON.treeToValue(node, LlmClient.ToolCall.class));
                calls = List.copyOf(calls);
            }
            return new LlmClient.ChatResponse("assistant", nullableText(body.get("content")),
                    nullableText(body.get("reasoningContent")), calls, usage.inputTokens.intValue(),
                    usage.outputTokens.intValue(), usage.cachedInputTokens == null ? 0 : usage.cachedInputTokens.intValue());
        } catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }
    private static String nullableText(JsonNode node) { return node.isNull() ? null : node.textValue(); }

    public static byte[] encode(Frame frame) throws IOException {
        try {
            validate(frame.value);
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            JSON.writeValue(new OutputStream() {
                @Override public void write(int b) throws IOException {
                    require(payload.size() < MAX_FRAME); payload.write(b);
                }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    require(len <= MAX_FRAME - payload.size()); payload.write(b, off, len);
                }
            }, frame.value);
            byte[] body = payload.toByteArray();
            return ByteBuffer.allocate(8 + body.length).putInt(MAGIC).putInt(body.length).put(body).array();
        } catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }
    public static void write(OutputStream output, Frame frame) throws IOException {
        byte[] bytes = encode(frame);
        try { output.write(bytes); output.flush(); }
        catch (Exception e) { throw failure(Reason.DELIVERY); }
    }
    public static Frame read(InputStream input) throws IOException {
        try {
            DataInputStream data = new DataInputStream(input);
            int magic = data.readInt();
            int length = data.readInt();
            require(magic == MAGIC && length > 0 && length <= MAX_FRAME);
            byte[] body = new byte[length];
            data.readFully(body);
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
            require(!text.startsWith("\ufeff"));
            JsonNode root = JSON.readTree(text);
            validate(root);
            return new Frame((ObjectNode) root);
        } catch (EOFException e) { throw failure(Reason.CLOSED); }
        catch (Exception e) { throw failure(Reason.PROTOCOL); }
    }

    private static void validate(JsonNode root) throws Exception {
        require(root != null && root.isObject());
        boundedTree(root, 0);
        require(VERSION.equals(root.path("version").asText()) && root.path("sessionId").isTextual()
                && root.path("sessionId").asText().matches("[0-9a-f]{32}"));
        String type = root.path("type").asText();
        Set<String> fields = new HashSet<>(Set.of("version", "sessionId", "type"));
        fields.addAll(switch (type) {
            case "hello", "ready" -> Set.of("executionIdentitySha256");
            case "request" -> Set.of("requestId", "messages", "tools");
            case "response" -> Set.of("requestId", "response", "usage", "usageComplete");
            case "error" -> Set.of("requestId", "reason", "usageState");
            case "cancel" -> Set.of("requestId");
            case "cancelled" -> Set.of("requestId", "usageState");
            case "finish", "closed" -> Set.of("lastRequestId", "status");
            default -> throw failure(Reason.PROTOCOL);
        });
        exact(root, fields);
        if (root.has("requestId")) integer(root.get("requestId"), "error".equals(type) ? 0 : 1, Long.MAX_VALUE);
        if (root.has("lastRequestId")) {
            integer(root.get("lastRequestId"), 0, Long.MAX_VALUE);
            require(Set.of("completed", "error", "budget_stop").contains(root.path("status").asText()));
        }
        if (root.has("executionIdentitySha256")) require(root.path("executionIdentitySha256").isTextual()
                && root.path("executionIdentitySha256").asText().matches("[0-9a-f]{64}"));
        if (root.has("reason")) Reason.valueOf(root.path("reason").textValue());
        if (root.has("usageState")) UsageState.valueOf(root.path("usageState").textValue());
        if ("request".equals(type)) {
            JsonNode messages = root.get("messages");
            require(messages.isArray() && !messages.isEmpty() && messages.size() <= 512);
            Set<String> used = new HashSet<>(), pending = new HashSet<>();
            for (JsonNode message : messages) {
                exact(message, Set.of("role", "content", "reasoningContent", "toolCalls", "toolCallId", "contentParts"));
                String role = message.path("role").asText();
                require(Set.of("system", "user", "assistant", "tool").contains(role));
                textOrNull(message.get("content")); textOrNull(message.get("reasoningContent"));
                // A single textual representation avoids ambiguous text/image dual payloads.
                require(message.get("contentParts").isNull());
                if ("tool".equals(role)) {
                    require(message.get("toolCallId").isTextual() && pending.remove(message.get("toolCallId").textValue()));
                    require(message.get("toolCalls").isNull());
                } else {
                    require(pending.isEmpty() && message.get("toolCallId").isNull());
                    if ("assistant".equals(role)) pending.addAll(calls(message.get("toolCalls"), used));
                    else require(message.get("toolCalls").isNull());
                }
            }
            require(pending.isEmpty());
            JsonNode tools = root.get("tools");
            require(tools.isArray() && tools.size() <= 4);
            Set<String> names = new HashSet<>();
            int bytes = 0;
            for (JsonNode tool : tools) {
                exact(tool, Set.of("name", "description", "parameters"));
                require(TOOL_NAMES.contains(tool.path("name").asText()) && names.add(tool.path("name").asText()));
                require(tool.get("description").isTextual() && tool.get("parameters").isObject());
                bytes += JSON.writeValueAsBytes(tool.get("parameters")).length;
                require(bytes <= 256 * 1024);
            }
        }
        if ("response".equals(type)) {
            require(root.get("usageComplete").isBoolean() && root.get("usageComplete").booleanValue());
            JsonNode body = root.get("response");
            exact(body, Set.of("role", "content", "reasoningContent", "toolCalls"));
            require("assistant".equals(body.path("role").asText()));
            textOrNull(body.get("content")); textOrNull(body.get("reasoningContent"));
            calls(body.get("toolCalls"), new HashSet<>());
            JsonNode usage = root.get("usage");
            exact(usage, Set.of("inputTokens", "outputTokens", "cachedInputTokens"));
            integer(usage.get("inputTokens"), 0, Integer.MAX_VALUE);
            integer(usage.get("outputTokens"), 0, Integer.MAX_VALUE);
            if (!usage.get("cachedInputTokens").isNull()) integer(usage.get("cachedInputTokens"), 0, usage.get("inputTokens").longValue());
        }
    }
    private static Set<String> calls(JsonNode calls, Set<String> used) throws IOException {
        Set<String> ids = new HashSet<>();
        if (calls.isNull()) return ids;
        require(calls.isArray() && calls.size() <= 16);
        for (JsonNode call : calls) {
            exact(call, Set.of("id", "function"));
            require(call.path("id").isTextual() && call.path("id").asText().matches("[A-Za-z0-9_-]{1,128}"));
            require(used.add(call.path("id").asText())); ids.add(call.path("id").asText());
            exact(call.get("function"), Set.of("name", "arguments"));
            require(TOOL_NAMES.contains(call.path("function").path("name").asText()));
            require(call.path("function").path("arguments").isTextual());
        }
        return ids;
    }
    static void exact(JsonNode node, Set<String> fields) throws IOException {
        require(node != null && node.isObject());
        Set<String> actual = new HashSet<>(); node.fieldNames().forEachRemaining(actual::add);
        require(actual.equals(fields));
    }
    static void integer(JsonNode node, long min, long max) throws IOException {
        require(node != null && node.isIntegralNumber() && node.canConvertToLong() && node.longValue() >= min && node.longValue() <= max);
    }
    private static void textOrNull(JsonNode node) throws IOException { require(node != null && (node.isTextual() || node.isNull())); }
    private static void boundedTree(JsonNode node, int depth) throws IOException {
        require(depth <= 32);
        if (node.isTextual()) {
            String value = node.textValue();
            require(value.length() <= MAX_STRING && value.getBytes(StandardCharsets.UTF_8).length <= MAX_STRING);
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isHighSurrogate(c)) require(++i < value.length() && Character.isLowSurrogate(value.charAt(i)));
                else require(!Character.isLowSurrogate(c));
            }
        }
        if (node.isContainerNode()) for (JsonNode child : node) boundedTree(child, depth + 1);
    }

    /**
     * Bounded waiting, not magical cancellation of arbitrary streams. Abort must close the owned
     * transport. A stuck adapter leaves quiescent()==false; the poisoned connection is never reused.
     * Four daemon workers maximum (read, write, deadline, abort), no retry/replacement workers.
     * The per-frame timer starts only after the reader observes the first byte, never during idle.
     */
    public static final class Connection implements AutoCloseable {
        private final InputStream input;
        private final OutputStream output;
        private final Runnable abort;
        private final long frameMillis;
        private final ExecutorService reader = daemon("model-bridge-read");
        private final ExecutorService writer = daemon("model-bridge-write");
        private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
                r -> { Thread t = new Thread(r, "model-bridge-deadline"); t.setDaemon(true); return t; });
        private final AtomicBoolean stopped = new AtomicBoolean(), reading = new AtomicBoolean(), writing = new AtomicBoolean();
        private final AtomicInteger running = new AtomicInteger();
        private final AtomicReference<CompletableFuture<Frame>> activeRead = new AtomicReference<>();
        public Connection(InputStream input, OutputStream output, Runnable abort) {
            this(input, output, abort, 10_000);
        }
        /** A shorter fixed frame limit is useful for tests; it may never exceed the 10 second profile. */
        public Connection(InputStream input, OutputStream output, Runnable abort, long frameMillis) {
            this.input = Objects.requireNonNull(input); this.output = Objects.requireNonNull(output);
            this.abort = Objects.requireNonNull(abort);
            if (frameMillis <= 0 || frameMillis > 10_000) throw new IllegalArgumentException("invalid frame deadline");
            this.frameMillis = frameMillis;
            timer.setRemoveOnCancelPolicy(true);
        }
        public CompletableFuture<Frame> receiveAsync() throws IOException {
            if (stopped.get() || !reading.compareAndSet(false, true)) throw failure(Reason.CLOSED);
            CompletableFuture<Frame> result = new CompletableFuture<>();
            activeRead.set(result);
            try {
                if (stopped.get()) throw new RejectedExecutionException();
                reader.execute(() -> {
                    running.incrementAndGet();
                    Frame frame = null;
                    Exception error = null;
                    AtomicReference<ScheduledFuture<?>> alarm = new AtomicReference<>();
                    long[] firstByteAt = {0};
                    boolean[] started = {false};
                    InputStream watched = new FilterInputStream(input) {
                        private void observed(int count) throws IOException {
                            if (count <= 0 || started[0]) return;
                            started[0] = true;
                            firstByteAt[0] = System.nanoTime();
                            if (stopped.get()) throw failure(Reason.CLOSED);
                            alarm.set(timer.schedule(() -> {
                                if (result.completeExceptionally(failure(Reason.TIMEOUT))) Connection.this.close();
                            }, frameMillis, TimeUnit.MILLISECONDS));
                        }
                        @Override public int read() throws IOException { int b = input.read(); observed(b < 0 ? 0 : 1); return b; }
                        @Override public int read(byte[] bytes, int off, int len) throws IOException {
                            int count = input.read(bytes, off, len); observed(count); return count;
                        }
                    };
                    try {
                        frame = read(watched);
                        if (started[0] && System.nanoTime() - firstByteAt[0] >= TimeUnit.MILLISECONDS.toNanos(frameMillis))
                            error = failure(Reason.TIMEOUT);
                    }
                    catch (Exception e) { error = e instanceof BridgeException ? e : failure(Reason.PROTOCOL); }
                    finally {
                        ScheduledFuture<?> scheduled = alarm.get();
                        if (scheduled != null) scheduled.cancel(false);
                        activeRead.compareAndSet(result, null);
                        reading.set(false); running.decrementAndGet();
                    }
                    if (error == null) result.complete(frame); else result.completeExceptionally(error);
                    if (error instanceof BridgeException safe && safe.reason() == Reason.TIMEOUT) close();
                });
            } catch (RejectedExecutionException e) {
                activeRead.compareAndSet(result, null); reading.set(false); throw failure(Reason.CLOSED);
            }
            return result;
        }
        public Frame receive(long timeoutMillis) throws IOException { return await(receiveAsync(), timeoutMillis); }
        public void send(Frame frame, long timeoutMillis) throws IOException {
            byte[] bytes = encode(frame);
            if (stopped.get() || !writing.compareAndSet(false, true)) throw failure(Reason.CLOSED);
            CompletableFuture<Void> result = new CompletableFuture<>();
            try {
                writer.execute(() -> {
                    running.incrementAndGet();
                    Exception error = null;
                    try { output.write(bytes); output.flush(); }
                    catch (Exception e) { error = failure(Reason.DELIVERY); }
                    finally { writing.set(false); running.decrementAndGet(); }
                    if (error == null) result.complete(null); else result.completeExceptionally(error);
                });
            } catch (RejectedExecutionException e) { writing.set(false); throw failure(Reason.CLOSED); }
            await(result, timeoutMillis);
        }
        private <T> T await(CompletableFuture<T> result, long timeout) throws IOException {
            try { return result.get(Math.max(1, timeout), TimeUnit.MILLISECONDS); }
            catch (TimeoutException e) { close(); throw failure(Reason.TIMEOUT); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); close(); throw failure(Reason.CANCELLED); }
            catch (Exception e) {
                close();
                if (e.getCause() instanceof BridgeException safe) throw safe;
                throw failure(Reason.CLOSED);
            }
        }
        public boolean quiescent() { return running.get() == 0 && reader.isTerminated() && writer.isTerminated() && timer.isTerminated(); }
        public boolean stopped() { return stopped.get(); }
        @Override public void close() {
            if (!stopped.compareAndSet(false, true)) return;
            CompletableFuture<Frame> pending = activeRead.getAndSet(null);
            if (pending != null) pending.completeExceptionally(failure(Reason.CLOSED));
            reader.shutdownNow(); writer.shutdownNow(); timer.shutdownNow();
            running.incrementAndGet();
            Thread thread = new Thread(() -> { try { abort.run(); } catch (Exception ignored) { }
                finally { running.decrementAndGet(); } }, "model-bridge-abort");
            thread.setDaemon(true); thread.start();
        }
    }
    static ExecutorService daemon(String name) {
        return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, name); t.setDaemon(true); return t; });
    }
}
