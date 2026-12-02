package com.paicli.eval;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.io.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.paicli.eval.PublicBenchmarkModelProtocol.*;
import static com.paicli.eval.PublicBenchmarkModelProtocolTest.*;

@Timeout(10)
class PublicBenchmarkProxyLlmTest {
    static final List<LlmClient.Message> MESSAGES = List.of(LlmClient.Message.user("hello"));
    static Frame answer(long id) throws IOException {
        return response(SESSION, id, new LlmClient.ChatResponse("assistant", "answer", "reason", null, 5, 6), new Usage(5L,6L,null));
    }
    static void handshake(Pair pair) throws Exception {
        pair.host.send(hello(SESSION, IDENTITY), 1000);
        assertEquals("ready", pair.host.receive(1000).type());
    }
    @Test void bothOverloadsListenerCapabilitiesAndFinish() throws Exception {
        try (Pair pair = new Pair(); var client = new PublicBenchmarkProxyLlm(pair.client, SESSION, IDENTITY, 2000)) {
            ExecutorService server = daemon("test-server");
            try {
                Future<?> done = server.submit(() -> {
                    try {
                        handshake(pair);
                        for (int i=1;i<=2;i++) { assertEquals(i,pair.host.receive(1000).requestId()); pair.host.send(answer(i),1000); }
                        Frame finish=pair.host.receive(1000); assertEquals("finish",finish.type());
                        pair.host.send(frame(SESSION,"closed",object().put("lastRequestId",2).put("status","completed")),1000);
                    } catch(Exception e){throw new RuntimeException(e);}
                });
                assertEquals("answer",client.chat(MESSAGES,List.of()).content());
                StringBuilder reasoning=new StringBuilder(), content=new StringBuilder(); AtomicInteger callbacks=new AtomicInteger();
                var result=client.chat(MESSAGES,List.of(),new LlmClient.StreamListener(){
                    @Override public void onReasoningDelta(String value){reasoning.append(value);callbacks.incrementAndGet();}
                    @Override public void onContentDelta(String value){content.append(value);callbacks.incrementAndGet();}
                });
                assertEquals("reason",reasoning.toString()); assertEquals("answer",content.toString()); assertEquals(2,callbacks.get());
                assertEquals(5,result.inputTokens()); assertFalse(client.supportsImageInput()); assertTrue(client.supportsTools());
                assertEquals("glm",client.getProviderName()); assertEquals("glm-4.5-air",client.getModelName());
                client.finish(); done.get(2,TimeUnit.SECONDS);
                assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of()));
            } finally {server.shutdownNow();}
        }
    }
    @Test void wrongSessionOrRequestIdPoisonsClientWithoutResend() throws Exception {
        for (boolean wrongSession : List.of(false,true)) {
            try(Pair pair=new Pair();var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,1500)) {
                ExecutorService server=daemon("test-server");
                try {
                    Future<?> done=server.submit(()->{try{
                        handshake(pair); pair.host.receive(1000);
                        pair.host.send(response(wrongSession?"c".repeat(32):SESSION,wrongSession?1:2,
                                new LlmClient.ChatResponse("assistant","ok",null,1,1),new Usage(1L,1L,null)),1000);
                    }catch(Exception e){throw new RuntimeException(e);}});
                    assertEquals(Reason.PROTOCOL,assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of())).reason());
                    assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of())); done.get(2,TimeUnit.SECONDS);
                }finally{server.shutdownNow();}
            }
        }
    }
    @Test void eofAndHandshakeIdentityMismatchAreTerminal() throws Exception {
        var empty=new Connection(new ByteArrayInputStream(new byte[0]),new ByteArrayOutputStream(),()->{});
        try(var client=new PublicBenchmarkProxyLlm(empty,SESSION,IDENTITY,100)) {
            assertEquals(Reason.CLOSED,assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of())).reason());
        }
        byte[] wrong=encode(hello(SESSION,"c".repeat(64)));
        var conn=new Connection(new ByteArrayInputStream(wrong),new ByteArrayOutputStream(),()->{});
        try(var client=new PublicBenchmarkProxyLlm(conn,SESSION,IDENTITY,100)) {
            assertEquals(Reason.PROTOCOL,assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of())).reason());
        }
    }
    @Test void concurrentChatIsSerializedAndIdsIncrease() throws Exception {
        try(Pair pair=new Pair();var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,2500)) {
            ExecutorService server=daemon("test-server"), callers=Executors.newFixedThreadPool(2);
            CountDownLatch firstReceived=new CountDownLatch(1),release=new CountDownLatch(1);
            try {
                Future<?> done=server.submit(()->{try{
                    handshake(pair); assertEquals(1,pair.host.receive(1000).requestId());firstReceived.countDown();release.await();
                    pair.host.send(answer(1),1000);assertEquals(2,pair.host.receive(1000).requestId());pair.host.send(answer(2),1000);
                }catch(Exception e){throw new RuntimeException(e);}});
                Future<?> a=callers.submit(()->{try{return client.chat(MESSAGES,List.of());}catch(IOException e){throw new RuntimeException(e);}});
                assertTrue(firstReceived.await(1,TimeUnit.SECONDS));
                Future<?> b=callers.submit(()->{try{return client.chat(MESSAGES,List.of());}catch(IOException e){throw new RuntimeException(e);}});
                release.countDown(); a.get(2,TimeUnit.SECONDS);b.get(2,TimeUnit.SECONDS);done.get(2,TimeUnit.SECONDS);
            }finally{release.countDown();server.shutdownNow();callers.shutdownNow();}
        }
    }
    @Test void cancelDoesNotWaitForChatLock() throws Exception {
        try(Pair pair=new Pair();var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,2000)) {
            ExecutorService server=daemon("test-server"),caller=daemon("test-caller");CountDownLatch requested=new CountDownLatch(1);
            try {
                Future<?> done=server.submit(()->{try{handshake(pair);pair.host.receive(1000);requested.countDown();
                    assertEquals("cancel",pair.host.receive(1000).type());
                }catch(Exception e){throw new RuntimeException(e);}});
                Future<?> call=caller.submit(()->assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of())));
                assertTrue(requested.await(1,TimeUnit.SECONDS));long start=System.nanoTime();client.cancel();
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1000);
                call.get(3,TimeUnit.SECONDS);done.get(2,TimeUnit.SECONDS);
            }finally{server.shutdownNow();caller.shutdownNow();}
        }
    }
    @Test void errorAndListenerExceptionsCannotLeakPayload() throws Exception {
        for(boolean listenerFails:List.of(false,true)) {
            try(Pair pair=new Pair();var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,1500)) {
                ExecutorService server=daemon("test-server");
                try {
                    Future<?> done=server.submit(()->{try{handshake(pair);pair.host.receive(1000);
                        pair.host.send(listenerFails?answer(1):error(SESSION,1,Reason.TRANSPORT,UsageState.UNKNOWN),1000);
                    }catch(Exception e){throw new RuntimeException(e);}});
                    BridgeException e=assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of(),new LlmClient.StreamListener(){
                        @Override public void onContentDelta(String delta){throw new IllegalStateException(CANARY);}
                    }));
                    assertFalse(e.toString().contains(CANARY));assertNull(e.getCause());done.get(2,TimeUnit.SECONDS);
                }finally{server.shutdownNow();}
            }
        }
    }
    @Test void responseCannotInventToolWhenNoToolsWereSent() throws Exception {
        try(Pair pair=new Pair();var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,1500)) {
            ExecutorService server=daemon("test-server");
            try {
                Future<?> done=server.submit(()->{try{handshake(pair);pair.host.receive(1000);
                    pair.host.send(response(SESSION,1,new LlmClient.ChatResponse("assistant","",List.of(call("x")),1,1),new Usage(1L,1L,null)),1000);
                }catch(Exception e){throw new RuntimeException(e);}});
                assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of()));done.get(2,TimeUnit.SECONDS);
            }finally{server.shutdownNow();}
        }
    }
    @Test void clientResponseFirstByteDeadlineIsIndependentOfOperationTimeout() throws Exception {
        try(Pair pair=new Pair(60);var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,2000)) {
            ExecutorService server=daemon("test-server");CountDownLatch release=new CountDownLatch(1);
            try {
                Future<?> done=server.submit(()->{try{handshake(pair);pair.host.receive(1000);
                    pair.hostOut.write(0x54);pair.hostOut.flush();release.await();
                }catch(Exception e){throw new RuntimeException(e);}});
                long start=System.nanoTime();
                assertEquals(Reason.TIMEOUT,assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of())).reason());
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1500);
                assertThrows(BridgeException.class,()->client.chat(MESSAGES,List.of()));
                release.countDown();done.get(2,TimeUnit.SECONDS);
            }finally{release.countDown();server.shutdownNow();}
        }
    }
    @Test void clientCanIdleLongerThanFrameLimitBeforeResponse() throws Exception {
        try(Pair pair=new Pair(60);var client=new PublicBenchmarkProxyLlm(pair.client,SESSION,IDENTITY,2000)) {
            ExecutorService server=daemon("test-server");
            try {
                Future<?> done=server.submit(()->{try{handshake(pair);pair.host.receive(1000);
                    new CountDownLatch(1).await(150,TimeUnit.MILLISECONDS);pair.host.send(answer(1),1000);
                }catch(Exception e){throw new RuntimeException(e);}});
                assertEquals("answer",client.chat(MESSAGES,List.of()).content());done.get(2,TimeUnit.SECONDS);
            }finally{server.shutdownNow();}
        }
    }
}
