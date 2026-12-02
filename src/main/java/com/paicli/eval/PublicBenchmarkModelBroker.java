package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.paicli.llm.LlmClient;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.paicli.eval.PublicBenchmarkModelProtocol.*;

/** One offline/injected model session. No default transport, executable entry point or credentials. */
public final class PublicBenchmarkModelBroker implements AutoCloseable {
    static final long CLEANUP_RESERVE_MILLIS = 60_000;
    public record Limits(int calls, long tokens, long elapsedMillis, long callMillis, long ioMillis) {
        public Limits {
            if (calls <= 0 || calls > 10_000 || tokens <= 0 || elapsedMillis <= 0 || elapsedMillis > 86_400_000
                    || callMillis <= 0 || callMillis > 120_000 || ioMillis <= 0 || ioMillis > 10_000)
                throw new IllegalArgumentException("invalid bridge limits");
        }
    }
    public record Reply(LlmClient.ChatResponse response, Usage usage) { }
    /** cancel must abort the owned I/O, not merely interrupt a Java worker. Quiescence is reported separately. */
    public interface Transport {
        Reply call(Request request) throws Exception;
        void cancel();
        default void callTimeout(long millis) throws IOException { }
        default HttpTrace newDiagnostic() { return null; }
        default Reply call(Request request, HttpTrace diagnostic) throws Exception { return call(request); }
    }
    public enum HttpEvent { TRANSPORT_ENTER, EXECUTE_ENTER, CALL_START, DNS_START, DNS_END,
        CONNECT_START, CONNECT_END, CONNECT_FAILED, TLS_START, TLS_END, CONNECTION_ACQUIRED,
        REQUEST_HEADERS_END, REQUEST_BODY_END, RESPONSE_HEADERS_AVAILABLE, RESPONSE_HEADERS_END,
        RESPONSE_BODY_AVAILABLE, RESPONSE_BODY_END, CALL_END, CALL_FAILED,
        READ_BODY_ENTER, READ_BODY_EXIT, PARSE_ENTER, PARSE_EXIT, TRANSPORT_FAILED, TRANSPORT_EXIT }
    public enum ExceptionKind { SOCKET_TIMEOUT, INTERRUPTED_IO, IO, BRIDGE, OTHER }
    public record HttpObservation(HttpEvent event, long atMillis, ExceptionKind exceptionKind) { }
    /** Times are relative to trace creation, independently of broker serve time. Missing events mean
     * not observed, never zero duration. Finished means adapter finally ran, not upstream completion. */
    public record HttpSnapshot(long snapshotAtMillis, boolean brokerCancelRequested, boolean transportFinished,
                               boolean eventsMayBeIncomplete, long droppedEvents, List<HttpObservation> events) { }
    /** Call-owned, fixed storage. Event callbacks perform no I/O or locking and retain no HTTP data. */
    public static final class HttpTrace {
        static final int MAX_EVENTS = 64;
        private final java.util.function.LongSupplier clock;
        private final long started;
        private final java.util.concurrent.atomic.AtomicReferenceArray<HttpObservation> events =
                new java.util.concurrent.atomic.AtomicReferenceArray<>(MAX_EVENTS);
        private final java.util.concurrent.atomic.AtomicLong count = new java.util.concurrent.atomic.AtomicLong();
        private volatile boolean cancelRequested, finished;
        public HttpTrace() { this(System::nanoTime); }
        HttpTrace(java.util.function.LongSupplier clock) { this.clock = clock; started = clock.getAsLong(); }
        private long millis() { return Math.max(0, TimeUnit.NANOSECONDS.toMillis(clock.getAsLong() - started)); }
        void event(HttpEvent event) { event(event, null); }
        void event(HttpEvent event, ExceptionKind kind) {
            try {
                long index = count.getAndIncrement();
                if (index < MAX_EVENTS) events.set((int) index, new HttpObservation(event, millis(), kind));
            } catch (RuntimeException ignored) { /* diagnostics cannot change transport behavior */ }
        }
        void cancelRequested() { cancelRequested = true; }
        void finished() { event(HttpEvent.TRANSPORT_EXIT); finished = true; }
        public HttpSnapshot snapshot() {
            boolean done = finished; long observed = count.get();
            List<HttpObservation> copy = new ArrayList<>(); boolean gap = false;
            for (int i = 0; i < Math.min(observed, MAX_EVENTS); i++) {
                HttpObservation value = events.get(i); if (value == null) gap = true; else copy.add(value);
            }
            long dropped = Math.max(0, observed - MAX_EVENTS);
            return new HttpSnapshot(millis(), cancelRequested, done, !done || gap || dropped > 0,
                    dropped, List.copyOf(copy));
        }
    }
    public enum State { RESERVED, DISPATCH_INTENT, NOT_SENT, COMPLETED_KNOWN, TERMINAL_UNKNOWN, DELIVERED, DELIVERY_FAILED }
    public record Entry(String version, String sessionId, String identity, long callId, State state,
                        Long inputTokens, Long outputTokens, Long cachedInputTokens) { }
    @FunctionalInterface public interface Journal { void append(Entry entry) throws IOException; }
    public enum DeadlineKind { CALL_LIMIT, TOTAL_ELAPSED }
    /** Times are relative to this serve() only. Duration ends at local terminal observation, not upstream completion. */
    public record CallDiagnostic(long callId, long reservedAtMillis, Long dispatchStartedAtMillis,
                                 long terminalObservedAtMillis, Long observedDurationMillis,
                                 Long effectiveCallTimeoutMillis, Long deadlineAtMillis,
                                 DeadlineKind deadlineKind, State terminalState, Reason stopReason,
                                 HttpSnapshot terminalHttpSnapshot) { }
    /** Post-cleanup observation only; cannot revise the frozen terminal state, usage or snapshot. */
    public record FinalHttpDiagnostic(long callId, HttpSnapshot snapshot) { }
    public record Result(boolean completed, Reason reason, UsageState usageState, int reservedCalls,
                         int dispatchAttempts, long knownInputTokens, long knownOutputTokens,
                         boolean journalComplete, boolean transportQuiescent, Limits effectiveLimits,
                         List<CallDiagnostic> callDiagnostics) { }

