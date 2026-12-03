package com.paicli.eval;

import com.paicli.llm.LlmClient;
import okhttp3.*;
import okio.Buffer;
import okio.Timeout;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static com.paicli.eval.PublicBenchmarkModelProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.paicli.eval.PublicBenchmarkModelBroker.*;

class PublicBenchmarkGlmTransportTest {
    @Test @org.junit.jupiter.api.Timeout(15)
    void loopbackCallTimeoutBeforeCompleteHeadersHasNoHeadersAvailable() throws Exception {
        loopbackTimeout(false);
    }
    @Test @org.junit.jupiter.api.Timeout(15)
    void loopbackCallTimeoutAfterHeadersStopsBodyBeforeParse() throws Exception {
        loopbackTimeout(true);
    }
    private void loopbackTimeout(boolean bodyWait) throws Exception {
        var server = new okhttp3.mockwebserver.MockWebServer();
        var client = PublicBenchmarkGlmTransport.hardenedClient();
        var attempts = new AtomicInteger();
        var trace = new HttpTrace();
        // No TLS, provider, DNS fallback, disk cache, or external interface is involved.
        server.start(java.net.InetAddress.getByAddress(new byte[]{127,0,0,1}), 0);
        var loopback = new HttpUrl.Builder().scheme("http").host("127.0.0.1")
                .port(server.getPort()).addPathSegment("synthetic").build();
        var transport = new PublicBenchmarkGlmTransport("LOOPBACK_KEY_CANARY", request -> {
            attempts.incrementAndGet();
            assertSame(trace, request.tag(HttpTrace.class));
            assertEquals("POST", request.method());
            assertEquals("Bearer LOOPBACK_KEY_CANARY", request.header("Authorization"));
            return client.newCall(request.newBuilder().url(loopback).build());
        });
        try {
            server.enqueue(bodyWait
                    ? new okhttp3.mockwebserver.MockResponse().setBody("BODY_CANARY")
                        .setBodyDelay(2, java.util.concurrent.TimeUnit.SECONDS)
                    : new okhttp3.mockwebserver.MockResponse()
                        .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE));
            transport.callTimeout(1000);
            var error = assertThrows(BridgeException.class, () -> transport.call(input(), trace));
            assertEquals(Reason.TRANSPORT, error.reason());
            // takeRequest is bounded even if setup or the client failed before dispatch.
            assertNotNull(server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, server.getRequestCount()); assertEquals(1, attempts.get());
            var snapshot = trace.snapshot(); var observed = events(snapshot);
            assertTrue(snapshot.transportFinished()); assertFalse(snapshot.eventsMayBeIncomplete());
            assertTrue(observed.containsAll(List.of(HttpEvent.CALL_START, HttpEvent.REQUEST_HEADERS_END,
                    HttpEvent.REQUEST_BODY_END, HttpEvent.CALL_FAILED, HttpEvent.TRANSPORT_FAILED,
                    HttpEvent.TRANSPORT_EXIT)));
            assertEquals(bodyWait, observed.contains(HttpEvent.RESPONSE_HEADERS_AVAILABLE));
            assertEquals(bodyWait, observed.contains(HttpEvent.RESPONSE_HEADERS_END));
            assertEquals(bodyWait, observed.contains(HttpEvent.READ_BODY_ENTER));
            assertFalse(observed.contains(HttpEvent.READ_BODY_EXIT));
            assertFalse(observed.contains(HttpEvent.PARSE_ENTER)); assertFalse(observed.contains(HttpEvent.PARSE_EXIT));
            assertFalse(observed.contains(HttpEvent.CALL_END));
            var failed = snapshot.events().stream().filter(e -> e.event() == HttpEvent.TRANSPORT_FAILED)
                    .findFirst().orElseThrow();
            assertTrue(List.of(ExceptionKind.IO, ExceptionKind.INTERRUPTED_IO, ExceptionKind.SOCKET_TIMEOUT)
                    .contains(failed.exceptionKind()));
            // A local timer may surface ordinary IO: do not require SocketTimeoutException.
            assertTrue(snapshot.events().get(snapshot.events().size()-1).atMillis() < 5000);
            String safe = JSON.writeValueAsString(snapshot);
            assertFalse(safe.contains("CANARY")); assertFalse(safe.contains("127.0.0.1"));
            assertFalse(error.getMessage().contains("CANARY")); assertNull(error.getCause());
        } finally {
            transport.cancel(); client.dispatcher().cancelAll(); client.connectionPool().evictAll();
            client.dispatcher().executorService().shutdownNow();
            server.shutdown();
            assertTrue(client.dispatcher().executorService().awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS));
        }
    }
    static List<HttpEvent> events(HttpSnapshot snapshot) { return snapshot.events().stream().map(HttpObservation::event).toList(); }
    @Test void inFlightSnapshotsSeparateExecuteWaitFromBodyReadAndCancelOwnedIo()throws Exception {
        for(boolean bodyWait:List.of(false,true)) {
            var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
            var trace=new HttpTrace();Call call=mock(Call.class);when(call.timeout()).thenReturn(new Timeout());
            doAnswer(invocation->{release.countDown();return null;}).when(call).cancel();
            when(call.execute()).thenAnswer(invocation->{
                if(!bodyWait){entered.countDown();release.await();throw new IOException("PRIVATE_HEADER_CANARY");}
                ResponseBody body=new ResponseBody(){public MediaType contentType(){return null;}public long contentLength(){return -1;}
                    public okio.BufferedSource source(){return okio.Okio.buffer(new okio.Source(){
                        public long read(Buffer buffer,long count)throws IOException {entered.countDown();
                            try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}
                            throw new IOException("PRIVATE_BODY_CANARY");}
                        public Timeout timeout(){return Timeout.NONE;}public void close(){} });}};
                return new Response.Builder().request(new okhttp3.Request.Builder().url(PublicBenchmarkGlmTransport.URL).build())
                    .protocol(Protocol.HTTP_1_1).code(200).message("synthetic").body(body).build();
            });
            var transport=new PublicBenchmarkGlmTransport("synthetic",request->call);
            var done=new java.util.concurrent.CompletableFuture<Boolean>();
            Thread worker=new Thread(()->{try{transport.call(input(),trace);done.complete(false);}catch(IOException e){done.complete(true);}});
            worker.setDaemon(true);worker.start();
            try {
                assertTrue(entered.await(1,java.util.concurrent.TimeUnit.SECONDS));var frozen=trace.snapshot();
                assertFalse(frozen.transportFinished());assertTrue(frozen.eventsMayBeIncomplete());
                assertTrue(events(frozen).contains(HttpEvent.EXECUTE_ENTER));
                assertEquals(bodyWait,events(frozen).contains(HttpEvent.READ_BODY_ENTER));
                assertFalse(events(frozen).contains(HttpEvent.READ_BODY_EXIT));assertFalse(events(frozen).contains(HttpEvent.PARSE_ENTER));
                transport.cancel();verify(call).cancel();assertTrue(done.get(1,java.util.concurrent.TimeUnit.SECONDS));
                worker.join(1000);assertFalse(worker.isAlive());assertTrue(trace.snapshot().transportFinished());
                assertFalse(frozen.transportFinished());assertFalse(JSON.writeValueAsString(trace.snapshot()).contains("CANARY"));
            } finally {release.countDown();transport.cancel();worker.join(1000);}
        }
    }
    @Test void listenerIsBoundedImmutableAndNeverRetainsHttpArguments() throws Exception {
        var now = new java.util.concurrent.atomic.AtomicLong(); var trace = new HttpTrace(now::get);
        var listener = PublicBenchmarkGlmTransport.listener(trace);
        listener.callStart(null); now.set(7_000_000); listener.dnsStart(null, "PRIVATE_HOST_CANARY");
        listener.dnsEnd(null, "PRIVATE_HOST_CANARY", List.of()); listener.connectStart(null, null, null);
        listener.secureConnectStart(null); listener.secureConnectEnd(null, null); listener.connectEnd(null,null,null,null);
        listener.connectionAcquired(null,null); listener.requestHeadersEnd(null,null); listener.requestBodyEnd(null,42);
        listener.responseHeadersStart(null); listener.responseHeadersEnd(null,null); listener.responseBodyStart(null);
        listener.responseBodyEnd(null,42); listener.callEnd(null);
        var frozen = trace.snapshot(); assertFalse(frozen.transportFinished()); assertTrue(frozen.eventsMayBeIncomplete());
        assertEquals(7, frozen.events().get(1).atMillis());
        assertEquals(List.of(HttpEvent.CALL_START,HttpEvent.DNS_START,HttpEvent.DNS_END,HttpEvent.CONNECT_START,
                HttpEvent.TLS_START,HttpEvent.TLS_END,HttpEvent.CONNECT_END,HttpEvent.CONNECTION_ACQUIRED,
                HttpEvent.REQUEST_HEADERS_END,HttpEvent.REQUEST_BODY_END,HttpEvent.RESPONSE_HEADERS_AVAILABLE,
                HttpEvent.RESPONSE_HEADERS_END,HttpEvent.RESPONSE_BODY_AVAILABLE,HttpEvent.RESPONSE_BODY_END,HttpEvent.CALL_END),events(frozen));
        for(int i=0;i<100;i++)listener.callFailed(null,new java.net.SocketTimeoutException("PRIVATE_CAUSE_CANARY"));
        trace.finished(); var last=trace.snapshot(); assertEquals(64,last.events().size());assertEquals(52,last.droppedEvents());
        assertTrue(last.eventsMayBeIncomplete());assertTrue(last.transportFinished());assertEquals(15,frozen.events().size());
        assertThrows(UnsupportedOperationException.class,()->frozen.events().clear());
        assertFalse(JSON.writeValueAsString(last).contains("CANARY"));
        var reused=new HttpTrace();var reuseListener=PublicBenchmarkGlmTransport.listener(reused);
        reuseListener.callStart(null);reuseListener.connectionAcquired(null,null);reuseListener.callEnd(null);reused.finished();
        assertFalse(events(reused.snapshot()).contains(HttpEvent.DNS_START));assertFalse(events(reused.snapshot()).contains(HttpEvent.TLS_START));
    }
    @Test void executeBodyAndParseFailuresHaveDistinctSafeStagesAndOriginalReason() throws Exception {
        for(int phase=0;phase<3;phase++) {
            var trace=new HttpTrace();Call call=mock(Call.class);when(call.timeout()).thenReturn(new Timeout());
            final int selected=phase;
            when(call.execute()).thenAnswer(invocation->{
                if(selected==0)throw new java.net.SocketTimeoutException("PRIVATE_SOCKET_CANARY");
                ResponseBody body=selected==2?ResponseBody.create("PRIVATE_PARSE_CANARY",MediaType.get("application/json")):
                    new ResponseBody(){public MediaType contentType(){return null;}public long contentLength(){return -1;}
                        public okio.BufferedSource source(){return okio.Okio.buffer(new okio.Source(){
                            public long read(Buffer buffer,long count)throws IOException {throw new java.io.InterruptedIOException("PRIVATE_BODY_CANARY");}
                            public Timeout timeout(){return Timeout.NONE;}public void close(){} });}};
                return new Response.Builder().request(new okhttp3.Request.Builder().url(PublicBenchmarkGlmTransport.URL).build())
                    .protocol(Protocol.HTTP_1_1).code(200).message("synthetic").body(body).build();
            });
            var attempts=new AtomicInteger();var transport=new PublicBenchmarkGlmTransport("PRIVATE_KEY_CANARY",request->{
                attempts.incrementAndGet();assertSame(trace,request.tag(HttpTrace.class));return call;});
            var failure=assertThrows(BridgeException.class,()->transport.call(input(),trace));assertEquals(Reason.TRANSPORT,failure.reason());
            assertEquals(1,attempts.get());assertNull(failure.getCause());var snapshot=trace.snapshot();assertTrue(snapshot.transportFinished());
            assertEquals(phase>0,events(snapshot).contains(HttpEvent.READ_BODY_ENTER));
            assertEquals(phase==2,events(snapshot).contains(HttpEvent.READ_BODY_EXIT));
            assertEquals(phase==2,events(snapshot).contains(HttpEvent.PARSE_ENTER));assertFalse(events(snapshot).contains(HttpEvent.PARSE_EXIT));
            assertEquals(phase==0?ExceptionKind.SOCKET_TIMEOUT:phase==1?ExceptionKind.INTERRUPTED_IO:ExceptionKind.IO,
                snapshot.events().stream().filter(e->e.event()==HttpEvent.TRANSPORT_FAILED).findFirst().orElseThrow().exceptionKind());
            assertFalse(JSON.writeValueAsString(snapshot).contains("CANARY"));
        }
    }
    @Test void successfulBodyParsingAndHardenedListenerFactoryUseSameCallTag()throws Exception {
        var f=fake(200,SUCCESS);var trace=new HttpTrace();f.transport.call(input(),trace);
        assertTrue(events(trace.snapshot()).containsAll(List.of(HttpEvent.READ_BODY_ENTER,HttpEvent.READ_BODY_EXIT,HttpEvent.PARSE_ENTER,HttpEvent.PARSE_EXIT)));
        assertFalse(trace.snapshot().eventsMayBeIncomplete());
        var request=new okhttp3.Request.Builder().url(PublicBenchmarkGlmTransport.URL).tag(HttpTrace.class,trace).build();
        Call call=mock(Call.class);when(call.request()).thenReturn(request);
        PublicBenchmarkGlmTransport.hardenedClient().eventListenerFactory().create(call).callStart(call);
        assertTrue(events(trace.snapshot()).contains(HttpEvent.CALL_START));
        assertEquals(ExceptionKind.IO,PublicBenchmarkGlmTransport.exceptionKind(new IOException("secret")));
        assertEquals(ExceptionKind.OTHER,PublicBenchmarkGlmTransport.exceptionKind(new IllegalStateException("secret")));
        assertEquals(ExceptionKind.BRIDGE,PublicBenchmarkGlmTransport.exceptionKind(failure(Reason.TIMEOUT)));
    }
    static final String SUCCESS = "{\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3},\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"done\"}}]}";
    static PublicBenchmarkModelProtocol.Request input() { return new PublicBenchmarkModelProtocol.Request(List.of(LlmClient.Message.user("authorized text")), List.of()); }
    private record Fixture(PublicBenchmarkGlmTransport transport, Call call, AtomicInteger attempts, java.util.List<okhttp3.Request> requests) { }
    private Fixture fake(int status, String payload) throws Exception {
        Call call = mock(Call.class); when(call.timeout()).thenReturn(new Timeout());
        var requests = new java.util.ArrayList<okhttp3.Request>(); var attempts = new AtomicInteger();
        Call.Factory factory = request -> {
            requests.add(request); attempts.incrementAndGet();
            try { when(call.execute()).thenReturn(new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(status).message("synthetic").body(ResponseBody.create(payload, MediaType.get("application/json"))).build()); }
            catch (IOException e) { throw new AssertionError(e); }
            return call;
        };
        return new Fixture(new PublicBenchmarkGlmTransport("TEST_KEY_CANARY", factory), call, attempts, requests);
    }
    @Test void fixedEndpointNonStreamingAndKnownUsage() throws Exception {
        var f = fake(200, SUCCESS); f.transport.callTimeout(1234); var reply = f.transport.call(input());
        assertEquals(7L, reply.usage().inputTokens()); assertEquals(3L, reply.usage().outputTokens());
        assertNull(reply.usage().cachedInputTokens()); assertEquals("done", reply.response().content());
        var request = f.requests.get(0); assertEquals(PublicBenchmarkGlmTransport.URL, request.url().toString());
        assertEquals("POST", request.method()); var buffer = new Buffer(); request.body().writeTo(buffer);
        var json = JSON.readTree(buffer.readUtf8()); assertEquals("glm-4.5-air", json.get("model").textValue());
        assertFalse(json.get("stream").booleanValue()); assertFalse(json.toString().contains("TEST_KEY_CANARY"));
        assertEquals(1234_000_000L, f.call.timeout().timeoutNanos());
    }
    @Test void errorsNeverRetryOrExposeBody() throws Exception {
        for (int status : new int[]{301,401,429,500}) {
            var f = fake(status, "PRIVATE_ERROR_CANARY"); var e = assertThrows(IOException.class, () -> f.transport.call(input()));
            assertFalse(e.getMessage().contains("CANARY")); assertNull(e.getCause()); assertEquals(1, f.attempts.get());
        }
    }
    @Test void missingNegativeAndOverflowUsageStayUnknown() throws Exception {
        for (String usage : List.of("{}", "{\"prompt_tokens\":-1,\"completion_tokens\":2}",
                "{\"prompt_tokens\":2147483648,\"completion_tokens\":2}", "{\"prompt_tokens\":1.5,\"completion_tokens\":2}")) {
            var f = fake(200, "{\"usage\":" + usage + ",\"choices\":[]}");
            assertThrows(IOException.class, () -> f.transport.call(input())); assertEquals(1, f.attempts.get());
        }
    }
    @Test void knownUsageSurvivesMalformedAnswer() throws Exception {
        var f = fake(200, "{\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3},\"choices\":[]}");
        var reply = f.transport.call(input()); assertNull(reply.response()); assertTrue(reply.usage().complete());
    }
    @Test void malformedDuplicateAndOversizedBodyFailWithoutPayload() throws Exception {
        for (String body : List.of("PRIVATE_RAW_CANARY", "{\"usage\":{},\"usage\":{}}", "x".repeat(MAX_FRAME + 1))) {
            var f = fake(200, body); var error = assertThrows(IOException.class, () -> f.transport.call(input()));
            assertFalse(error.getMessage().contains("PRIVATE")); assertNull(error.getCause());
        }
    }
    @Test void cancelBeforeCallStopsExecutionAndInFlightCancellationUsesOwnedCall() throws Exception {
        var f = fake(200, SUCCESS); f.transport.cancel(); assertThrows(IOException.class, () -> f.transport.call(input()));
        verify(f.call, never()).execute();
        var g = fake(200, SUCCESS);
        when(g.call.execute()).thenAnswer(invocation -> { g.transport.cancel(); return new Response.Builder()
                .request(new okhttp3.Request.Builder().url(PublicBenchmarkGlmTransport.URL).build()).protocol(Protocol.HTTP_1_1)
                .code(200).message("synthetic").body(ResponseBody.create(SUCCESS, MediaType.get("application/json"))).build(); });
        // Factory configures a response on dispatch; exercise cancel callback with a separate injected factory.
        var t = new PublicBenchmarkGlmTransport("synthetic", request -> g.call);
        when(g.call.execute()).thenAnswer(invocation -> { t.cancel(); throw new IOException("PRIVATE_CANARY"); });
        assertThrows(IOException.class, () -> t.call(input())); verify(g.call).cancel();
    }
    @Test void hardenedConfigurationAndTimeoutBounds() throws Exception {
        var client = PublicBenchmarkGlmTransport.hardenedClient(); assertFalse(client.retryOnConnectionFailure());
        assertFalse(client.followRedirects()); assertFalse(client.followSslRedirects()); assertEquals(Proxy.NO_PROXY, client.proxy());
        assertNull(client.cache()); assertTrue(client.interceptors().isEmpty()); assertTrue(client.networkInterceptors().isEmpty());
        var f = fake(200, SUCCESS); assertThrows(IOException.class, () -> f.transport.callTimeout(0));
        assertThrows(IOException.class, () -> f.transport.callTimeout(120001));
        assertEquals(10_000, client.connectTimeoutMillis());
        assertEquals(120_000, client.callTimeoutMillis());
        assertEquals(120_000, client.readTimeoutMillis());
        assertEquals(120_000, client.writeTimeoutMillis());
        f.transport.call(input());
        assertEquals(120_000_000_000L, f.call.timeout().timeoutNanos());
        f.transport.callTimeout(120_000); f.transport.call(input());
        assertEquals(120_000_000_000L, f.call.timeout().timeoutNanos());
    }
    @Test void unsupportedImageIsRejectedBeforeDispatch() throws Exception {
        var f = fake(200, SUCCESS);
        assertThrows(IOException.class, () -> f.transport.call(new PublicBenchmarkModelProtocol.Request(List.of(LlmClient.Message.user(List.of(LlmClient.ContentPart.imageUrl("https://synthetic.invalid/image")))), List.of())));
        assertEquals(0, f.attempts.get());
    }
    @Test void rejectedConcurrentCallCannotDetachTheOwnedCancellationHandle()throws Exception {
        Call first=mock(Call.class),second=mock(Call.class);when(first.timeout()).thenReturn(new Timeout());when(second.timeout()).thenReturn(new Timeout());
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var counter=new AtomicInteger();
        when(first.execute()).thenAnswer(invocation->{entered.countDown();release.await(3,java.util.concurrent.TimeUnit.SECONDS);throw new IOException("PRIVATE_CANARY");});
        doAnswer(invocation->{release.countDown();return null;}).when(first).cancel();
        var transport=new PublicBenchmarkGlmTransport("synthetic",request->counter.getAndIncrement()==0?first:second);
        var completion=new java.util.concurrent.CompletableFuture<Boolean>();
        Thread worker=new Thread(()->{try{transport.call(input());completion.complete(false);}catch(IOException expected){completion.complete(true);}},"fake-http-owner");
        worker.setDaemon(true);worker.start();assertTrue(entered.await(1,java.util.concurrent.TimeUnit.SECONDS));
        assertThrows(IOException.class,()->transport.call(input()));transport.cancel();verify(first).cancel();verify(second,never()).execute();
        assertTrue(completion.get(1,java.util.concurrent.TimeUnit.SECONDS));worker.join(1000);assertFalse(worker.isAlive());
    }}
