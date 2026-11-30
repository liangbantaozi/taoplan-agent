package com.paicli.eval;

import com.paicli.llm.LlmClient;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import static com.paicli.eval.PublicBenchmarkModelProtocol.*;

/** Explicitly injected stream client; never discovers a host, provider, key or process. */
public final class PublicBenchmarkProxyLlm implements LlmClient, AutoCloseable {
    private final Connection connection;
    private final String session, identity;
    private final long timeoutMillis;
    private final ReentrantLock serial = new ReentrantLock(true);
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile long active;
    private long lastId;
    private boolean ready;

    public PublicBenchmarkProxyLlm(Connection connection, String session, String identity, long timeoutMillis) throws IOException {
        this.connection = Objects.requireNonNull(connection);
        hello(session, identity); // Same format validation as the broker, without sending anything.
        require(timeoutMillis > 0 && timeoutMillis <= 86_400_000L);
        this.session = session; this.identity = identity; this.timeoutMillis = timeoutMillis;
    }

    @Override public ChatResponse chat(List<Message> messages, List<Tool> tools) throws IOException {
        return chat(messages, tools, StreamListener.NO_OP);
    }
    @Override public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        boolean locked = false;
        try {
            locked = serial.tryLock(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!locked) throw failure(Reason.TIMEOUT);
            if (closed.get()) throw failure(Reason.CLOSED);
            handshake(deadline);
            require(lastId < Long.MAX_VALUE);
            long id = lastId + 1;
            Frame request = request(session, id, messages, tools);
            active = id;
            connection.send(request, remaining(deadline));
            Frame received = connection.receive(remaining(deadline));
            require(session.equals(received.sessionId()) && received.requestId() == id);
            if ("error".equals(received.type())) throw failure(Reason.valueOf(received.value().get("reason").textValue()));
            if ("cancelled".equals(received.type())) throw failure(Reason.CANCELLED);
            require("response".equals(received.type()));
            ChatResponse result = response(received);
            if (result.toolCalls() != null) for (ToolCall call : result.toolCalls())
                require(tools != null && tools.stream().anyMatch(tool -> tool.name().equals(call.function().name())));
            lastId = id;
            active = 0;
            StreamListener target = listener == null ? StreamListener.NO_OP : listener;
            // Complete, validated response only. No incremental rendering or raw stream output.
            if (result.reasoningContent() != null && !result.reasoningContent().isEmpty()) target.onReasoningDelta(result.reasoningContent());
            if (result.content() != null && !result.content().isEmpty()) target.onContentDelta(result.content());
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); close(); throw failure(Reason.CANCELLED);
        } catch (Exception e) {
            close();
            if (e instanceof BridgeException safe) throw safe;
            throw failure(Reason.PROTOCOL);
        } finally { active = 0; if (locked) serial.unlock(); }
    }

    private void handshake(long deadline) throws IOException {
        if (ready) return;
        // Idle belongs to the operation deadline; Connection starts its frame timer on the first byte.
        Frame hello = connection.receive(remaining(deadline));
        require("hello".equals(hello.type()) && session.equals(hello.sessionId())
                && identity.equals(hello.value().path("executionIdentitySha256").textValue()));
        connection.send(ready(session, identity), remaining(deadline));
        ready = true;
    }
    public void finish() throws IOException {
        boolean locked = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        try {
            locked = serial.tryLock(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!locked) throw failure(Reason.TIMEOUT);
            if (closed.get()) throw failure(Reason.CLOSED);
            handshake(deadline);
            connection.send(frame(session, "finish", object().put("lastRequestId", lastId).put("status", "completed")), remaining(deadline));
            Frame reply = connection.receive(remaining(deadline));
            require("closed".equals(reply.type()) && session.equals(reply.sessionId())
                    && reply.value().path("lastRequestId").longValue() == lastId
                    && "completed".equals(reply.value().path("status").textValue()));
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw failure(Reason.CANCELLED); }
        finally { close(); if (locked) serial.unlock(); }
    }
    /** Best-effort wire cancellation, followed by terminal transport abort; never resends a request. */
    public void cancel() {
        long id = active;
        if (id != 0 && !closed.get()) {
            try { connection.send(PublicBenchmarkModelProtocol.cancel(session, id), Math.min(100, timeoutMillis)); } catch (Exception ignored) { }
        }
        close();
    }
    private static long remaining(long deadline) throws IOException {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw failure(Reason.TIMEOUT);
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
    }
    @Override public void close() { if (closed.compareAndSet(false, true)) connection.close(); }
    public boolean quiescent() { return connection.quiescent(); }
    @Override public String getModelName() { return "glm-4.5-air"; }
    @Override public String getProviderName() { return "glm"; }
    @Override public int maxContextWindow() { return 200_000; }
    @Override public boolean supportsImageInput() { return false; }
    @Override public boolean supportsPromptCaching() { return false; }
}
