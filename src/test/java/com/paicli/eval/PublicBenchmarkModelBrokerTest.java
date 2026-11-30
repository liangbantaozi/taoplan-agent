package com.paicli.eval;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.paicli.eval.PublicBenchmarkModelProtocol.*;
import static com.paicli.eval.PublicBenchmarkModelProtocolTest.*;
import static com.paicli.eval.PublicBenchmarkModelBroker.*;

@Timeout(15)
class PublicBenchmarkModelBrokerTest {
    @TempDir Path temp;
    @Test void minimalEnvironmentPreservesExplicitDockerDirectoryOnly() throws Exception {
        Path directory=Files.createDirectory(temp.resolve("docker config"));
        Map<String,String> source=new HashMap<>(Map.of("Path","synthetic-path","TEMP",temp.toString(),
                "TMP",temp.toString(),"SystemRoot","synthetic-root","WINDIR","synthetic-windir",
                "docker_config",directory.toString(),"GLM_API_KEY","SYNTHETIC_SECRET",
                "DOCKER_HOST","synthetic-host","DOCKER_CONTEXT","synthetic-context","HOME","synthetic-home"));
        Map<String,String> before=Map.copyOf(source);
        var environment=minimalEnvironment(source);
        assertEquals(Map.of("Path","synthetic-path","TEMP",temp.toString(),"TMP",temp.toString(),
                "SystemRoot","synthetic-root","WINDIR","synthetic-windir",
                "DOCKER_CONFIG",directory.toRealPath().toString()),environment);
        assertEquals(before,source);
    }
    @Test void minimalEnvironmentDoesNotInventDockerDirectory() throws Exception {
        assertEquals(Map.of("PATH","synthetic-path"),minimalEnvironment(Map.of("PATH","synthetic-path")));
        assertTrue(minimalEnvironment(Map.of()).isEmpty());
    }
    @Test void minimalEnvironmentRejectsInvalidExplicitDockerDirectory() throws Exception {
        Path file=Files.writeString(temp.resolve("file"),"synthetic");
        for(String value:List.of("", " ", "relative/docker", temp.resolve("missing").toString(),
                file.toString(),temp+"\n",temp+"\u0000")) {
            IOException error=assertThrows(IOException.class,()->minimalEnvironment(Map.of("DOCKER_CONFIG",value)));
            assertEquals("invalid Docker config directory",error.getMessage());
            assertNull(error.getCause());
        }
        Map<String,String> nullValue=new HashMap<>();nullValue.put("DOCKER_CONFIG",null);
        assertThrows(IOException.class,()->minimalEnvironment(nullValue));
        assertThrows(IOException.class,()->minimalEnvironment(Map.of("DOCKER_CONFIG",temp.toString(),
                "docker_config",temp.toString())));
    }
    static final List<LlmClient.Message> MESSAGES=List.of(LlmClient.Message.user(CANARY));
    static Limits limits(){return new Limits(5,1000,4000,1000,1000);}
    // Manual listener callbacks exercise harness semantics, never real OkHttp/GLM timing.
    static final class CompositeWait implements Transport, AutoCloseable {
        final java.util.concurrent.atomic.AtomicLong now=new java.util.concurrent.atomic.AtomicLong(TimeUnit.SECONDS.toNanos(9));
        final java.util.concurrent.atomic.AtomicLong httpNow=new java.util.concurrent.atomic.AtomicLong(TimeUnit.SECONDS.toNanos(900));
        final List<HttpTrace> traces=new CopyOnWriteArrayList<>();
        final AtomicInteger newCalls=new AtomicInteger(),executes=new AtomicInteger();
        final CountDownLatch entered=new CountDownLatch(1),cancelled=new CountDownLatch(1),release=new CountDownLatch(1),exited=new CountDownLatch(1);
        final okhttp3.Call first=org.mockito.Mockito.mock(okhttp3.Call.class),second=org.mockito.Mockito.mock(okhttp3.Call.class);
        final PublicBenchmarkGlmTransport adapter;
        final boolean bodyWait;
        CompositeWait(boolean bodyWait)throws Exception {
            this.bodyWait=bodyWait;
            org.mockito.Mockito.when(first.timeout()).thenReturn(new okio.Timeout());
            org.mockito.Mockito.when(second.timeout()).thenReturn(new okio.Timeout());
            org.mockito.Mockito.doAnswer(i->{cancelled.countDown();return null;}).when(second).cancel();
            adapter=new PublicBenchmarkGlmTransport("SYNTHETIC_KEY_CANARY",request->{
                int index=newCalls.getAndIncrement();assertTrue(index<2,"no retry");
                var call=index==0?first:second;var trace=request.tag(HttpTrace.class);
                var listener=PublicBenchmarkGlmTransport.listener(trace);
                try {
                    var buffer=new okio.Buffer();request.body().writeTo(buffer);var payload=JSON.readTree(buffer.readUtf8());
                    assertFalse(payload.path("stream").asBoolean());assertFalse(payload.has("thinking"));assertFalse(payload.has("max_tokens"));
                    org.mockito.Mockito.when(call.execute()).thenAnswer(i->{
                        executes.incrementAndGet();listener.callStart(call);
                        httpNow.addAndGet(TimeUnit.MILLISECONDS.toNanos(5));listener.connectionAcquired(call,null);
                        httpNow.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));listener.requestHeadersEnd(call,request);
                        httpNow.addAndGet(TimeUnit.MILLISECONDS.toNanos(4));listener.requestBodyEnd(call,1);
                        if(index==1 && !bodyWait){waitForCancel(listener,call);throw new AssertionError("unreachable");}
                        listener.responseHeadersStart(call);listener.responseHeadersEnd(call,null);
                        okhttp3.ResponseBody body=index==0?okhttp3.ResponseBody.create(
                            "{\"usage\":{\"prompt_tokens\":2977,\"completion_tokens\":219,\"prompt_tokens_details\":{\"cached_tokens\":43}},\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"synthetic\"}}]}",okhttp3.MediaType.get("application/json")):
                            new okhttp3.ResponseBody(){public okhttp3.MediaType contentType(){return null;}public long contentLength(){return -1;}
                                public okio.BufferedSource source(){return okio.Okio.buffer(new okio.Source(){
                                    public long read(okio.Buffer buffer,long count)throws IOException{waitForCancel(listener,call);return -1;}
                                    public okio.Timeout timeout(){return okio.Timeout.NONE;}public void close(){} });}};
                        return new okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("synthetic").body(body).build();
                    });
                }catch(IOException e){throw new AssertionError(e);}
                return call;
            });
        }
        void waitForCancel(okhttp3.EventListener listener,okhttp3.Call call)throws IOException {
            entered.countDown();now.set(TimeUnit.SECONDS.toNanos(9)+TimeUnit.MILLISECONDS.toNanos(125214));
            // Broker shutdown interrupts the worker as well as cancelling Call. Keep this fake
            // alive for the explicitly released late IO, with one bounded wait per latch.
            boolean interrupted=false;
            for(var latch:List.of(cancelled,release)) {
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while(latch.getCount()>0) {
                    long remaining=until-System.nanoTime();assertTrue(remaining>0,"bounded fake release");
                    try {assertTrue(latch.await(remaining,TimeUnit.NANOSECONDS));}
                    catch(InterruptedException e){interrupted=true;}
                }
            }
            if(interrupted)Thread.currentThread().interrupt();
            httpNow.addAndGet(TimeUnit.MILLISECONDS.toNanos(120005));
            IOException error=new IOException("SYNTHETIC_IO_CANARY");listener.callFailed(call,error);throw error;
        }
        void secondDispatch(){now.set(TimeUnit.SECONDS.toNanos(9)+TimeUnit.MILLISECONDS.toNanos(5213));}
        public HttpTrace newDiagnostic(){var trace=new HttpTrace(httpNow::get);traces.add(trace);return trace;}
        public Reply call(Request request){throw new AssertionError("diagnostic overload required");}
        public Reply call(Request request,HttpTrace trace)throws Exception {
            try{return adapter.call(request,trace);}finally{if(traces.indexOf(trace)==1)exited.countDown();}
        }
        public void callTimeout(long millis)throws IOException{adapter.callTimeout(millis);}
        public void cancel(){adapter.cancel();}
        void finishWait()throws Exception {release.countDown();assertTrue(exited.await(1,TimeUnit.SECONDS));}
        void assertFrozen(Result result)throws Exception {
            assertEquals(2,newCalls.get());assertEquals(2,executes.get());assertEquals(2,result.dispatchAttempts());
            assertEquals(Reason.TIMEOUT,result.reason());assertEquals(UsageState.UNKNOWN,result.usageState());
            assertEquals(2977,result.knownInputTokens());assertEquals(219,result.knownOutputTokens());
            assertEquals(3196,result.knownInputTokens()+result.knownOutputTokens());
            var firstTiming=result.callDiagnostics().get(0);var timing=result.callDiagnostics().get(1);
            assertEquals(List.of(1L,2L),result.callDiagnostics().stream().map(CallDiagnostic::callId).toList());
            assertEquals(State.DELIVERED,firstTiming.terminalState());assertTrue(firstTiming.terminalHttpSnapshot().transportFinished());
            assertFalse(firstTiming.terminalHttpSnapshot().brokerCancelRequested());
            assertEquals(State.TERMINAL_UNKNOWN,timing.terminalState());assertEquals(DeadlineKind.CALL_LIMIT,timing.deadlineKind());
            assertEquals(5213,timing.dispatchStartedAtMillis());assertEquals(125213,timing.deadlineAtMillis());
            assertEquals(120001,timing.observedDurationMillis());assertEquals(120000,timing.effectiveCallTimeoutMillis());
            var terminal=timing.terminalHttpSnapshot();var events=PublicBenchmarkGlmTransportTest.events(terminal);
            assertFalse(terminal.transportFinished());assertTrue(terminal.eventsMayBeIncomplete());assertFalse(terminal.brokerCancelRequested());
            assertEquals(10,terminal.snapshotAtMillis()); // HTTP clock has its own origin and advance.
            assertTrue(events.containsAll(List.of(HttpEvent.CONNECTION_ACQUIRED,HttpEvent.REQUEST_HEADERS_END,HttpEvent.REQUEST_BODY_END)));
            assertFalse(events.contains(HttpEvent.DNS_START));assertFalse(events.contains(HttpEvent.TLS_START));
            assertEquals(bodyWait,events.contains(HttpEvent.RESPONSE_HEADERS_AVAILABLE));assertEquals(bodyWait,events.contains(HttpEvent.READ_BODY_ENTER));
            assertFalse(events.contains(HttpEvent.READ_BODY_EXIT));assertFalse(events.contains(HttpEvent.PARSE_ENTER));
            org.mockito.Mockito.verify(first,org.mockito.Mockito.never()).cancel();
        }
        void assertFinal(List<FinalHttpDiagnostic> diagnostics)throws Exception {
            assertEquals(List.of(1L,2L),diagnostics.stream().map(FinalHttpDiagnostic::callId).toList());
            assertEquals(traces.get(0).snapshot().events(),diagnostics.get(0).snapshot().events());
            assertFalse(diagnostics.get(0).snapshot().brokerCancelRequested());
            var last=diagnostics.get(1).snapshot();assertTrue(last.transportFinished());assertTrue(last.brokerCancelRequested());
            assertEquals(bodyWait,PublicBenchmarkGlmTransportTest.events(last).contains(HttpEvent.RESPONSE_HEADERS_AVAILABLE));
            assertFalse(PublicBenchmarkGlmTransportTest.events(last).contains(HttpEvent.READ_BODY_EXIT));
            assertFalse(PublicBenchmarkGlmTransportTest.events(last).contains(HttpEvent.PARSE_ENTER));
            assertFalse(last.eventsMayBeIncomplete());assertEquals(0,last.droppedEvents());
            for(var event:List.of(HttpEvent.CALL_FAILED,HttpEvent.TRANSPORT_FAILED))assertEquals(ExceptionKind.IO,
                last.events().stream().filter(e->e.event()==event).findFirst().orElseThrow().exceptionKind());
            assertTrue(PublicBenchmarkGlmTransportTest.events(last).contains(HttpEvent.TRANSPORT_EXIT));
            org.mockito.Mockito.verify(second).cancel();assertFalse(JSON.writeValueAsString(diagnostics).contains("CANARY"));
        }
        public void close(){release.countDown();cancel();}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void compositeWaitFreezesSecondCallAndKeepsFirstKnown(boolean bodyWait)throws Exception {
        var entries=new CopyOnWriteArrayList<Entry>();
        try(var fake=new CompositeWait(bodyWait);Session s=new Session(new Limits(5,10000,240000,120000,1000),fake,entries::add,fake.now::get,10000)) {
            s.client.chat(MESSAGES,List.of());fake.secondDispatch();s.pair.client.send(request(SESSION,2,MESSAGES,List.of()),1000);
            assertTrue(fake.entered.await(1,TimeUnit.SECONDS));var result=s.result();fake.assertFrozen(result);
            String frozen=JSON.writeValueAsString(result);fake.finishWait();awaitStopped(s.broker::quiescent);
            fake.assertFinal(s.broker.finalHttpDiagnostics());assertEquals(frozen,JSON.writeValueAsString(result));
            var known=entries.stream().filter(e->e.state()==State.COMPLETED_KNOWN).findFirst().orElseThrow();assertEquals(43,known.cachedInputTokens());
            assertTrue(known.cachedInputTokens()<=known.inputTokens());
            assertEquals(2,entries.stream().filter(e->e.state()==State.DISPATCH_INTENT).count());
            var unknown=entries.get(entries.size()-1);assertEquals(State.TERMINAL_UNKNOWN,unknown.state());
            assertNull(unknown.inputTokens());assertNull(unknown.outputTokens());assertNull(unknown.cachedInputTokens());
        }
    }
    @Test void lateCallbackAndUsageCannotRewriteTerminalOrCancelEarlierCompletedCall()throws Exception {
        var now=new java.util.concurrent.atomic.AtomicLong();var traces=new CopyOnWriteArrayList<HttpTrace>();
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var cancelled=new CountDownLatch(1);
        Transport transport=new Transport(){
            public HttpTrace newDiagnostic(){var trace=new HttpTrace(now::get);traces.add(trace);return trace;}
            public Reply call(Request request){throw new AssertionError("diagnostic overload required");}
            public Reply call(Request request,HttpTrace trace)throws Exception {
                trace.event(HttpEvent.EXECUTE_ENTER);
                if(traces.indexOf(trace)==0){trace.finished();return reply(7,3);}
                entered.countDown();
                while(release.getCount()>0)try{release.await();}catch(InterruptedException ignored){}
                trace.event(HttpEvent.RESPONSE_HEADERS_AVAILABLE);trace.finished();return reply(99,99);
            }
            public void cancel(){cancelled.countDown();}
        };
        var entries=new CopyOnWriteArrayList<Entry>();
        try(Session s=new Session(limits(),transport,entries::add,now::get,10_000)) {
            s.client.chat(MESSAGES,List.of());s.pair.client.send(request(SESSION,2,MESSAGES,List.of()),1000);
            assertTrue(entered.await(1,TimeUnit.SECONDS));now.set(TimeUnit.MILLISECONDS.toNanos(1001));
            Result result=s.result();assertEquals(Reason.TIMEOUT,result.reason());assertEquals(UsageState.UNKNOWN,result.usageState());
            assertEquals(2,result.dispatchAttempts());assertEquals(7,result.knownInputTokens());assertEquals(3,result.knownOutputTokens());
            var terminal=result.callDiagnostics().get(1).terminalHttpSnapshot();String frozen=JSON.writeValueAsString(result);
            assertFalse(terminal.transportFinished());assertTrue(terminal.eventsMayBeIncomplete());assertFalse(terminal.brokerCancelRequested());
            assertTrue(cancelled.await(1,TimeUnit.SECONDS));assertFalse(s.broker.quiescent());
            assertFalse(s.broker.finalHttpDiagnostics().get(0).snapshot().brokerCancelRequested());
            release.countDown();awaitStopped(s.broker::quiescent);
            var last=s.broker.finalHttpDiagnostics();assertEquals(List.of(1L,2L),last.stream().map(FinalHttpDiagnostic::callId).toList());
            assertTrue(last.get(1).snapshot().brokerCancelRequested());assertTrue(last.get(1).snapshot().transportFinished());
            assertTrue(last.get(1).snapshot().events().stream().anyMatch(e->e.event()==HttpEvent.RESPONSE_HEADERS_AVAILABLE));
            assertEquals(frozen,JSON.writeValueAsString(result));assertEquals(State.TERMINAL_UNKNOWN,entries.get(entries.size()-1).state());
            assertNull(entries.get(entries.size()-1).inputTokens());assertFalse(frozen.contains(CANARY));
        } finally { release.countDown(); }
    }
    @Test void newReservationWithoutDispatchNeverReusesPreviousHttpSnapshot()throws Exception {
        var now=new java.util.concurrent.atomic.AtomicLong();var trace=new HttpTrace(now::get);
        Transport transport=new Transport(){
            public HttpTrace newDiagnostic(){return trace;}
            public Reply call(Request request){trace.event(HttpEvent.CALL_START);trace.finished();return reply(1,1);}
            public void cancel(){}
        };
        Journal advance=e->{if(e.callId()==2 && e.state()==State.RESERVED)now.set(TimeUnit.MILLISECONDS.toNanos(3500));};
        try(Session s=new Session(limits(),transport,advance,now::get,10_000)) {
            s.client.chat(MESSAGES,List.of());assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));
            Result result=s.result();assertEquals(1,result.dispatchAttempts());assertEquals(2,result.callDiagnostics().size());
            assertNotNull(result.callDiagnostics().get(0).terminalHttpSnapshot());
            assertNull(result.callDiagnostics().get(1).terminalHttpSnapshot());
            assertNull(s.broker.finalHttpDiagnostics().get(1).snapshot());assertEquals(State.NOT_SENT,result.callDiagnostics().get(1).terminalState());
        }
    }
    static Reply reply(long in,long out){return new Reply(new LlmClient.ChatResponse("assistant",CANARY,null,0,0),new Usage(in,out,null));}
    interface Action { Reply call(Request request) throws Exception; }
    static class Fake implements Transport {
        final AtomicInteger calls=new AtomicInteger(),cancels=new AtomicInteger(); final Action action; final Runnable abort;
        Fake(Action action){this(action,()->{});}
        Fake(Action action,Runnable abort){this.action=action;this.abort=abort;}
        public Reply call(Request request)throws Exception{calls.incrementAndGet();return action.call(request);}
        public void cancel(){cancels.incrementAndGet();abort.run();}
    }
    static final class Session implements AutoCloseable {
        final Pair pair; final PublicBenchmarkModelBroker broker; final PublicBenchmarkProxyLlm client;
        final ExecutorService server=daemon("test-broker"); final Future<Result> done;
        Session(Limits limits,Transport transport,Journal journal)throws Exception{
            this(limits,transport,journal,System::nanoTime,10_000);
        }
        Session(Limits limits,Transport transport,Journal journal,java.util.function.LongSupplier clock,long frameMillis)throws Exception{
            pair=new Pair(frameMillis);
            broker=new PublicBenchmarkModelBroker(pair.host,SESSION,IDENTITY,limits,List.of(tool()),transport,journal,clock);
            client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,Math.max(2000,limits.elapsedMillis()+500));
            done=server.submit(broker::serve);
        }
        void manualReady()throws Exception{assertEquals("hello",pair.client.receive(1000).type());pair.client.send(ready(SESSION,IDENTITY),1000);}
        Result result()throws Exception{return done.get(5,TimeUnit.SECONDS);}
        public void close(){client.close();broker.close();pair.close();server.shutdownNow();}
    }
    @Test void twoMinuteCallLimitAndTotalDeadlineTruncateTransportWithoutWaiting()throws Exception{
        assertEquals(120_000,new Limits(5,1000,240_000,120_000,1000).callMillis());
        assertThrows(IllegalArgumentException.class,()->new Limits(5,1000,240_000,120_001,1000));
        for(long remaining:List.of(240_000L,75_000L)){
            var now=new java.util.concurrent.atomic.AtomicLong();
            var configured=new java.util.concurrent.atomic.AtomicLong();
            Fake fake=new Fake(r->reply(1,1)){
                @Override public void callTimeout(long millis){configured.set(millis);}
            };
            Journal advancing=e->{if(e.state()==State.DISPATCH_INTENT)
                now.set(TimeUnit.MILLISECONDS.toNanos(240_000-remaining));};
            try(Session s=new Session(new Limits(5,1000,240_000,120_000,1000),fake,advancing,now::get,10_000)){
                s.client.chat(MESSAGES,List.of());s.client.finish();
                Result result=s.result();assertTrue(result.completed());assertEquals(1,fake.calls.get());
                assertEquals(240_000,result.effectiveLimits().elapsedMillis());
                CallDiagnostic timing=result.callDiagnostics().get(0);
                assertEquals(Math.min(120_000,remaining),timing.effectiveCallTimeoutMillis());
                assertEquals(240_000-remaining,timing.dispatchStartedAtMillis());
                assertEquals(240_000-remaining+Math.min(120_000,remaining),timing.deadlineAtMillis());
                assertEquals(remaining<120_000?DeadlineKind.TOTAL_ELAPSED:DeadlineKind.CALL_LIMIT,timing.deadlineKind());
                assertEquals(State.DELIVERED,timing.terminalState());assertNull(timing.stopReason());
                assertEquals(Math.min(120_000,remaining),configured.get());
            }
        }
    }
    @Test void monotonicDiagnosticsDistinguishCallDeadlineFromTotalDeadlineWithoutRealWait()throws Exception {
        for(boolean totalDeadline:List.of(false,true)) {
            var now=new java.util.concurrent.atomic.AtomicLong();
            Fake fake=new Fake(r->{now.addAndGet(TimeUnit.MILLISECONDS.toNanos(1001));throw failure(Reason.TIMEOUT);});
            Journal advance=e->{if(totalDeadline && e.state()==State.DISPATCH_INTENT)now.set(TimeUnit.MILLISECONDS.toNanos(4000));};
            try(Session s=new Session(new Limits(5,1000,5000,totalDeadline?3000:1000,1000),fake,advance,now::get,10_000)) {
                assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));
                Result result=s.result();assertEquals(Reason.TIMEOUT,result.reason());assertEquals(UsageState.UNKNOWN,result.usageState());
                assertEquals(1,fake.calls.get());assertEquals(1,result.callDiagnostics().size());
                CallDiagnostic timing=result.callDiagnostics().get(0);
                assertEquals(totalDeadline?DeadlineKind.TOTAL_ELAPSED:DeadlineKind.CALL_LIMIT,timing.deadlineKind());
                assertEquals(1000,timing.effectiveCallTimeoutMillis());assertEquals(1001,timing.observedDurationMillis());
                assertEquals(totalDeadline?5001:1001,timing.terminalObservedAtMillis());
                assertEquals(State.TERMINAL_UNKNOWN,timing.terminalState());assertEquals(Reason.TIMEOUT,timing.stopReason());
                assertFalse(JSON.writeValueAsString(result).contains(CANARY));
            }
        }
    }
    @Test void successfulCallDiagnosticsMeasureLocalObservationAndOmitPayload()throws Exception {
        var now=new java.util.concurrent.atomic.AtomicLong();
        Fake fake=new Fake(r->{now.addAndGet(TimeUnit.MILLISECONDS.toNanos(7));return reply(1,1);});
        try(Session s=new Session(limits(),fake,e->{},now::get,10_000)) {
            s.client.chat(MESSAGES,List.of());s.client.finish();Result result=s.result();
            CallDiagnostic timing=result.callDiagnostics().get(0);
            assertEquals(0,timing.reservedAtMillis());assertEquals(0,timing.dispatchStartedAtMillis());
            assertEquals(7,timing.terminalObservedAtMillis());assertEquals(7,timing.observedDurationMillis());
            assertNull(timing.stopReason());assertEquals(State.DELIVERED,timing.terminalState());
            assertFalse(JSON.writeValueAsString(result).contains(CANARY));
        }
    }
    @Test void successfulDurableRoundTripDoesNotPersistPayload()throws Exception{
        Path path=temp.resolve("ledger.jsonl"); Fake fake=new Fake(r->reply(7,9));
        try(FileJournal journal=new FileJournal(path,5);Session s=new Session(limits(),fake,journal)){
            assertEquals(CANARY,s.client.chat(MESSAGES,List.of()).content());s.client.finish();
            Result result=s.result();assertTrue(result.completed());assertEquals(1,result.dispatchAttempts());
            assertEquals(7,result.knownInputTokens());assertEquals(9,result.knownOutputTokens());assertTrue(result.journalComplete());
        }
        String text=Files.readString(path);assertFalse(text.contains(CANARY));assertFalse(text.contains("messages"));
        Recovery recovery=recover(path,SESSION,IDENTITY,5);assertTrue(recovery.complete());assertEquals(1,recovery.knownCalls());
        assertEquals(7,recovery.knownInputTokens());assertEquals(9,recovery.knownOutputTokens());
        assertEquals(List.of("RESERVED","DISPATCH_INTENT","COMPLETED_KNOWN","DELIVERED"),Files.readAllLines(path).stream()
                .map(line->{try{return JSON.readTree(line).get("state").asText();}catch(Exception e){throw new RuntimeException(e);}}).toList());
    }
    @Test void callsAndTokensIndependentlyPreventNextDispatch()throws Exception{
        for(Limits limit:List.of(new Limits(1,1000,3000,1000,1000),new Limits(5,8,3000,1000,1000))){
            List<Entry> entries=new CopyOnWriteArrayList<>();Fake fake=new Fake(r->reply(4,4));
            try(Session s=new Session(limit,fake,entries::add)){
                s.client.chat(MESSAGES,List.of());assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));
                Result result=s.result();assertEquals(Reason.BUDGET,result.reason());assertEquals(1,fake.calls.get());
                assertEquals(1,result.reservedCalls());assertEquals(4,entries.size());
            }
        }
    }
    @Test void extremeIntUsageAndAccumulationRemainLongSafe()throws Exception{
        long maximum=Integer.MAX_VALUE;
        for(int allowed:List.of(1,2)){
            Path path=temp.resolve("large-"+allowed+".jsonl");Fake fake=new Fake(r->reply(maximum,maximum));
            try(FileJournal journal=new FileJournal(path,5);Session s=new Session(new Limits(5,maximum*2*allowed,4000,1000,1000),fake,journal)){
                for(int i=0;i<allowed;i++) s.client.chat(MESSAGES,List.of());
                assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
                assertEquals(Reason.BUDGET,result.reason());assertEquals(allowed,fake.calls.get());
                assertEquals(maximum*allowed,result.knownInputTokens());assertEquals(maximum*allowed,result.knownOutputTokens());
            }
            Recovery r=recover(path,SESSION,IDENTITY,5);assertTrue(r.complete());assertEquals(maximum*allowed,r.knownInputTokens());
        }
    }
    @Test void trialDeadlineStopsBeforeAnyRequest()throws Exception{
        Fake fake=new Fake(r->reply(1,1));List<Entry> entries=new CopyOnWriteArrayList<>();
        try(Session s=new Session(new Limits(5,1000,60,50,50),fake,entries::add)){
            Result result=s.result();assertEquals(Reason.TIMEOUT,result.reason());assertEquals(0,fake.calls.get());assertTrue(entries.isEmpty());
        }
    }
    @Test void reservationFailurePreventsTransportAndIsPayloadFree()throws Exception{
        Fake fake=new Fake(r->reply(1,1));
        try(Session s=new Session(limits(),fake,e->{throw new IOException(CANARY);})){ 
            BridgeException e=assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));
            assertFalse(e.toString().contains(CANARY));assertNull(e.getCause());Result result=s.result();
            assertEquals(Reason.JOURNAL,result.reason());assertEquals(0,fake.calls.get());assertFalse(result.journalComplete());
        }
    }
    @Test void completionJournalFailureLeavesDurableUnknownAndNoFurtherAppend()throws Exception{
        Path path=temp.resolve("failed-complete.jsonl");AtomicInteger appends=new AtomicInteger();
        try(FileJournal disk=new FileJournal(path,5)){
            Journal failing=e->{appends.incrementAndGet();if(e.state()==State.COMPLETED_KNOWN)throw new IOException(CANARY);disk.append(e);};
            try(Session s=new Session(limits(),new Fake(r->reply(3,4)),failing)){
                assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
                assertEquals(Reason.JOURNAL,result.reason());assertFalse(result.journalComplete());assertEquals(UsageState.UNKNOWN,result.usageState());
                assertEquals(3,appends.get());
            }
        }
        Recovery r=recover(path,SESSION,IDENTITY,5);assertTrue(r.valid());assertFalse(r.complete());assertEquals(1,r.unknownCalls());
    }
    @Test void missingNegativeOverflowUsageAndTransportExceptionStopUnknownWithoutRetry()throws Exception{
        List<Action> actions=List.of(r->new Reply(reply(1,1).response(),new Usage(null,1L,null)),
                r->new Reply(reply(1,1).response(),new Usage(-1L,1L,null)),
                r->new Reply(reply(1,1).response(),new Usage(1L,(long)Integer.MAX_VALUE+1,null)),
                r->{throw new IOException("401 "+CANARY);});
        for(int i=0;i<actions.size();i++){
            Path path=temp.resolve("unknown-"+i+".jsonl");Fake fake=new Fake(actions.get(i));
            try(FileJournal disk=new FileJournal(path,5);Session s=new Session(limits(),fake,disk)){
                assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
                assertEquals(UsageState.UNKNOWN,result.usageState());assertEquals(1,fake.calls.get());
                assertEquals(1,result.callDiagnostics().size());
                assertEquals(State.TERMINAL_UNKNOWN,result.callDiagnostics().get(0).terminalState());
                assertNotNull(result.callDiagnostics().get(0).stopReason());
                assertFalse(JSON.writeValueAsString(result).contains(CANARY));
                assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));assertEquals(1,fake.calls.get());
            }
            Recovery r=recover(path,SESSION,IDENTITY,5);assertEquals(1,r.unknownCalls());assertFalse(r.complete());
            assertFalse(Files.readString(path).contains(CANARY));
        }
    }
    @Test void malformedAndOversizedResponsesKeepConfirmedUsage()throws Exception{
        List<LlmClient.ChatResponse> bad=List.of(new LlmClient.ChatResponse("intruder",CANARY,null,0,0),
                new LlmClient.ChatResponse("assistant","x".repeat(MAX_STRING+1),null,0,0),
                new LlmClient.ChatResponse("assistant","",List.of(call("unexpected")),0,0));
        for(int i=0;i<bad.size();i++){
            Path path=temp.resolve("bad-response-"+i+".jsonl");LlmClient.ChatResponse response=bad.get(i);
            try(FileJournal disk=new FileJournal(path,5);Session s=new Session(limits(),new Fake(r->new Reply(response,new Usage(9L,10L,null))),disk)){
                assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
                assertEquals(UsageState.KNOWN,result.usageState());assertEquals(9,result.knownInputTokens());assertFalse(result.completed());
            }
            Recovery r=recover(path,SESSION,IDENTITY,5);assertTrue(r.complete());assertEquals(1,r.knownCalls());
            assertEquals(10,r.knownOutputTokens());assertTrue(Files.readString(path).contains("DELIVERY_FAILED"));
        }
    }
    @Test void providerDeadlineCancelsOwnedOperationAndRecordsUnknown()throws Exception{
        CountDownLatch release=new CountDownLatch(1),entered=new CountDownLatch(1);
        Fake fake=new Fake(r->{entered.countDown();ignoreInterrupts(release);throw new IOException(CANARY);},release::countDown);
        Path path=temp.resolve("timeout.jsonl");
        try(FileJournal disk=new FileJournal(path,5);Session s=new Session(new Limits(5,1000,3000,80,1000),fake,disk)){
            assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));assertTrue(entered.await(1,TimeUnit.SECONDS));
            Result result=s.result();assertEquals(Reason.TIMEOUT,result.reason());assertEquals(UsageState.UNKNOWN,result.usageState());
            awaitStopped(s.broker::quiescent);assertEquals(1,fake.cancels.get());
        }finally{release.countDown();}
        assertEquals(1,recover(path,SESSION,IDENTITY,5).unknownCalls());
    }
    @Test void explicitCancelAndSecondInflightRequestStopWithoutDispatchingAgain()throws Exception{
        for(boolean secondRequest:List.of(false,true)){
            CountDownLatch release=new CountDownLatch(1),entered=new CountDownLatch(1);
            Fake fake=new Fake(r->{entered.countDown();ignoreInterrupts(release);throw new IOException(CANARY);},release::countDown);
            List<Entry> entries=new CopyOnWriteArrayList<>();
            try(Session s=new Session(limits(),fake,entries::add)){
                s.manualReady();s.pair.client.send(request(SESSION,1,MESSAGES,List.of()),1000);
                assertTrue(entered.await(1,TimeUnit.SECONDS));
                s.pair.client.send(secondRequest?request(SESSION,2,MESSAGES,List.of()):cancel(SESSION,1),1000);
                Frame failed=s.pair.client.receive(1000);assertEquals("error",failed.type());
                Result result=s.result();assertEquals(secondRequest?Reason.PROTOCOL:Reason.CANCELLED,result.reason());
                assertEquals(1,fake.calls.get());assertEquals(State.TERMINAL_UNKNOWN,entries.get(entries.size()-1).state());
                awaitStopped(s.broker::quiescent);
            }finally{release.countDown();}
        }
    }
    @Test void stubbornTransportIsNotFalselyReportedStopped()throws Exception{
        CountDownLatch release=new CountDownLatch(1);Fake fake=new Fake(r->{ignoreInterrupts(release);return reply(1,1);});
        try(Session s=new Session(new Limits(2,100,3000,50,1000),fake,e->{})){
            assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
            assertFalse(result.transportQuiescent());assertFalse(s.broker.quiescent());assertEquals(1,fake.calls.get());
            release.countDown();awaitStopped(s.broker::quiescent);
        }finally{release.countDown();}
    }
    @Test void badHandshakeSessionIdReplayAndSchemaNeverDispatchUnapprovedRequest()throws Exception{
        for(int kind=0;kind<4;kind++){
            Fake fake=new Fake(r->reply(1,1));try(Session s=new Session(limits(),fake,e->{})){
                if(kind==0){s.pair.client.receive(1000);s.pair.client.send(request(SESSION,1,MESSAGES,List.of()),1000);}
                else{
                    s.manualReady();
                    if(kind==1)s.pair.client.send(request("c".repeat(32),1,MESSAGES,List.of()),1000);
                    if(kind==2)s.pair.client.send(request(SESSION,2,MESSAGES,List.of()),1000);
                    if(kind==3)s.pair.client.send(request(SESSION,1,MESSAGES,List.of(new LlmClient.Tool("read_file",CANARY,object()))),1000);
                }
                assertEquals("error",s.pair.client.receive(1000).type());assertEquals(Reason.PROTOCOL,s.result().reason());assertEquals(0,fake.calls.get());
            }
        }
        Fake fake=new Fake(r->reply(1,1));try(Session s=new Session(limits(),fake,e->{})){
            s.manualReady();s.pair.client.send(request(SESSION,1,MESSAGES,List.of()),1000);assertEquals("response",s.pair.client.receive(1000).type());
            s.pair.client.send(request(SESSION,1,MESSAGES,List.of()),1000);assertEquals("error",s.pair.client.receive(1000).type());
            assertEquals(Reason.PROTOCOL,s.result().reason());assertEquals(1,fake.calls.get());
        }
    }
    static Entry entry(long call,State state,Usage usage){return new Entry(VERSION,SESSION,IDENTITY,call,state,
            usage==null?null:usage.inputTokens(),usage==null?null:usage.outputTokens(),usage==null?null:usage.cachedInputTokens());}
    @Test void recoveryIsReadOnlyPreservesUnfinishedReservationsAndRejectsCorruption()throws Exception{
        Path path=temp.resolve("unfinished.jsonl");try(FileJournal disk=new FileJournal(path,5)){disk.append(entry(1,State.RESERVED,null));}
        byte[] before=Files.readAllBytes(path);Recovery recovery=recover(path,SESSION,IDENTITY,5);
        assertTrue(recovery.valid());assertEquals(1,recovery.unknownCalls());assertFalse(recovery.complete());assertArrayEquals(before,Files.readAllBytes(path));
        assertThrows(BridgeException.class,()->new FileJournal(path,5));assertArrayEquals(before,Files.readAllBytes(path));
        Path truncated=temp.resolve("truncated.jsonl");Files.write(truncated,before);Files.writeString(truncated,"{\"state\":\""+CANARY,StandardOpenOption.APPEND);
        assertFalse(recover(truncated,SESSION,IDENTITY,5).valid());assertFalse(recover(path,"c".repeat(32),IDENTITY,5).valid());
        Path replay=temp.resolve("replayed.jsonl");Files.write(replay,before);Files.write(replay,before,StandardOpenOption.APPEND);
        assertFalse(recover(replay,SESSION,IDENTITY,5).valid());
        Path polluted=temp.resolve("polluted.jsonl");Files.writeString(polluted,new String(before,java.nio.charset.StandardCharsets.UTF_8).replace("\"callId\":1","\"callId\":1,\"payload\":\""+CANARY+"\""));
        assertFalse(recover(polluted,SESSION,IDENTITY,5).valid());
    }
    @Test void journalRejectsArbitraryFieldsAndBoundsEntryCount()throws Exception{
        Path path=temp.resolve("bounded.jsonl");try(FileJournal disk=new FileJournal(path,1)){
            assertThrows(BridgeException.class,()->disk.append(new Entry(VERSION,CANARY,IDENTITY,1,State.RESERVED,null,null,null)));
            assertEquals(0,Files.size(path));
            for(int i=0;i<5;i++)disk.append(entry(1,State.RESERVED,null));
            assertThrows(BridgeException.class,()->disk.append(entry(1,State.RESERVED,null)));
        }
        assertFalse(recover(path,SESSION,IDENTITY,1).valid());
    }
    @Test void slowRequestFrameStopsBeforeTrialDeadlineWithZeroDispatch()throws Exception{
        Fake fake=new Fake(r->reply(1,1));List<Entry> entries=new CopyOnWriteArrayList<>();
        try(Session s=new Session(limits(),fake,entries::add,System::nanoTime,60)){
            s.manualReady();s.pair.clientOut.write(0x54);s.pair.clientOut.flush();
            Result result=s.done.get(1,TimeUnit.SECONDS);
            assertEquals(Reason.TIMEOUT,result.reason());assertEquals(0,fake.calls.get());assertTrue(entries.isEmpty());
            awaitStopped(s.broker::quiescent);
        }
    }
    @Test void idleLongerThanIoAndFrameLimitsStillAcceptsCompleteRequest()throws Exception{
        Fake fake=new Fake(r->reply(1,1));List<Entry> entries=new CopyOnWriteArrayList<>();
        try(Session s=new Session(new Limits(5,1000,4000,1000,60),fake,entries::add,System::nanoTime,60)){
            // Includes idle before ready and between ready/request; neither starts a frame timer.
            assertEquals("hello",s.pair.client.receive(1000).type());
            assertThrows(TimeoutException.class,()->s.done.get(150,TimeUnit.MILLISECONDS));
            s.pair.client.send(ready(SESSION,IDENTITY),1000);
            assertThrows(TimeoutException.class,()->s.done.get(150,TimeUnit.MILLISECONDS));
            s.pair.client.send(request(SESSION,1,MESSAGES,List.of()),1000);
            assertEquals("response",s.pair.client.receive(1000).type());
            s.pair.client.send(frame(SESSION,"finish",object().put("lastRequestId",1).put("status","completed")),1000);
            assertEquals("closed",s.pair.client.receive(1000).type());assertTrue(s.result().completed());assertEquals(1,fake.calls.get());
        }
    }
    @Test void insufficientTimeBeforeIntentIsNotSentAndAfterIntentIsUnknown()throws Exception{
        for(State advanceAt:List.of(State.RESERVED,State.DISPATCH_INTENT)){
            java.util.concurrent.atomic.AtomicLong now=new java.util.concurrent.atomic.AtomicLong();
            Path path=temp.resolve("reserve-"+advanceAt+".jsonl");Fake fake=new Fake(r->reply(1,1));
            try(FileJournal disk=new FileJournal(path,5)){
                Journal advancing=e->{disk.append(e);if(e.state()==advanceAt)now.set(TimeUnit.MILLISECONDS.toNanos(4500));};
                try(Session s=new Session(new Limits(5,1000,5000,1000,1000),fake,advancing,now::get,10_000)){
                    assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
                    assertEquals(Reason.BUDGET,result.reason());assertEquals(0,fake.calls.get());assertEquals(0,result.dispatchAttempts());
                    assertEquals(advanceAt==State.RESERVED?UsageState.NOT_SENT:UsageState.UNKNOWN,result.usageState());
                }
            }
            Recovery recovery=recover(path,SESSION,IDENTITY,5);
            assertTrue(recovery.valid());assertEquals(advanceAt==State.RESERVED?1:0,recovery.notSentCalls());
            assertEquals(advanceAt==State.DISPATCH_INTENT?1:0,recovery.unknownCalls());
        }
    }
    @Test void schedulingDelayCannotBypassDispatchReserve()throws Exception{
        java.util.function.LongSupplier clock=()->Thread.currentThread().getName().equals("model-broker-transport")
                ?TimeUnit.MILLISECONDS.toNanos(4500):0;
        List<Entry> entries=new CopyOnWriteArrayList<>();Fake fake=new Fake(r->reply(1,1));
        try(Session s=new Session(new Limits(5,1000,5000,1000,1000),fake,entries::add,clock,10_000)){
            assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
            assertEquals(Reason.BUDGET,result.reason());assertEquals(0,fake.calls.get());assertEquals(0,result.dispatchAttempts());
            assertEquals(UsageState.UNKNOWN,result.usageState());assertEquals(State.TERMINAL_UNKNOWN,entries.get(2).state());
        }
    }
    @Test void exactlyOneSecondReserveIsAllowed()throws Exception{
        java.util.concurrent.atomic.AtomicLong now=new java.util.concurrent.atomic.AtomicLong();
        Fake fake=new Fake(r->reply(1,1));List<Entry> entries=new CopyOnWriteArrayList<>();
        Journal advancing=e->{entries.add(e);if(e.state()==State.RESERVED)now.set(TimeUnit.MILLISECONDS.toNanos(4000));};
        try(Session s=new Session(new Limits(5,1000,5000,1000,1000),fake,advancing,now::get,10_000)){
            s.client.chat(MESSAGES,List.of());s.client.finish();assertTrue(s.result().completed());assertEquals(1,fake.calls.get());
        }
    }
    @Test void cancellationAndTotalDeadlineHavePriorityOverReserveRejection()throws Exception{
        for(boolean cancel:List.of(false,true)){
            java.util.concurrent.atomic.AtomicLong now=new java.util.concurrent.atomic.AtomicLong();
            java.util.concurrent.atomic.AtomicReference<PublicBenchmarkModelBroker> owner=new java.util.concurrent.atomic.AtomicReference<>();
            List<Entry> entries=new CopyOnWriteArrayList<>();Fake fake=new Fake(r->reply(1,1));
            Journal advancing=e->{entries.add(e);if(e.state()==State.RESERVED){now.set(TimeUnit.SECONDS.toNanos(6));if(cancel)owner.get().close();}};
            try(Session s=new Session(new Limits(5,1000,5000,1000,1000),fake,advancing,now::get,10_000)){
                owner.set(s.broker);assertThrows(BridgeException.class,()->s.client.chat(MESSAGES,List.of()));Result result=s.result();
                assertEquals(cancel?Reason.CANCELLED:Reason.TIMEOUT,result.reason());assertEquals(0,fake.calls.get());
                assertEquals(UsageState.NOT_SENT,result.usageState());assertEquals(State.NOT_SENT,entries.get(1).state());
            }
        }
    }
    interface AgentAction {void run(InputStream input,OutputStream output)throws Exception;}
    static final class FakeAttach extends Process {
        final PipedInputStream hostInput=new PipedInputStream(65536),clientInput=new PipedInputStream(65536);
        final PipedOutputStream clientOutput,hostOutput;
        final InputStream error;final CountDownLatch done=new CountDownLatch(1);
        volatile boolean alive=true,destroyed,failed;final Thread agent;
        FakeAttach(AgentAction action,byte[] stderr)throws IOException {
            clientOutput=new PipedOutputStream(hostInput);hostOutput=new PipedOutputStream(clientInput);error=new ByteArrayInputStream(stderr);
            agent=new Thread(()->{try{action.run(clientInput,clientOutput);}catch(Exception ignored){failed=true;}
                finally{alive=false;done.countDown();try{clientOutput.close();}catch(Exception ignored){}}},"fake-solve-attach");
            agent.setDaemon(true);agent.start();
        }
        public OutputStream getOutputStream(){return hostOutput;}
        public InputStream getInputStream(){return hostInput;}
        public InputStream getErrorStream(){return error;}
        public int waitFor()throws InterruptedException{done.await();return exitValue();}
        public boolean waitFor(long millis,TimeUnit unit)throws InterruptedException{return done.await(millis,unit);}
        public int exitValue(){if(alive)throw new IllegalThreadStateException();return destroyed?137:failed?2:0;}
        public boolean isAlive(){return alive;}
        public void destroy(){destroyed=true;alive=false;done.countDown();agent.interrupt();
            try{clientInput.close();hostInput.close();clientOutput.close();hostOutput.close();error.close();}catch(Exception ignored){}}
        public Process destroyForcibly(){destroy();return this;}
    }
    static PublicBenchmarkAgentRunner.SolveRequest solveRequest(PublicBenchmarkMainTest.Fixture f,Path workspace)throws Exception {
        return new PublicBenchmarkAgentRunner.SolveRequest(f.inputFile(),workspace,PublicBenchmarkMainTest.AGENT,java.time.Duration.ofMillis(120000),
                PublicBenchmarkAgentRunner.ResourceLimits.defaults(),Map.of("LANG","C.UTF-8"),"d".repeat(32),PublicBenchmarkMainTest.ID,f.input().digest());
    }
    static String inspection(PublicBenchmarkAgentRunner.SolveRequest request)throws Exception {
        var root=object().put("Image",request.imageId());
        var config=root.putObject("Config").put("Tty",false).put("OpenStdin",true).put("User","65532:65532");
        config.putArray("Env").add("LANG=C.UTF-8");
        var host=root.putObject("HostConfig").put("NetworkMode","none").put("ReadonlyRootfs",true).put("Privileged",false);
        host.putObject("LogConfig").put("Type","none");host.putArray("CapDrop").add("ALL");
        host.putArray("SecurityOpt").add("no-new-privileges:true");
        var mounts=host.putArray("Mounts");mounts.addObject().put("Type","bind").put("Target",PublicBenchmarkAgentRunner.CONTAINER_TASK_INPUT)
                .put("Source",request.input().toRealPath().toString()).put("ReadOnly",true);
        mounts.addObject().put("Type","bind").put("Target","/workspace").put("Source",request.workspace().toRealPath().toString()).put("ReadOnly",false);
        return JSON.writeValueAsString(root);
    }
    @Test void fakeDockerDualStreamsFinishAndDiscardRawStderr()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("docker-fake"));Path workspace=Files.createDirectory(temp.resolve("docker-workspace"));
        var request=solveRequest(f,workspace);var prepared=PublicBenchmarkAgentRunner.prepareSolveCreate(request);
        var events=new ArrayList<Entry>();var process=new FakeAttach((in,out)->{
            try(var c=new Connection(in,out,()->{try{in.close();out.close();}catch(Exception ignored){}});
                var proxy=new PublicBenchmarkProxyLlm(c,request.session(),request.identity(),3000)) {
                assertEquals(CANARY,proxy.chat(MESSAGES,f.tools()).content());proxy.finish();
            }
        },"PRIVATE_STDERR_CANARY".getBytes());
        var controls=new ArrayList<List<String>>();
        PublicBenchmarkRunner.DockerControl control=(command,timeout)->{
            controls.add(command);
            return new PublicBenchmarkRunner.DockerControlResult(0,command.contains("--format={{json .}}")?inspection(request):command.contains("--format={{.State.Running}}")?"false":"owned");
        };
        var result=runDocker(prepared,request,limits(),f.tools(),new Fake(r->reply(7,3)),events::add,command->process,control);
        assertTrue(result.broker().completed());assertTrue(result.stopConfirmed());assertEquals(0,result.attachExitCode());
        assertFalse(result.stderrRejected());assertTrue(result.processQuiescent());assertEquals(Boolean.TRUE,result.finalBrokerQuiescent());assertEquals(21,result.discardedStderrBytes());
        assertFalse(JSON.writeValueAsString(result).contains("CANARY"));assertEquals(State.DELIVERED,events.get(events.size()-1).state());
    }
    @Test void runtimeLoggingDriftBlocksAttachAndMissingStopBlocksAcceptance()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("drift"));Path workspace=Files.createDirectory(temp.resolve("drift-workspace"));
        var request=solveRequest(f,workspace);var prepared=PublicBenchmarkAgentRunner.prepareSolveCreate(request);var called=new AtomicInteger();
        var rejected=runDocker(prepared,request,limits(),f.tools(),new Fake(r->reply(1,1)),e->{},command->{called.incrementAndGet();throw new IOException();},
                (command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,command.contains("--format={{json .}}")?inspection(request).replace("\"none\"","\"json-file\""):"false"));
        assertEquals(0,called.get());assertNull(rejected.broker());assertNull(rejected.finalBrokerQuiescent());assertTrue(rejected.stopConfirmed());
        var unconfirmed=runDocker(prepared,request,limits(),f.tools(),new Fake(r->reply(1,1)),e->{},command->{throw new IOException();},
                (command,timeout)->new PublicBenchmarkRunner.DockerControlResult(1,"PRIVATE_CONTROL_CANARY"));
        assertFalse(unconfirmed.stopConfirmed());assertFalse(JSON.writeValueAsString(unconfirmed).contains("CANARY"));
    }
    @Test void dockerInspectionAcceptsOmittedFalseWorkspaceFlagButRejectsNonBooleanAndUnsafeMounts()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("docker-omitted-false"));
        Path workspace=Files.createDirectory(temp.resolve("docker-omitted-false-workspace"));var request=solveRequest(f,workspace);
        var prepared=PublicBenchmarkAgentRunner.prepareSolveCreate(request);
        var inspected=JSON.readTree(inspection(request));
        var mounts=(com.fasterxml.jackson.databind.node.ArrayNode)inspected.path("HostConfig").path("Mounts");
        var writable=(com.fasterxml.jackson.databind.node.ObjectNode)mounts.get(1);writable.remove("ReadOnly");
        PublicBenchmarkModelBroker.inspectSolve(prepared,request,(command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,JSON.writeValueAsString(inspected)));
        writable.put("ReadOnly","false");
        assertThrows(IOException.class,()->PublicBenchmarkModelBroker.inspectSolve(prepared,request,(command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,JSON.writeValueAsString(inspected))));
        writable.putNull("ReadOnly");
        assertThrows(IOException.class,()->PublicBenchmarkModelBroker.inspectSolve(prepared,request,(command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,JSON.writeValueAsString(inspected))));
        writable.put("ReadOnly",true);
        assertThrows(IOException.class,()->PublicBenchmarkModelBroker.inspectSolve(prepared,request,(command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,JSON.writeValueAsString(inspected))));
        writable.remove("ReadOnly");((com.fasterxml.jackson.databind.node.ObjectNode)mounts.get(0)).remove("ReadOnly");
        assertThrows(IOException.class,()->PublicBenchmarkModelBroker.inspectSolve(prepared,request,(command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,JSON.writeValueAsString(inspected))));
    }
    @Test void stderrFloodAbortsOwnedAttachAndPreservesUnknownAccounting()throws Exception {
        var f=PublicBenchmarkMainTest.fixture(temp.resolve("stderr-flood"));Path workspace=Files.createDirectory(temp.resolve("flood-workspace"));
        var request=solveRequest(f,workspace);var prepared=PublicBenchmarkAgentRunner.prepareSolveCreate(request);
        var process=new FakeAttach((in,out)->Thread.sleep(5000),new byte[1024*1024+1]);
        var result=runDocker(prepared,request,limits(),f.tools(),new Fake(r->reply(1,1)),e->{},command->process,
                (command,timeout)->new PublicBenchmarkRunner.DockerControlResult(0,command.contains("--format={{json .}}")?inspection(request):"false"));
        assertTrue(result.stderrRejected());assertFalse(process.isAlive());assertTrue(result.stopConfirmed());
        assertFalse(result.broker()!=null && result.broker().completed());
    }}
