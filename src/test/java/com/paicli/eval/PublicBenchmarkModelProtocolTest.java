package com.paicli.eval;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.paicli.eval.PublicBenchmarkModelProtocol.*;

@Timeout(10)
class PublicBenchmarkModelProtocolTest {
    static final String SESSION = "a".repeat(32), IDENTITY = "b".repeat(64), CANARY = "PRIVATE_CANARY_never_persist";
    static LlmClient.Tool tool() { return new LlmClient.Tool("read_file", "read", object().put("type", "object")); }
    static Frame sample() throws IOException { return request(SESSION, 1, List.of(LlmClient.Message.user("中文\r\n🍑")), List.of(tool())); }
    static byte[] raw(String text) { return raw(text.getBytes(StandardCharsets.UTF_8)); }
    static byte[] raw(byte[] bytes) { return ByteBuffer.allocate(8 + bytes.length).putInt(0x54504c31).putInt(bytes.length).put(bytes).array(); }
    static BridgeException rejected(byte[] bytes) {
        BridgeException e = assertThrows(BridgeException.class, () -> read(new ByteArrayInputStream(bytes)));
        assertNull(e.getCause()); assertFalse(e.getMessage().contains(CANARY)); return e;
    }

    @Test void fragmentedAndCoalescedFramesPreserveUtf8() throws Exception {
        byte[] first = encode(sample()), second = encode(ready(SESSION, IDENTITY));
        ByteArrayOutputStream both = new ByteArrayOutputStream(); both.write(first); both.write(second);
        InputStream oneByte = new FilterInputStream(new ByteArrayInputStream(both.toByteArray())) {
            @Override public int read(byte[] b, int off, int len) throws IOException { return super.read(b, off, Math.min(1, len)); }
        };
        assertEquals("中文\r\n🍑", request(read(oneByte)).messages().get(0).content());
        assertEquals("ready", read(oneByte).type());
        assertEquals(-1, oneByte.read());
    }
    @Test void maliciousLengthsAreRejectedBeforeReadingBodies() {
        for (int length : new int[]{0, -1, Integer.MIN_VALUE, MAX_FRAME + 1, Integer.MAX_VALUE})
            rejected(ByteBuffer.allocate(8).putInt(0x54504c31).putInt(length).array());
        rejected(ByteBuffer.allocate(8).putInt(123).putInt(1).array());
    }
    @Test void invalidUtf8TruncationBomAndStdoutPollutionFailClosed() throws Exception {
        rejected(raw(new byte[]{(byte) 0xc3, (byte) 0x28}));
        rejected(new byte[]{0x54, 0x50});
        rejected(ByteBuffer.allocate(9).putInt(0x54504c31).putInt(10).put((byte) '{').array());
        rejected(raw("\ufeff" + sample().value()));
        rejected(("LOG " + CANARY + new String(encode(sample()), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
    }
    @Test void duplicateUnknownTrailingAndWrongTypesFailClosed() throws Exception {
        String json = sample().value().toString();
        rejected(raw(json.replace("\"requestId\":1", "\"requestId\":1,\"requestId\":1")));
        rejected(raw(json.substring(0, json.length()-1) + ",\"endpoint\":\"" + CANARY + "\"}"));
        rejected(raw(json + " {}"));
        rejected(raw(json.replace("\"requestId\":1", "\"requestId\":1.0")));
        rejected(raw(json.replace("\"requestId\":1", "\"requestId\":9223372036854775808")));
    }
    @Test void depthAndUnpairedSurrogateAndStringBytesAreBounded() throws Exception {
        var value = sample().value();
        var parameters = (com.fasterxml.jackson.databind.node.ObjectNode) value.get("tools").get(0).get("parameters");
        var cursor = parameters;
        for (int i=0;i<40;i++) cursor = cursor.putObject("x");
        rejected(raw(value.toString()));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(LlmClient.Message.user("\ud800")), List.of()));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(LlmClient.Message.user("桃".repeat(MAX_STRING/3+1))), List.of()));
    }
    @Test void exactFrameLimitAcceptedOneMoreByteRejected() throws Exception {
        String content = "x".repeat(MAX_STRING), reasoning = "y".repeat(MAX_STRING-2048);
        var usage = new Usage(1L, 2L, null);
        Frame preliminary = response(SESSION, 1, new LlmClient.ChatResponse("assistant", content, reasoning, null, 1, 2), usage);
        int extra = MAX_FRAME + 8 - encode(preliminary).length;
        String exact = reasoning + "y".repeat(extra);
        Frame boundary = response(SESSION, 1, new LlmClient.ChatResponse("assistant", content, exact, null, 1, 2), usage);
        assertEquals(MAX_FRAME+8, encode(boundary).length);
        assertEquals("response", read(new ByteArrayInputStream(encode(boundary))).type());
        Frame oversized = response(SESSION, 1, new LlmClient.ChatResponse("assistant", content, exact+"y", null, 1, 2), usage);
        assertThrows(BridgeException.class, () -> encode(oversized));
    }
    @Test void toolsMessagesAndResponseCountsAreLimited() throws Exception {
        assertThrows(BridgeException.class, () -> request(SESSION, 1, java.util.Collections.nCopies(513, LlmClient.Message.user("a")), List.of()));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(LlmClient.Message.user("x")), List.of(tool(), tool())));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(LlmClient.Message.user("x")), List.of(new LlmClient.Tool("execute_command", "bad", object()))));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(LlmClient.Message.user(List.of(LlmClient.ContentPart.imageUrl(CANARY)))), List.of()));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(new LlmClient.Message("alien", CANARY)), List.of()));
        assertThrows(BridgeException.class, () -> response(SESSION, 1, new LlmClient.ChatResponse("assistant", "", java.util.Collections.nCopies(17, call("a")), 0, 0), new Usage(0L,0L,null)));
    }
    static LlmClient.ToolCall call(String id) { return new LlmClient.ToolCall(id, new LlmClient.ToolCall.Function("read_file", "{}")); }
    @Test void historyToolCorrelationRejectsOrphansDuplicatesAndMissingResults() throws Exception {
        var assistant = LlmClient.Message.assistant("", List.of(call("id")));
        Frame valid = request(SESSION, 1, List.of(LlmClient.Message.user("x"), assistant, LlmClient.Message.tool("id", "ok")), List.of(tool()));
        assertEquals(3, request(valid).messages().size());
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(LlmClient.Message.tool("unknown", CANARY)), List.of()));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(assistant), List.of()));
        assertThrows(BridgeException.class, () -> request(SESSION, 1, List.of(assistant, LlmClient.Message.tool("id", "ok"), assistant, LlmClient.Message.tool("id", "ok")), List.of()));
    }
    @Test void usageDistinguishesMissingFromZeroAndDefensiveFrames() throws Exception {
        assertFalse(new Usage(null, 1L, null).complete());
        assertFalse(new Usage(-1L, 1L, null).complete());
        assertFalse(new Usage(1L, (long)Integer.MAX_VALUE+1, null).complete());
        assertFalse(new Usage(1L, 1L, 2L).complete());
        Frame f = sample(); f.value().put("requestId", 99);
        assertEquals(1, f.requestId());
        assertEquals(0, response(response(SESSION, 1, new LlmClient.ChatResponse("assistant", "ok", null, 0, 0), new Usage(0L,0L,null))).inputTokens());
    }
    @Test void blockedReadIsAbortedWithBoundedWait() throws Exception {
        BlockingInput in = new BlockingInput();
        Connection c = new Connection(in, new ByteArrayOutputStream(), in::release);
        long start = System.nanoTime();
        assertEquals(Reason.TIMEOUT, assertThrows(BridgeException.class, () -> c.receive(40)).reason());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start) < 1500);
        awaitStopped(c::quiescent);
        assertThrows(BridgeException.class, c::receiveAsync);
    }
    @Test void uncooperativeWriterIsReportedNotStoppedAndNeverReused() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        OutputStream output = new OutputStream() {
            @Override public void write(int b) { entered.countDown(); ignoreInterrupts(release); }
            @Override public void write(byte[] b) { write(0); }
        };
        Connection c = new Connection(new ByteArrayInputStream(new byte[0]), output, () -> { });
        try {
            assertThrows(BridgeException.class, () -> c.send(hello(SESSION, IDENTITY), 40));
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertFalse(c.quiescent());
            assertThrows(BridgeException.class, () -> c.send(hello(SESSION, IDENTITY), 40));
        } finally { release.countDown(); c.close(); }
        awaitStopped(c::quiescent);
    }
    @Test void firstByteStartsIndependentDeadlineWithoutSpawningReplacementReaders() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger(), aborts = new AtomicInteger();
        InputStream input = new InputStream() {
            @Override public int read() {
                if (reads.incrementAndGet() == 1) return 0x54;
                ignoreInterrupts(release); return -1;
            }
        };
        Connection c = new Connection(input, new ByteArrayOutputStream(), aborts::incrementAndGet, 60);
        try {
            CompletableFuture<Frame> waiting = c.receiveAsync();
            ExecutionException e = assertThrows(ExecutionException.class, () -> waiting.get(1, TimeUnit.SECONDS));
            assertEquals(Reason.TIMEOUT, ((BridgeException)e.getCause()).reason());
            assertFalse(c.quiescent());
            for (int i=0;i<5;i++) assertThrows(BridgeException.class,c::receiveAsync);
            assertEquals(2,reads.get());
        } finally { release.countDown(); c.close(); }
        awaitStopped(c::quiescent); assertEquals(1,aborts.get());
    }
    @Test void idleDoesNotConsumeFrameDeadlineAndEachFrameGetsFreshTimer() throws Exception {
        CountDownLatch begin = new CountDownLatch(1);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); bytes.write(encode(sample())); bytes.write(encode(ready(SESSION,IDENTITY)));
        InputStream input = new FilterInputStream(new ByteArrayInputStream(bytes.toByteArray())) {
            @Override public int read() throws IOException { ignoreInterrupts(begin); return super.read(); }
        };
        Connection c = new Connection(input,new ByteArrayOutputStream(),begin::countDown,60);
        try {
            CompletableFuture<Frame> waiting=c.receiveAsync();
            assertThrows(TimeoutException.class,()->waiting.get(150,TimeUnit.MILLISECONDS));
            assertFalse(c.stopped()); begin.countDown();
            assertEquals("request",waiting.get(1,TimeUnit.SECONDS).type());
            assertEquals("ready",c.receive(1000).type());
        } finally { begin.countDown();c.close(); }
        awaitStopped(c::quiescent);
    }
    @Test void overallWaitAndExplicitCloseBeatLongerFrameDeadline() throws Exception {
        for(boolean cancel:List.of(false,true)) {
            CountDownLatch release=new CountDownLatch(1);AtomicInteger reads=new AtomicInteger();
            InputStream input=new InputStream(){public int read(){if(reads.incrementAndGet()==1)return 0x54;ignoreInterrupts(release);return -1;}};
            Connection c=new Connection(input,new ByteArrayOutputStream(),release::countDown,1000);
            try {
                if(cancel){CompletableFuture<Frame> future=c.receiveAsync();c.close();
                    ExecutionException e=assertThrows(ExecutionException.class,()->future.get(1,TimeUnit.SECONDS));
                    assertEquals(Reason.CLOSED,((BridgeException)e.getCause()).reason());
                }else assertEquals(Reason.TIMEOUT,assertThrows(BridgeException.class,()->c.receive(30)).reason());
            }finally{release.countDown();c.close();}awaitStopped(c::quiescent);
        }
    }
    static void ignoreInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        for (;;) { try { latch.await(); break; } catch (InterruptedException e) { interrupted=true; } }
        if (interrupted) Thread.currentThread().interrupt();
    }
    static class BlockingInput extends InputStream {
        private final CountDownLatch closed = new CountDownLatch(1);
        @Override public int read() { ignoreInterrupts(closed); return -1; }
        void release() { closed.countDown(); }
    }
    static void awaitStopped(java.util.function.BooleanSupplier stopped) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
        while (!stopped.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(5);
        assertTrue(stopped.getAsBoolean());
    }
    static final class Pair implements AutoCloseable {
        final PipedInputStream hostIn = new PipedInputStream(65536), clientIn = new PipedInputStream(65536);
        final PipedOutputStream hostOut, clientOut;
        final Connection host, client;
        Pair() throws IOException { this(10_000); }
        Pair(long frameMillis) throws IOException {
            hostOut = new PipedOutputStream(clientIn); clientOut = new PipedOutputStream(hostIn);
            host = new Connection(hostIn, hostOut, () -> shut(hostIn, hostOut),frameMillis);
            client = new Connection(clientIn, clientOut, () -> shut(clientIn, clientOut),frameMillis);
        }
        static void shut(Closeable... streams) { for (Closeable s : streams) try { s.close(); } catch (IOException ignored) { } }
        @Override public void close() { host.close(); client.close(); shut(hostIn,hostOut,clientIn,clientOut); }
    }
}