    private final Connection connection;
    private final String session, identity;
    private final Limits limits;
    private final Transport transport;
    private final Journal journal;
    private final java.util.function.LongSupplier clock;
    private final Map<String, JsonNode> approvedTools;
    private final AtomicBoolean used = new AtomicBoolean(), stopped = new AtomicBoolean(), cancelRequested = new AtomicBoolean();
    private final ExecutorService worker = daemon("model-broker-transport");
    private volatile boolean transportRunning, cancelRunning;
    private EvalBudget budget;
    private long currentId, knownInput, knownOutput;
    private final java.util.concurrent.atomic.AtomicInteger dispatched = new java.util.concurrent.atomic.AtomicInteger();
    private State state;
    private Usage currentUsage;
    private Set<String> requestedToolNames = Set.of();
    private boolean journalComplete = true;
    private CompletableFuture<Reply> pending;
    private long serveStarted;
    private final List<CallDiagnostic> callDiagnostics = new ArrayList<>();
    private CallTiming currentTiming;
    private final List<CallTiming> diagnosticTimings = new CopyOnWriteArrayList<>();
    private static final class CallTiming {
        final long callId, reservedAt;
        volatile Long dispatchStartedAt, effectiveTimeout;
        Long deadlineAt;
        DeadlineKind deadlineKind;
        volatile HttpTrace http;
        CallTiming(long callId, long reservedAt) { this.callId = callId; this.reservedAt = reservedAt; }
    }

    public PublicBenchmarkModelBroker(Connection connection, String session, String identity, Limits limits,
                                      List<LlmClient.Tool> approvedTools, Transport transport, Journal journal) throws IOException {
        this(connection, session, identity, limits, approvedTools, transport, journal, System::nanoTime);
    }
    PublicBenchmarkModelBroker(Connection connection, String session, String identity, Limits limits,
                               List<LlmClient.Tool> approvedTools, Transport transport, Journal journal,
                               java.util.function.LongSupplier clock) throws IOException {
        this.connection = Objects.requireNonNull(connection);
        hello(session, identity);
        this.session = session; this.identity = identity; this.limits = Objects.requireNonNull(limits);
        this.transport = Objects.requireNonNull(transport); this.journal = Objects.requireNonNull(journal);
        this.clock = Objects.requireNonNull(clock);
        // Snapshot trusted, externally frozen schemas. This class does not manufacture authorization.
        Frame schemas = request(session, 1, List.of(LlmClient.Message.user("profile")), approvedTools);
        Map<String, JsonNode> copy = new HashMap<>();
        for (JsonNode tool : schemas.value().get("tools")) copy.put(tool.get("name").textValue(), tool.deepCopy());
        this.approvedTools = Map.copyOf(copy);
    }

