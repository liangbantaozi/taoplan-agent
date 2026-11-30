package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.llm.LlmClient;
import okhttp3.*;
import okhttp3.EventListener;
import java.io.*;
import java.net.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.paicli.eval.PublicBenchmarkModelProtocol.*;
import static com.paicli.eval.PublicBenchmarkModelBroker.*;

/** Fixed text-only GLM adapter; credentials and factories are trusted host inputs. */
public final class PublicBenchmarkGlmTransport implements PublicBenchmarkModelBroker.Transport {
    public static final String URL = PublicBenchmarkSolveContract.ENDPOINT + "/chat/completions";
    private final Call.Factory factory;
    private final String key;
    private volatile Call active;
    private volatile boolean cancelled;
    private volatile long timeoutMillis = 120_000;
    public PublicBenchmarkGlmTransport(String key) { this(key, hardenedClient()); }
    PublicBenchmarkGlmTransport(String key, Call.Factory factory) {
        if (key == null || key.isBlank() || key.contains("\r") || key.contains("\n"))
            throw new IllegalArgumentException("public_solve_transport_configuration");
        this.key = key; this.factory = Objects.requireNonNull(factory);
    }
    static OkHttpClient hardenedClient() {
        return new OkHttpClient.Builder().retryOnConnectionFailure(false).followRedirects(false)
                .followSslRedirects(false).proxy(Proxy.NO_PROXY).cache(null)
                .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
                .eventListenerFactory(call -> listener(call.request().tag(HttpTrace.class)))
                .connectTimeout(10, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build();
    }
    @Override public void callTimeout(long millis) throws IOException {
        if (millis <= 0 || millis > 120_000) throw failure(Reason.TIMEOUT);
        timeoutMillis = millis;
    }
    @Override public PublicBenchmarkModelBroker.Reply call(PublicBenchmarkModelProtocol.Request input) throws IOException {
        return call(input, newDiagnostic());
    }
    @Override public HttpTrace newDiagnostic() { return new HttpTrace(); }
    @Override public PublicBenchmarkModelBroker.Reply call(PublicBenchmarkModelProtocol.Request input, HttpTrace diagnostic) throws IOException {
        HttpTrace trace = diagnostic == null ? newDiagnostic() : diagnostic;
        trace.event(HttpEvent.TRANSPORT_ENTER);
        Usage usage = null; Call owned = null;
        try {
            encode(request("0".repeat(32), 1, input.messages(), input.tools()));
            ObjectNode body = object().put("model", "glm-4.5-air").put("stream", false);
            var messages = body.putArray("messages");
            for (var message : input.messages()) {
                var value = messages.addObject().put("role", message.role());
                if (message.content() == null) value.putNull("content"); else value.put("content", message.content());
                if (message.reasoningContent() != null) value.put("reasoning_content", message.reasoningContent());
                if (message.toolCallId() != null) value.put("tool_call_id", message.toolCallId());
                if (message.toolCalls() != null) {
                    var calls = value.putArray("tool_calls");
                    for (var call : message.toolCalls()) {
                        var c = calls.addObject().put("id", call.id()).put("type", "function");
                        c.putObject("function").put("name", call.function().name()).put("arguments", call.function().arguments());
                    }
                }
            }
            if (!input.tools().isEmpty()) {
                var tools = body.putArray("tools");
                for (var tool : input.tools()) {
                    var f = tools.addObject().put("type", "function").putObject("function")
                            .put("name", tool.name()).put("description", tool.description());
                    f.set("parameters", tool.parameters());
                }
            }
            byte[] payload = JSON.writeValueAsBytes(body); require(payload.length <= MAX_FRAME);
            okhttp3.Request request = new okhttp3.Request.Builder().url(URL).header("Authorization", "Bearer " + key)
                    .tag(HttpTrace.class, trace)
                    .post(RequestBody.create(payload, MediaType.get("application/json; charset=utf-8"))).build();
            Call call = factory.newCall(request); owned = call;
            synchronized (this) {
                if (cancelled || active != null) throw failure(Reason.CANCELLED);
                active = call; call.timeout().timeout(timeoutMillis, TimeUnit.MILLISECONDS);
            }
            trace.event(HttpEvent.EXECUTE_ENTER);
            try (Response response = call.execute()) {
                if (response.code() < 200 || response.code() >= 300 || response.body() == null) throw failure(Reason.TRANSPORT);
                ResponseBody responseBody = response.body();
                if (responseBody.contentLength() > MAX_FRAME) throw failure(Reason.PROTOCOL);
                trace.event(HttpEvent.READ_BODY_ENTER);
                byte[] bytes = responseBody.byteStream().readNBytes(MAX_FRAME + 1);
                trace.event(HttpEvent.READ_BODY_EXIT);
                trace.event(HttpEvent.PARSE_ENTER);
                require(bytes.length <= MAX_FRAME);
                String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
                JsonNode root = JSON.readTree(text), u = root.path("usage");
                Long cached = null;
                if (u.has("prompt_tokens_details") && u.get("prompt_tokens_details").has("cached_tokens"))
                    cached = token(u.get("prompt_tokens_details").get("cached_tokens"));
                usage = new Usage(token(u.get("prompt_tokens")), token(u.get("completion_tokens")), cached);
                if (!usage.complete()) throw failure(Reason.USAGE);
                JsonNode choices = root.get("choices"); require(choices != null && choices.isArray() && choices.size() == 1);
                JsonNode m = choices.get(0).get("message"); require(m != null && "assistant".equals(m.path("role").textValue()));
                List<LlmClient.ToolCall> calls = null;
                if (m.hasNonNull("tool_calls")) {
                    JsonNode values = m.get("tool_calls"); require(values.isArray() && values.size() <= 64);
                    calls = new ArrayList<>();
                    for (var v : values) {
                        require("function".equals(v.path("type").textValue()));
                        JsonNode f = v.get("function"); require(f != null);
                        calls.add(new LlmClient.ToolCall(requiredText(v.get("id")),
                                new LlmClient.ToolCall.Function(requiredText(f.get("name")), requiredText(f.get("arguments")))));
                    }
                }
                var answer = new LlmClient.ChatResponse("assistant", text(m.get("content")), text(m.get("reasoning_content")), calls,
                        usage.inputTokens().intValue(), usage.outputTokens().intValue(), cached == null ? 0 : cached.intValue());
                encode(response("0".repeat(32), 1, answer, usage));
                trace.event(HttpEvent.PARSE_EXIT);
                return new PublicBenchmarkModelBroker.Reply(answer, usage);
            }
        } catch (Exception e) {
            trace.event(HttpEvent.TRANSPORT_FAILED, exceptionKind(e));
            if (usage != null && usage.complete()) return new PublicBenchmarkModelBroker.Reply(null, usage);
            throw failure(e instanceof BridgeException safe ? safe.reason() : Reason.TRANSPORT);
        } finally { synchronized (this) { if(active == owned) active = null; } trace.finished(); }
    }
    static ExceptionKind exceptionKind(Exception e) {
        if (e instanceof BridgeException) return ExceptionKind.BRIDGE;
        if (e instanceof java.net.SocketTimeoutException) return ExceptionKind.SOCKET_TIMEOUT;
        if (e instanceof InterruptedIOException) return ExceptionKind.INTERRUPTED_IO;
        if (e instanceof IOException) return ExceptionKind.IO;
        return ExceptionKind.OTHER;
    }
    /** Arguments may contain secrets; callbacks deliberately never inspect or retain them. */
    static EventListener listener(HttpTrace trace) {
        if (trace == null) return EventListener.NONE;
        return new EventListener() {
            public void callStart(Call call) { trace.event(HttpEvent.CALL_START); }
            public void dnsStart(Call call, String domain) { trace.event(HttpEvent.DNS_START); }
            public void dnsEnd(Call call, String domain, List<InetAddress> addresses) { trace.event(HttpEvent.DNS_END); }
            public void connectStart(Call call, InetSocketAddress address, Proxy proxy) { trace.event(HttpEvent.CONNECT_START); }
            public void secureConnectStart(Call call) { trace.event(HttpEvent.TLS_START); }
            public void secureConnectEnd(Call call, Handshake handshake) { trace.event(HttpEvent.TLS_END); }
            public void connectEnd(Call call, InetSocketAddress address, Proxy proxy, Protocol protocol) { trace.event(HttpEvent.CONNECT_END); }
            public void connectFailed(Call call, InetSocketAddress address, Proxy proxy, Protocol protocol, IOException e) {
                trace.event(HttpEvent.CONNECT_FAILED, exceptionKind(e));
            }
            public void connectionAcquired(Call call, okhttp3.Connection connection) { trace.event(HttpEvent.CONNECTION_ACQUIRED); }
            public void requestHeadersEnd(Call call, okhttp3.Request request) { trace.event(HttpEvent.REQUEST_HEADERS_END); }
            public void requestBodyEnd(Call call, long bytes) { trace.event(HttpEvent.REQUEST_BODY_END); }
            public void responseHeadersStart(Call call) { trace.event(HttpEvent.RESPONSE_HEADERS_AVAILABLE); }
            public void responseHeadersEnd(Call call, Response response) { trace.event(HttpEvent.RESPONSE_HEADERS_END); }
            public void responseBodyStart(Call call) { trace.event(HttpEvent.RESPONSE_BODY_AVAILABLE); }
            public void responseBodyEnd(Call call, long bytes) { trace.event(HttpEvent.RESPONSE_BODY_END); }
            public void callEnd(Call call) { trace.event(HttpEvent.CALL_END); }
            public void callFailed(Call call, IOException e) { trace.event(HttpEvent.CALL_FAILED, exceptionKind(e)); }
        };
    }
    private static Long token(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null;
    }
    private static String text(JsonNode value) throws IOException {
        if (value == null || value.isNull()) return null; return requiredText(value);
    }
    private static String requiredText(JsonNode value) throws IOException {
        require(value != null && value.isTextual()); return value.textValue();
    }
    @Override public synchronized void cancel() { cancelled = true; if (active != null) active.cancel(); }
}