    public Result serve() {
        if (!used.compareAndSet(false, true)) return new Result(false, Reason.CLOSED, UsageState.NOT_SENT, 0, 0, 0, 0, false, quiescent(), limits, List.of());
        budget = new EvalBudget(limits.calls, limits.tokens, 1, limits.elapsedMillis);
        serveStarted = clock.getAsLong();
        long deadline = serveStarted + TimeUnit.MILLISECONDS.toNanos(limits.elapsedMillis);
        Reason reason = null;
        boolean completed = false;
        try {
            if (stopped.get()) throw failure(Reason.CANCELLED);
            connection.send(hello(session, identity), timeLeft(deadline, limits.ioMillis));
            Frame ready = connection.receive(timeLeft(deadline, limits.elapsedMillis));
            require("ready".equals(ready.type()) && session.equals(ready.sessionId())
                    && identity.equals(ready.value().get("executionIdentitySha256").textValue()));
            CompletableFuture<Frame> incoming = connection.receiveAsync();
            long callDeadline = deadline;
            for (;;) {
                if (stopped.get()) throw failure(Reason.CANCELLED);
                long wait = timeLeft(pending == null ? deadline : Math.min(deadline, callDeadline), 50);
                // Input first: a second request observed while a call is pending is never queued.
                if (incoming.isDone()) {
                    Frame frame = safeGet(incoming);
                    require(session.equals(frame.sessionId()));
                    if ("cancel".equals(frame.type())) {
                        require(pending != null && frame.requestId() == currentId);
                        throw failure(Reason.CANCELLED);
                    }
                    require(pending == null);
                    if ("finish".equals(frame.type())) {
                        require(frame.value().get("lastRequestId").longValue() == currentId
                                && "completed".equals(frame.value().get("status").textValue()));
                        connection.send(frame(session, "closed", object().put("lastRequestId", currentId)
                                .put("status", "completed")), timeLeft(deadline, limits.ioMillis));
                        completed = true; break;
                    }
                    require("request".equals(frame.type()) && frame.requestId() == currentId + 1);
                    for (JsonNode tool : frame.value().get("tools"))
                        require(tool.equals(approvedTools.get(tool.get("name").textValue())));
                    if (!budget.reserveLlmCall()) throw failure(Reason.BUDGET);
                    currentId = frame.requestId(); state = null; currentUsage = null;
                    currentTiming = new CallTiming(currentId, clock.getAsLong());
                    diagnosticTimings.add(currentTiming);
                    append(State.RESERVED, null);
                    // Request parsing is completed before intent is forced or the transport starts.
                    Request request = request(frame);
                    requestedToolNames = request.tools().stream().map(LlmClient.Tool::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
                    requireDispatchTime(deadline); // RESERVED -> NOT_SENT on rejection; no intent was written.
                    append(State.DISPATCH_INTENT, null);
                    // force() may have consumed the reserve. Recheck before submitting any provider work.
                    requireDispatchTime(deadline);
                    callDeadline = Math.min(deadline, clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(limits.callMillis));
                    currentTiming.deadlineAt = callDeadline;
                    currentTiming.deadlineKind = callDeadline == deadline ? DeadlineKind.TOTAL_ELAPSED : DeadlineKind.CALL_LIMIT;
                    final CallTiming timing = currentTiming;
                    timing.http = transport.newDiagnostic();
                    final long dispatchDeadline = callDeadline;
                    pending = new CompletableFuture<>();
                    CompletableFuture<Reply> target = pending;
                    worker.execute(() -> {
                        transportRunning = true;
                        try {
                            // Scheduling delay also consumes time. No Transport call below the reserve.
                            requireDispatchTime(deadline);
                            long effectiveTimeout = timeLeft(dispatchDeadline, limits.callMillis);
                            timing.effectiveTimeout = effectiveTimeout;
                            transport.callTimeout(effectiveTimeout);
                            timing.dispatchStartedAt = clock.getAsLong();
                            if (cancelRequested.get() && timing.http != null) timing.http.cancelRequested();
                            dispatched.incrementAndGet();
                            target.complete(transport.call(request, timing.http));
                        } catch (Exception e) { target.completeExceptionally(e instanceof BridgeException ? e : failure(Reason.TRANSPORT)); }
                        finally { transportRunning = false; }
                    });
                    incoming = connection.receiveAsync();
                    continue;
                }
                if (pending != null && pending.isDone()) {
                    Reply reply = safeGet(pending);
                    if (reply == null || reply.usage == null || !reply.usage.complete()) throw failure(Reason.USAGE);
                    // Usage is independent of response shape/delivery. Never erase confirmed consumption.
                    acceptUsage(reply.usage);
                    Frame response = response(session, currentId, reply.response, reply.usage);
                    encode(response);
                    for (LlmClient.ToolCall call : reply.response.toolCalls() == null ? List.<LlmClient.ToolCall>of() : reply.response.toolCalls())
                        require(requestedToolNames.contains(call.function().name()));
                    try { connection.send(response, timeLeft(deadline, limits.ioMillis)); }
                    catch (IOException e) { append(State.DELIVERY_FAILED, reply.usage); throw e; }
                    append(State.DELIVERED, reply.usage);
                    observeCall(null);
                    pending = null;
                    continue;
                }
                CompletableFuture<?> changed = pending == null ? incoming : CompletableFuture.anyOf(incoming, pending);
                try { changed.get(wait, TimeUnit.MILLISECONDS); }
                catch (TimeoutException ignored) { }
                catch (ExecutionException ignored) { /* safeGet on the next iteration, never expose cause */ }
            }
        } catch (Exception e) {
            reason = e instanceof BridgeException safe ? safe.reason()
                    : e instanceof InterruptedException ? Reason.CANCELLED : Reason.TRANSPORT;
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            // A response may have completed concurrently with EOF/cancel. Preserve independently known usage.
            if (journalComplete && state == State.DISPATCH_INTENT && pending != null && pending.isDone()
                    && !pending.isCompletedExceptionally()) {
                Reply reply = pending.getNow(null);
                if (reply != null && reply.usage != null && reply.usage.complete()) {
                    try { acceptUsage(reply.usage); } catch (IOException ignored) { reason = Reason.JOURNAL; }
                }
            }
            terminateOutstanding();
            observeCall(reason);
            requestTransportCancel();
            try { connection.send(error(session, currentId, reason, usageState()), Math.min(100, limits.ioMillis)); }
            catch (Exception ignored) { }
        } finally {
            close();
        }
        return new Result(completed, reason, usageState(), budget.llmCalls(), dispatched.get(),
                knownInput, knownOutput, journalComplete, quiescent(), limits, List.copyOf(callDiagnostics));
    }

    private long relativeMillis(long nanos) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(nanos - serveStarted));
    }
    private void observeCall(Reason reason) {
        if (currentTiming == null) return;
        long observed = clock.getAsLong();
        CallTiming timing = currentTiming;
        Long dispatchedAt = timing.dispatchStartedAt;
        callDiagnostics.add(new CallDiagnostic(timing.callId, relativeMillis(timing.reservedAt),
                dispatchedAt == null ? null : relativeMillis(dispatchedAt), relativeMillis(observed),
                dispatchedAt == null ? null : Math.max(0, TimeUnit.NANOSECONDS.toMillis(observed - dispatchedAt)),
                timing.effectiveTimeout, timing.deadlineAt == null ? null : relativeMillis(timing.deadlineAt),
                timing.deadlineKind, state, reason, timing.http == null ? null : timing.http.snapshot()));
        currentTiming = null;
    }

    private void acceptUsage(Usage usage) throws IOException {
        append(State.COMPLETED_KNOWN, usage);
        currentUsage = usage;
        knownInput = Math.addExact(knownInput, usage.inputTokens());
        knownOutput = Math.addExact(knownOutput, usage.outputTokens());
        // Existing EvalBudget adds int arguments before widening. Two calls keep both additions safe.
        budget.recordTokens(usage.inputTokens().intValue(), 0);
        budget.recordTokens(0, usage.outputTokens().intValue());
    }

    private void append(State next, Usage usage) throws IOException {
        try {
            journal.append(new Entry(VERSION, session, identity, currentId, next,
                    usage == null ? null : usage.inputTokens(), usage == null ? null : usage.outputTokens(),
                    usage == null ? null : usage.cachedInputTokens()));
            state = next;
        } catch (Exception e) { journalComplete = false; throw failure(Reason.JOURNAL); }
    }
    private void terminateOutstanding() {
        if (!journalComplete) return; // A failed force may have written a partial event. Never append past it.
        try {
            if (state == State.RESERVED) append(State.NOT_SENT, null);
            else if (state == State.DISPATCH_INTENT) append(State.TERMINAL_UNKNOWN, null);
            else if (state == State.COMPLETED_KNOWN) append(State.DELIVERY_FAILED, currentUsage);
        } catch (Exception ignored) { journalComplete = false; }
    }
    private UsageState usageState() {
        if (!journalComplete || state == State.DISPATCH_INTENT || state == State.TERMINAL_UNKNOWN) return UsageState.UNKNOWN;
        if (state == State.COMPLETED_KNOWN || state == State.DELIVERED || state == State.DELIVERY_FAILED) return UsageState.KNOWN;
        return UsageState.NOT_SENT;
    }
    private void requireDispatchTime(long deadline) throws IOException {
        if (stopped.get()) throw failure(Reason.CANCELLED);
        long remaining = deadline - clock.getAsLong();
        if (remaining <= 0) throw failure(Reason.TIMEOUT);
        if (!budget.checkTime() || remaining < TimeUnit.MILLISECONDS.toNanos(1000))
            throw failure(Reason.BUDGET);
    }
    private long timeLeft(long deadline, long cap) throws IOException {
        long nanos = deadline - clock.getAsLong();
        if (nanos <= 0) throw failure(Reason.TIMEOUT);
        return Math.min(cap, Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos)));
    }
    private static <T> T safeGet(CompletableFuture<T> future) throws IOException {
        try { return future.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw failure(Reason.CANCELLED); }
        catch (Exception e) {
            if (e.getCause() instanceof BridgeException safe) throw safe;
            throw failure(Reason.TRANSPORT);
        }
    }
    private void requestTransportCancel() {
        if (!cancelRequested.compareAndSet(false, true)) return;
        for (CallTiming timing : diagnosticTimings)
            if (timing.dispatchStartedAt != null && timing.http != null && !timing.http.finished) timing.http.cancelRequested();
        cancelRunning = true;
        Thread thread = new Thread(() -> { try { transport.cancel(); } catch (Exception ignored) { }
            finally { cancelRunning = false; } }, "model-broker-cancel");
        thread.setDaemon(true); thread.start();
    }
    public boolean quiescent() { return !transportRunning && !cancelRunning && worker.isTerminated() && connection.quiescent(); }
    public List<FinalHttpDiagnostic> finalHttpDiagnostics() {
        return diagnosticTimings.stream().map(t -> new FinalHttpDiagnostic(t.callId,
                t.http == null ? null : t.http.snapshot())).toList();
    }
    @Override public void close() {
        if (!stopped.compareAndSet(false, true)) return;
        connection.close();
        requestTransportCancel();
        worker.shutdownNow();
    }

    @FunctionalInterface interface ProcessLauncher { Process start(List<String> command) throws IOException; }
    record DockerSession(Result broker, boolean stopConfirmed, int attachExitCode, long discardedStderrBytes,
                         boolean stderrRejected, boolean processQuiescent, Boolean finalBrokerQuiescent,
                         List<FinalHttpDiagnostic> finalHttpDiagnostics) { }

    /** Bounded CLI controls never return or persist arbitrary Docker error output. */
    static PublicBenchmarkRunner.DockerControlResult boundedControl(List<String> command, java.time.Duration timeout) throws Exception {
        Process process = startMinimal(command);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicBoolean oversized = new AtomicBoolean();
        Thread drain = new Thread(() -> {
            try (InputStream stream = process.getInputStream()) {
                byte[] bytes = new byte[4096]; int n;
                while ((n=stream.read(bytes))!=-1) {
                    if (output.size()+n > 16*1024) { oversized.set(true); process.destroyForcibly(); break; }
                    output.write(bytes,0,n);
                }
            } catch(Exception ignored) { oversized.set(true); }
        }, "solve-control-drain");
        drain.setDaemon(true); drain.start();
        AtomicBoolean stderrRejected = new AtomicBoolean();
        Thread err = discard(process.getErrorStream(), process, new java.util.concurrent.atomic.AtomicLong(), stderrRejected);
        try {
            if (!process.waitFor(timeout.toMillis(),TimeUnit.MILLISECONDS)) throw failure(Reason.TIMEOUT);
            drain.join(1000); err.join(1000);
            if (drain.isAlive() || err.isAlive() || oversized.get() || stderrRejected.get()) throw failure(Reason.TRANSPORT);
            return new PublicBenchmarkRunner.DockerControlResult(process.exitValue(),
                    process.exitValue()==0 ? output.toString(java.nio.charset.StandardCharsets.UTF_8) : "public_solve_control_error");
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }
    static Process startMinimal(List<String> command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(false);
        Map<String,String> environment = minimalEnvironment(builder.environment());
        builder.environment().clear(); builder.environment().putAll(environment);
        return builder.start();
    }
    /** Host CLI configuration only; never added to the Agent container environment. */
    static Map<String,String> minimalEnvironment(Map<String,String> inherited) throws IOException {
        Map<String,String> environment = new HashMap<>();
        for (String name : List.of("PATH","SystemRoot","WINDIR","TEMP","TMP"))
            inherited.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).findFirst()
                    .ifPresent(e -> environment.put(e.getKey(),e.getValue()));
        var configs = inherited.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase("DOCKER_CONFIG")).toList();
        if (!configs.isEmpty()) {
            if (configs.size() != 1) throw new IOException("invalid Docker config directory");
            String value = configs.get(0).getValue();
            if (value == null || value.isBlank() || value.chars().anyMatch(Character::isISOControl))
                throw new IOException("invalid Docker config directory");
            try {
                Path directory = Path.of(value);
                if (!directory.isAbsolute() || !Files.isDirectory(directory))
                    throw new IOException("invalid Docker config directory");
                environment.put("DOCKER_CONFIG", directory.toRealPath().toString());
            } catch (IOException | RuntimeException ignored) {
                throw new IOException("invalid Docker config directory");
            }
        }
        return environment;
    }
    private static Thread discard(InputStream input, Process process, java.util.concurrent.atomic.AtomicLong count,
                                  AtomicBoolean rejected) {
        Thread thread = new Thread(() -> {
            try (input) {
                byte[] bytes = new byte[4096]; int n;
                while ((n=input.read(bytes))!=-1) if(count.addAndGet(n)>1024*1024) {
                    rejected.set(true); process.destroyForcibly(); break;
                }
            } catch(Exception ignored) { rejected.set(true); }
        }, "solve-stderr-discard"); thread.setDaemon(true);thread.start();return thread;
    }
    static void inspectSolve(PublicBenchmarkAgentRunner.PreparedRun prepared, PublicBenchmarkAgentRunner.SolveRequest request,
                             PublicBenchmarkRunner.DockerControl control) throws Exception {
        var inspected=control.execute(List.of("docker","inspect","--format={{json .}}",prepared.containerName()),java.time.Duration.ofSeconds(10));
        require(inspected.exitCode()==0 && inspected.output().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=16*1024);
        JsonNode root=JSON.readTree(inspected.output()), config=root.path("Config"), host=root.path("HostConfig");
        require(request.imageId().equals(root.path("Image").textValue()) && !config.path("Tty").asBoolean(true)
                && config.path("OpenStdin").asBoolean(false) && "65532:65532".equals(config.path("User").textValue())
                && "none".equals(host.path("NetworkMode").textValue()) && "none".equals(host.path("LogConfig").path("Type").textValue())
                && host.path("ReadonlyRootfs").asBoolean(false) && !host.path("Privileged").asBoolean(true)
                && host.path("CapDrop").isArray() && host.path("CapDrop").size()==1
                && "ALL".equalsIgnoreCase(host.path("CapDrop").get(0).asText())
                && host.path("SecurityOpt").isArray() && host.path("SecurityOpt").toString().contains("no-new-privileges"));
        require(config.path("Env").isArray());
        Set<String> envNames=Set.of("PATH","JAVA_HOME","JAVA_VERSION","LANG","LC_ALL","TZ","NO_COLOR");
        for(JsonNode env:config.path("Env")) {
            require(env.isTextual()); String value=env.textValue(); int split=value.indexOf('=');
            require(split>0 && envNames.contains(value.substring(0,split)));
        }
        JsonNode mounts=host.path("Mounts"); require(mounts.isArray() && mounts.size()==2);
        Map<String,JsonNode> indexed=new HashMap<>();for(JsonNode mount:mounts) indexed.put(mount.path("Target").asText(),mount);
        JsonNode input=indexed.get(PublicBenchmarkAgentRunner.CONTAINER_TASK_INPUT), workspace=indexed.get("/workspace");
        require(input!=null && workspace!=null && "bind".equals(input.path("Type").asText()) && "bind".equals(workspace.path("Type").asText())
                && input.path("ReadOnly").asBoolean(false)
                && (!workspace.has("ReadOnly") || workspace.path("ReadOnly").isBoolean() && !workspace.path("ReadOnly").booleanValue())
                && request.input().toRealPath().toString().equals(input.path("Source").asText())
                && request.workspace().toRealPath().toString().equals(workspace.path("Source").asText()));
    }
    /** Agent bytes and stderr remain separate. No payload stream is accumulated or logged. */
    static DockerSession runDocker(PublicBenchmarkAgentRunner.PreparedRun prepared, PublicBenchmarkAgentRunner.SolveRequest request,
                                  Limits limits, List<LlmClient.Tool> tools, Transport transport, Journal journal,
                                  ProcessLauncher launcher, PublicBenchmarkRunner.DockerControl control) throws IOException {
        Result result=null; Process attach=null; PublicBenchmarkModelBroker broker=null;
        Thread stderr=null; var count=new java.util.concurrent.atomic.AtomicLong(); var rejected=new AtomicBoolean();
        boolean created=false,stopped=false,quiescent=false; int exit=-1;
        long deadline=System.nanoTime()+prepared.timeout().toNanos();
        try {
            created=true; // Even create failure can leave an owned container; cleanup must attempt stop/inspect.
            var creation=control.execute(prepared.command(),java.time.Duration.ofSeconds(10)); require(creation.exitCode()==0);
            inspectSolve(prepared,request,control);
            long remaining=TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime())-CLEANUP_RESERVE_MILLIS;
            require(remaining>=1000);
            attach=launcher.start(List.of("docker","start","--attach","--interactive",prepared.containerName()));
            Process owned=attach;
            stderr=discard(owned.getErrorStream(),owned,count,rejected);
            var connection=new Connection(owned.getInputStream(),owned.getOutputStream(),
                    () -> { try { owned.getOutputStream().close(); } catch(Exception ignored) { } });
            var actual=new Limits(limits.calls(),limits.tokens(),Math.min(limits.elapsedMillis(),remaining),limits.callMillis(),limits.ioMillis());
            broker=new PublicBenchmarkModelBroker(connection,request.session(),request.identity(),actual,tools,transport,journal);
            result=broker.serve();
            if(result.completed() && !rejected.get() && owned.waitFor(5000,TimeUnit.MILLISECONDS)) exit=owned.exitValue();
        } catch(Exception ignored) { /* fixed result, no CLI/provider text */ }
        finally {
            if(broker!=null) broker.close(); else try { transport.cancel(); }catch(Exception ignored) { }
            if(attach!=null && attach.isAlive()) attach.destroyForcibly();
            if(created) try { PublicBenchmarkRunner.requireContainerStopped(prepared.containerName(),false,control); stopped=true; }
            catch(Exception ignored) { stopped=false; }
            if(attach!=null) {
                try { attach.getOutputStream().close();attach.getInputStream().close();attach.getErrorStream().close();
                    attach.waitFor(1000,TimeUnit.MILLISECONDS); if(stderr!=null)stderr.join(1000); }
                catch(Exception ignored) { }
                quiescent=!attach.isAlive() && (stderr==null || !stderr.isAlive());
            }
            if(broker!=null) {
                long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1000);
                while(!broker.quiescent() && System.nanoTime()<until) try { Thread.sleep(5); }catch(InterruptedException e){Thread.currentThread().interrupt();break;}
                quiescent=quiescent && broker.quiescent();
            }
        }
        return new DockerSession(result,stopped,exit,count.get(),rejected.get(),quiescent,
                broker == null ? null : broker.quiescent(), broker == null ? List.of() : broker.finalHttpDiagnostics());
    }
    /** CREATE_NEW only. Recovery is read-only and never resumes a model call or rewrites old evidence. */
    public static final class FileJournal implements Journal, AutoCloseable {
        private final FileChannel channel;
        private final int maxEntries;
        private int count;
        public FileJournal(Path path, int maxCalls) throws IOException {
            try {
                require(maxCalls > 0 && maxCalls <= 10_000);
                Path absolute = path.toAbsolutePath().normalize();
                require(absolute.getParent() != null && absolute.getParent().equals(absolute.getParent().toRealPath())
                        && !Files.isSymbolicLink(absolute));
                channel = FileChannel.open(absolute, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                maxEntries = maxCalls * 5;
            } catch (Exception e) { throw failure(Reason.JOURNAL); }
        }
        @Override public synchronized void append(Entry entry) throws IOException {
            try {
                validateEntry(entry);
                require(count < maxEntries);
                byte[] bytes = (JSON.writeValueAsString(entry) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                require(bytes.length <= 1024);
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
                count++;
            } catch (Exception e) { throw failure(Reason.JOURNAL); }
        }
        @Override public void close() throws IOException { try { channel.close(); } catch (Exception e) { throw failure(Reason.JOURNAL); } }
    }
    public record Recovery(boolean valid, int knownCalls, int unknownCalls, int notSentCalls,
                           long knownInputTokens, long knownOutputTokens, boolean complete) { }
    public static Recovery recover(Path path, String session, String identity, int maxCalls) {
        Map<Long, Entry> last = new LinkedHashMap<>();
        boolean valid = true;
        try {
            hello(session, identity);
            require(maxCalls > 0 && maxCalls <= 10_000 && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(path) && Files.size(path) <= (long) maxCalls * 5 * 1024);
            try (InputStream input = Files.newInputStream(path)) {
                int count = 0;
                for (;;) {
                    ByteArrayOutputStream line = new ByteArrayOutputStream();
                    int b;
                    while ((b = input.read()) != -1 && b != '\n') { require(line.size() < 1024); line.write(b); }
                    if (b == -1) { require(line.size() == 0); break; }
                    require(++count <= maxCalls * 5 && line.size() > 0);
                    String text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(ByteBuffer.wrap(line.toByteArray())).toString();
                    JsonNode node = JSON.readTree(text);
                    exact(node, Set.of("version", "sessionId", "identity", "callId", "state", "inputTokens", "outputTokens", "cachedInputTokens"));
                    integer(node.get("callId"), 1, maxCalls);
                    for (String field : List.of("inputTokens", "outputTokens", "cachedInputTokens"))
                        if (!node.get(field).isNull()) integer(node.get(field), 0, Integer.MAX_VALUE);
                    Entry entry = JSON.treeToValue(node, Entry.class);
                    validateEntry(entry);
                    require(session.equals(entry.sessionId) && identity.equals(entry.identity));
                    Entry previous = last.get(entry.callId);
                    if (previous == null) require(entry.state == State.RESERVED && entry.callId == last.size() + 1
                            && (last.isEmpty() || last.get(entry.callId - 1).state == State.DELIVERED));
                    else require(transition(previous, entry));
                    last.put(entry.callId, entry);
                }
            }
        } catch (Exception e) { valid = false; }
        int known = 0, unknown = 0, notSent = 0;
        long input = 0, output = 0;
        for (Entry entry : last.values()) {
            if (entry.state == State.COMPLETED_KNOWN || entry.state == State.DELIVERED || entry.state == State.DELIVERY_FAILED) {
                known++; input += entry.inputTokens; output += entry.outputTokens;
            } else if (entry.state == State.NOT_SENT) notSent++;
            else unknown++;
        }
        return new Recovery(valid, known, unknown, notSent, input, output, valid && unknown == 0);
    }
    private static boolean transition(Entry before, Entry after) {
        return switch (before.state) {
            case RESERVED -> after.state == State.DISPATCH_INTENT || after.state == State.NOT_SENT;
            case DISPATCH_INTENT -> after.state == State.COMPLETED_KNOWN || after.state == State.TERMINAL_UNKNOWN;
            case COMPLETED_KNOWN -> (after.state == State.DELIVERED || after.state == State.DELIVERY_FAILED)
                    && Objects.equals(before.inputTokens, after.inputTokens) && Objects.equals(before.outputTokens, after.outputTokens)
                    && Objects.equals(before.cachedInputTokens, after.cachedInputTokens);
            default -> false;
        };
    }
    private static void validateEntry(Entry entry) throws IOException {
        require(entry != null && VERSION.equals(entry.version) && entry.sessionId != null && entry.sessionId.matches("[0-9a-f]{32}")
                && entry.identity != null && entry.identity.matches("[0-9a-f]{64}") && entry.callId > 0 && entry.callId <= 10_000
                && entry.state != null);
        boolean known = entry.state == State.COMPLETED_KNOWN || entry.state == State.DELIVERED || entry.state == State.DELIVERY_FAILED;
        if (known) require(new Usage(entry.inputTokens, entry.outputTokens, entry.cachedInputTokens).complete());
        else require(entry.inputTokens == null && entry.outputTokens == null && entry.cachedInputTokens == null);
    }
}
