package com.paicli.mcp;

import com.paicli.mcp.config.McpConfigLoader;
import com.paicli.mcp.config.McpServerConfig;
import com.paicli.mcp.notifications.NotificationRouter;
import com.paicli.mcp.oauth.McpOAuthSession;
import com.paicli.mcp.sampling.McpSampling;
import com.paicli.mcp.protocol.McpToolDescriptor;
import com.paicli.mcp.resources.McpResourceCache;
import com.paicli.mcp.resources.McpResourceContent;
import com.paicli.mcp.resources.McpResourceDescriptor;
import com.paicli.mcp.resources.McpResourceTool;
import com.paicli.policy.AuditLog;
import com.paicli.mcp.transport.McpTransport;
import com.paicli.mcp.transport.StdioTransport;
import com.paicli.mcp.transport.StreamableHttpTransport;
import com.paicli.tool.ToolOutput;
import com.paicli.tool.ToolRegistry;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class McpServerManager implements AutoCloseable {
    private static final Duration STARTUP_PROGRESS_INTERVAL = Duration.ofSeconds(5);

    private final ToolRegistry toolRegistry;
    private final Path projectDir;
    private final McpConfigLoader configLoader;
    private final Map<String, McpServer> servers = new ConcurrentHashMap<>();
    private final McpResourceCache resourceCache = new McpResourceCache();

    private static final int MAX_RECOVERY_ATTEMPTS = 3;
    private final java.util.concurrent.ScheduledExecutorService maintenance = Executors.newScheduledThreadPool(4, r -> {
        Thread thread = new Thread(r, "paicli-mcp-maintenance");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean closed;
    private volatile McpSampling sampling;

    /** Sampling is negotiated at initialize. Existing opted-in connections must change generation. */
    public void setSampling(McpSampling next) {
        switchSampling(next, null);
    }

    public void clearSampling(McpSampling installed) {
        switchSampling(null, java.util.Objects.requireNonNull(installed));
    }

    private void switchSampling(McpSampling next, McpSampling expected) {
        Map<McpServer, Long> reconnect = new LinkedHashMap<>();
        synchronized (this) {
            if (closed || sampling == next || (expected != null && sampling != expected)) return;
            sampling = next;
            for (McpServer server : servers.values()) {
                synchronized (server) {
                    if (!server.config().isStdio() || !server.config().isSampling() || server.config().isDisabled()
                            || (server.status() != McpServerStatus.READY && server.status() != McpServerStatus.STARTING)) {
                        continue;
                    }
                    resetConnection(server);
                    server.status(McpServerStatus.STARTING);
                    reconnect.put(server, server.generation);
                }
            }
            if (Thread.currentThread().isInterrupted()) {
                reconnect.forEach((server, generation) -> maintenance.execute(() -> start(server, generation)));
                return;
            }
        }
        // A slow handshake must remain cancellable by disable, a later switch or close.
        reconnect.forEach(this::start);
    }

    public McpServerManager(ToolRegistry toolRegistry, Path projectDir) {
        this(toolRegistry, projectDir, new McpConfigLoader(projectDir));
    }

    public McpServerManager(ToolRegistry toolRegistry, Path projectDir, McpConfigLoader configLoader) {
        this.toolRegistry = toolRegistry;
        this.projectDir = projectDir.toAbsolutePath().normalize();
        this.configLoader = configLoader;
    }

    public synchronized void loadConfiguredServers() throws IOException {
        Map<String, McpServerConfig> configs = configLoader.load();
        if (closed) throw new IOException("MCP manager closed");
        for (McpServer server : servers.values()) {
            synchronized (server) {
                servers.remove(server.name(), server);
                stop(server);
            }
        }
        configs.forEach((name, config) -> servers.put(name, new McpServer(name, config)));
    }

    public void startAll() {
        startAll(null);
    }

    public void startAll(PrintStream progressOut) {
        startAll(progressOut, null);
    }

    /**
     * Start all configured servers.
     *
     * <p>When {@code maxWait} is {@code null}, this method preserves the historical
     * blocking behavior and waits until every server reaches READY/ERROR. When a
     * bounded wait is supplied, unfinished servers continue starting on daemon
     * threads so the CLI can render the first prompt instead of being held hostage
     * by a slow stdio/http server.
     */
    public void startAll(PrintStream progressOut, Duration maxWait) {
        List<McpServer> targets = servers.values().stream()
                .filter(server -> !server.config().isDisabled())
                .toList();
        if (targets.isEmpty()) {
            return;
        }
        // 用专属 daemon executor，避免 npx/uvx 冷启动期间占满 ForkJoinPool.commonPool 影响其他并发任务。
        AtomicInteger threadId = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(
                Math.min(targets.size(), 8),
                r -> {
                    Thread t = new Thread(r, "paicli-mcp-startup-" + threadId.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
        Thread progressPrinter = startProgressPrinter(targets, progressOut, STARTUP_PROGRESS_INTERVAL);
        try {
            List<CompletableFuture<Void>> futures = targets.stream()
                    .map(server -> CompletableFuture.runAsync(() -> start(server), executor))
                    .toList();
            CompletableFuture<Void> all = CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
            if (maxWait == null || maxWait.isZero() || maxWait.isNegative()) {
                all.join();
            } else {
                try {
                    all.get(Math.max(1, maxWait.toMillis()), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    printStartupTimeout(targets, progressOut, maxWait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    printStartupTimeout(targets, progressOut, maxWait);
                } catch (Exception e) {
                    all.join();
                }
            }
        } finally {
            if (progressPrinter != null) {
                progressPrinter.interrupt();
            }
            executor.shutdown();
        }
    }

    private void printStartupTimeout(List<McpServer> targets, PrintStream out, Duration maxWait) {
        if (out == null) {
            return;
        }
        List<McpServer> stillStarting = targets.stream()
                .filter(server -> server.status() == McpServerStatus.STARTING)
                .sorted(Comparator.comparing(McpServer::name))
                .toList();
        if (stillStarting.isEmpty()) {
            return;
        }
        String names = stillStarting.stream()
                .map(McpServer::name)
                .reduce((a, b) -> a + ", " + b)
                .orElse("");
        long displaySeconds = Math.max(1, (long) Math.ceil(maxWait.toMillis() / 1000.0));
        out.printf("⚠️ MCP 启动超过 %ds，先进入 CLI；后台继续启动: %s%n",
                displaySeconds, names);
        out.println("   可用 /mcp 查看最新状态，或 /mcp logs <name> 查看日志。");
        out.flush();
    }

    private Thread startProgressPrinter(List<McpServer> targets, PrintStream out, Duration interval) {
        if (out == null || targets.isEmpty()) {
            return null;
        }
        Map<String, Instant> startedAt = new ConcurrentHashMap<>();
        targets.forEach(server -> startedAt.put(server.name(), Instant.now()));
        Thread thread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    TimeUnit.MILLISECONDS.sleep(interval.toMillis());
                    List<McpServer> starting = targets.stream()
                            .filter(server -> server.status() == McpServerStatus.STARTING)
                            .sorted(Comparator.comparing(McpServer::name))
                            .toList();
                    if (starting.isEmpty()) {
                        continue;
                    }
                    for (McpServer server : starting) {
                        long waited = Duration.between(startedAt.get(server.name()), Instant.now()).toSeconds();
                        out.printf("   ⏳ %-16s %-6s 启动中...（已等待 %ds）%n",
                                server.name(), server.transportName(), waited);
                    }
                    out.flush();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "paicli-mcp-startup-progress");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    public String restart(String name) {
        McpServer server = servers.get(name);
        if (server == null) {
            return "未找到 MCP server: " + name;
        }
        long generation;
        synchronized (server) {
            if (closed || servers.get(name) != server) return "MCP server 已停用: " + name;
            resetConnection(server);
            server.recoveryAttempts = 0;
            server.config().setDisabled(false);
            generation = server.generation;
        }
        start(server, generation);
        return server.status() == McpServerStatus.READY
                ? "✅ MCP server 已重启: " + name
                : "❌ MCP server 重启失败: " + name + " - " + server.errorMessage();
    }

    public String restartWithArgs(String name, List<String> args) {
        McpServer server = servers.get(name);
        if (server == null) {
            return "未找到 MCP server: " + name;
        }
        synchronized (server) {
            server.config().setArgs(args);
        }
        return restart(name);
    }

    public McpServer server(String name) {
        return servers.get(name);
    }

    public synchronized String disable(String name) {
        McpServer server = servers.get(name);
        if (server == null) {
            return "未找到 MCP server: " + name;
        }
        synchronized (server) {
            server.config().setDisabled(true);
            stop(server);
        }
        return "⏸️ MCP server 已禁用: " + name;
    }

    public String enable(String name) {
        McpServer server = servers.get(name);
        if (server == null) {
            return "未找到 MCP server: " + name;
        }
        restart(name);
        return server.status() == McpServerStatus.READY
                ? "▶️ MCP server 已启用: " + name
                : "❌ MCP server 启用失败: " + name + " - " + server.errorMessage();
    }

    public String login(String name, java.util.function.Consumer<java.net.URI> showUrl) {
        McpServer server = servers.get(name);
        if (server == null) return "未找到 MCP server: " + name;
        McpOAuthSession session;
        long generation;
        synchronized (server) {
            if (closed || servers.get(name) != server || server.config().isDisabled()) return "MCP server 已停用: " + name;
            if (!server.config().isHttp() || server.config().getOauth() == null) return "未配置 HTTP OAuth: " + name;
            try {
                configLoader.prepare(server.config());
                session = new McpOAuthSession(server.config().getUrl(), server.config().getOauth());
            } catch (Exception e) {
                return "OAuth 配置无效: " + name;
            }
            resetConnection(server);
            clearAuthorization(server);
            server.oauth = session;
            generation = server.generation;
            server.status(McpServerStatus.STARTING);
        }
        try {
            session.authorize(showUrl);
        } catch (Exception e) {
            synchronized (server) {
                if (server.generation == generation) {
                    clearAuthorization(server);
                    server.status(McpServerStatus.ERROR);
                    server.errorMessage("OAuth 授权未完成");
                }
            }
            return "OAuth 授权未完成: " + name;
        }
        start(server, generation);
        return server.status() == McpServerStatus.READY ? "OAuth 已连接: " + name : "OAuth 连接未就绪: " + name;
    }

    public String logs(String name) {
        McpServer server = servers.get(name);
        if (server == null) {
            return "未找到 MCP server: " + name;
        }
        List<String> lines = server.logs();
        if (lines.isEmpty()) {
            return "📭 MCP server 暂无 stderr 日志: " + name;
        }
        return String.join(System.lineSeparator(), lines);
    }

    public Collection<McpServer> servers() {
        return servers.values().stream()
                .sorted(java.util.Comparator.comparing(McpServer::name))
                .toList();
    }

    public String formatStatus() {
        StringBuilder sb = new StringBuilder("🔌 MCP Servers\n");
        if (servers.isEmpty()) {
            sb.append("  未配置 MCP server。配置文件: ~/.paicli/mcp.json 或 .paicli/mcp.json");
            return sb.toString();
        }
        for (McpServer server : servers()) {
            String status = switch (server.status()) {
                case READY -> "● ready";
                case STARTING -> "… starting";
                case RECOVERING -> "… retry " + server.recoveryAttempts + "/" + MAX_RECOVERY_ATTEMPTS;
                case DISABLED -> "○ disabled";
                case ERROR -> "✗ error";
            };
            String tools = server.status() == McpServerStatus.READY
                    ? server.tools().size() + (server.tools().size() == 1 ? " tool" : " tools")
                    : "—";
            String uptime = server.status() == McpServerStatus.READY ? "uptime " + formatDuration(server.uptime()) : "";
            String pid = server.processId() == null ? "" : "pid " + server.processId();
            String error = server.status() == McpServerStatus.ERROR && server.errorMessage() != null
                    ? server.errorMessage()
                    : "";
            sb.append(String.format("  %-14s %-11s %-6s %-9s %-10s %s %s%n",
                    server.name(), status, server.transportName(), tools, uptime, pid, error));
        }
        return sb.toString().trim();
    }

    public String startupSummary() {
        if (servers.isEmpty()) {
            return "🔌 MCP server：未配置（可创建 ~/.paicli/mcp.json 或 .paicli/mcp.json）";
        }
        long ready = servers.values().stream().filter(s -> s.status() == McpServerStatus.READY).count();
        int tools = servers.values().stream().mapToInt(s -> s.tools().size()).sum();
        StringBuilder sb = new StringBuilder("🔌 启动 MCP server（" + servers.size() + " 个）...\n");
        for (McpServer server : servers()) {
            if (server.status() == McpServerStatus.READY) {
                sb.append(String.format("   ✓ %-14s %-6s %3d 工具%n",
                        server.name(), server.transportName(), server.tools().size()));
            } else if (server.status() == McpServerStatus.DISABLED) {
                sb.append(String.format("   ○ %-14s %-6s disabled%n", server.name(), server.transportName()));
            } else if (server.status() == McpServerStatus.RECOVERING) {
                sb.append(String.format("   … %-14s %-6s recovering (%d/%d)%n", server.name(),
                        server.transportName(), server.recoveryAttempts, MAX_RECOVERY_ATTEMPTS));
            } else if (server.status() == McpServerStatus.STARTING) {
                sb.append(String.format("   … %-14s %-6s starting%n", server.name(), server.transportName()));
            } else {
                sb.append(String.format("   ✗ %-14s %-6s 启动失败: %s%n",
                        server.name(), server.transportName(), server.errorMessage()));
            }
        }
        sb.append("   ").append(ready).append("/").append(servers.size())
                .append(" 就绪，共 ").append(tools).append(" 个 MCP 工具");
        return sb.toString();
    }

    public List<McpResourceDescriptor> resourceCandidates() {
        return resourceCache.all();
    }

    public String resourceIndexForPrompt() {
        List<McpResourceDescriptor> resources = resourceCache.all().stream()
                .sorted(Comparator.comparing(McpResourceDescriptor::serverName)
                        .thenComparing(McpResourceDescriptor::uri))
                .limit(200)
                .toList();
        if (resources.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("## MCP Resources 索引（仅 URI / 描述，不含正文）\n\n");
        sb.append("长上下文模式下可参考以下资源索引判断是否需要读取 resource；需要正文时再调用对应 MCP resource 工具或使用用户显式 @-mention。\n\n");
        for (McpResourceDescriptor resource : resources) {
            sb.append("- @").append(resource.serverName()).append(':').append(resource.uri());
            String displayName = resource.displayName();
            if (!displayName.equals(resource.uri())) {
                sb.append(" — ").append(displayName);
            }
            if (resource.description() != null && !resource.description().isBlank()) {
                sb.append("：").append(resource.description());
            }
            if (resource.mimeType() != null && !resource.mimeType().isBlank()) {
                sb.append(" [").append(resource.mimeType()).append(']');
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    public String resources(String serverName) {
        McpServer server = servers.get(serverName);
        if (server == null) {
            return "未找到 MCP server: " + serverName;
        }
        McpClient client = server.client();
        if (client == null || server.status() != McpServerStatus.READY) {
            return "MCP server 未就绪: " + serverName + " (" + server.status() + ")";
        }
        try {
            List<McpResourceDescriptor> resources = refreshResources(server, client);
            return McpClient.formatResources(resources);
        } catch (Exception e) {
            return "读取 MCP resources 失败: " + e.getMessage();
        }
    }

    public String prompts(String serverName) {
        McpServer server = servers.get(serverName);
        if (server == null) {
            return "未找到 MCP server: " + serverName;
        }
        McpClient client = server.client();
        if (client == null || server.status() != McpServerStatus.READY) {
            return "MCP server 未就绪: " + serverName + " (" + server.status() + ")";
        }
        try {
            List<String> prompts = client.listPrompts();
            if (prompts.isEmpty()) {
                return "📭 该 MCP server 暂无 prompts: " + serverName;
            }
            StringBuilder sb = new StringBuilder("🧩 MCP prompts - ").append(serverName).append('\n');
            for (String prompt : prompts) {
                sb.append("- ").append(prompt).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "读取 MCP prompts 失败: " + e.getMessage();
        }
    }

    public ResourceReadResult readResourceForMention(String serverName, String uri) throws IOException {
        McpServer server = servers.get(serverName);
        if (server == null) {
            throw new IOException("未找到 MCP server: " + serverName);
        }
        McpClient client = server.client();
        if (client == null || server.status() != McpServerStatus.READY) {
            throw new IOException("MCP server 未就绪: " + serverName + " (" + server.status() + ")");
        }
        long start = System.nanoTime();
        String toolName = McpToolDescriptor.namespaced(serverName, McpResourceTool.READ_RESOURCE);
        String args = "{\"uri\":\"" + uri.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        try {
            if (resourceCache.isServerStale(serverName)) {
                refreshResources(server, client);
            }
            List<McpResourceContent> contents = client.readResource(uri);
            synchronized (server) {
                if (server.client() != client) throw new IOException("MCP session changed");
                resourceCache.markResourceFresh(serverName, uri);
            }
            toolRegistry.getAuditLog().record(AuditLog.AuditEntry.allowByMention(
                    toolName, args, elapsedMillis(start)));
            return ResourceReadResult.from(contents);
        } catch (Exception e) {
            toolRegistry.getAuditLog().record(AuditLog.AuditEntry.error(
                    toolName, args, e.getMessage(), elapsedMillis(start)));
            if (e instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException(e.getMessage(), e);
        }
    }

    private void start(McpServer server) {
        long generation;
        synchronized (server) {
            generation = server.generation;
            if (server.client() != null || server.recoveryTask != null) return;
        }
        start(server, generation);
    }

    private void start(McpServer server, long generation) {
        McpClient client;
        McpTransport transport;
        try {
            synchronized (server) {
                if (closed || servers.get(server.name()) != server || server.generation != generation
                        || server.config().isDisabled() || server.client() != null) return;
                server.status(McpServerStatus.STARTING);
                server.errorMessage(null);
                configLoader.prepare(server.config());
                transport = createTransport(server);
                McpSampling handler = server.config().isStdio() && server.config().isSampling() ? sampling : null;
                client = new McpClient(server.name(), transport, handler);
                server.client(client); // disable/close can cancel an in-flight handshake.
            }
            client.initialize();
            // Notifications received during discovery wait on this session, never on its reader thread.
            synchronized (client) {
                synchronized (server) {
                    if (closed || server.client() != client) return;
                    registerNotificationHandlers(server, client);
                }
                Discovery discovery = discover(server, client);
                synchronized (server) {
                    if (closed || server.client() != client) return;
                    publish(server, client, discovery);
                    server.markStarted();
                    server.status(McpServerStatus.READY);
                    transport.onDisconnect(() -> disconnected(server, generation));
                }
            }
        } catch (Exception e) {
            synchronized (server) {
                if (server.generation == generation) {
                    failed(server, e.getMessage(), e instanceof IOException);
                }
            }
        }
    }

    private void disconnected(McpServer server, long generation) {
        synchronized (server) {
            if (!closed && server.generation == generation) failed(server, "MCP stdio 连接中断", true);
        }
    }

    /** Only establish a fresh session; callers keep their original client's outcome. */
    private void failed(McpServer server, String reason, boolean retryable) {
        resetConnection(server);
        server.errorMessage(reason);
        server.status(McpServerStatus.ERROR);
        if (closed || !retryable || server.config().isDisabled() || !server.config().isStdio()
                || !server.config().isAutoRestart() || server.recoveryAttempts >= MAX_RECOVERY_ATTEMPTS) return;
        int attempt = ++server.recoveryAttempts;
        long generation = server.generation;
        server.status(McpServerStatus.RECOVERING);
        server.recoveryTask = maintenance.schedule(() -> start(server, generation),
                1L << (attempt - 1), TimeUnit.SECONDS);
    }

    private void resetConnection(McpServer server) {
        server.generation++;
        if (server.recoveryTask != null) {
            server.recoveryTask.cancel(false);
            server.recoveryTask = null;
        }
        if (server.notifications != null) {
            server.notifications.close();
            server.notifications = null;
        }
        unregisterTools(server);
        resourceCache.removeServer(server.name());
        server.close();
    }

    private static void clearAuthorization(McpServer server) {
        if (server.oauth != null) {
            server.oauth.close();
            server.oauth = null;
        }
    }

    private void stop(McpServer server) {
        synchronized (server) {
            resetConnection(server);
            clearAuthorization(server);
            server.status(McpServerStatus.DISABLED);
            server.errorMessage(null);
        }
    }

    private record Discovery(List<McpToolDescriptor> tools, List<McpResourceDescriptor> resources) {}

    private Discovery discover(McpServer server, McpClient client) throws IOException {
        List<McpToolDescriptor> tools = new ArrayList<>(client.listTools());
        List<McpResourceDescriptor> resources = List.of();
        if (client.supportsResources()) {
            resources = client.listResources();
            tools.addAll(McpResourceTool.descriptors(server.name()));
        }
        validateNoDuplicateTools(server.name(), tools);
        return new Discovery(tools, resources);
    }

    private void publish(McpServer server, McpClient client, Discovery discovery) {
        replaceTools(server, client, discovery.tools());
        server.tools(discovery.tools());
        resourceCache.put(server.name(), discovery.resources());
    }

    private void replaceTools(McpServer server, McpClient client, List<McpToolDescriptor> tools) {
        toolRegistry.replaceMcpToolOutputsForServer(server.name(), tools,
                descriptor -> isResourceVirtualTool(descriptor)
                        ? args -> ToolOutput.text(McpResourceTool.invoker(client, descriptor).apply(args))
                        : args -> invokeMcpToolOutput(client, descriptor, args));
    }

    private boolean isResourceVirtualTool(McpToolDescriptor descriptor) {
        return McpResourceTool.LIST_RESOURCES.equals(descriptor.name())
                || McpResourceTool.READ_RESOURCE.equals(descriptor.name());
    }

    private void registerNotificationHandlers(McpServer server, McpClient client) {
        NotificationRouter router = new NotificationRouter();
        router.on("notifications/tools/list_changed", ignored -> {
            synchronized (client) {
                try {
                    Discovery discovery = discover(server, client);
                    synchronized (server) {
                        if (server.client() == client) publish(server, client, discovery);
                    }
                } catch (Exception e) {
                    synchronized (server) {
                        if (server.client() == client) server.errorMessage("tools/list_changed 处理失败: " + e.getMessage());
                    }
                }
            }
        });
        router.on("notifications/resources/list_changed", ignored -> {
            synchronized (client) {
                synchronized (server) {
                    if (server.client() == client) resourceCache.invalidateServer(server.name());
                }
            }
        });
        router.on("notifications/resources/updated", params -> {
            synchronized (client) {
                synchronized (server) {
                    String uri = params.path("uri").asText("");
                    if (!uri.isBlank() && server.client() == client) resourceCache.invalidateResource(server.name(), uri);
                }
            }
        });
        server.notifications = router;
        client.onNotification(router);
    }

    private List<McpResourceDescriptor> refreshResources(McpServer server, McpClient client) throws IOException {
        synchronized (client) {
            List<McpResourceDescriptor> resources = client.listResources();
            resources = resources.stream()
                    .sorted(Comparator.comparing(McpResourceDescriptor::uri))
                    .toList();
            synchronized (server) {
                if (server.client() != client) throw new IOException("MCP session changed");
                resourceCache.put(server.name(), resources);
            }
            return resources;
        }
    }

    /**
     * MCP 工具执行入口：把 LLM 给的 JSON 参数透传给 server 的 tools/call，并把异常转成 LLM 可读字符串。
     * 提取成独立方法是为了让 server 维度的错误信息（serverName/toolName）在堆栈和日志里清晰可见。
     */
    private static ToolOutput invokeMcpToolOutput(McpClient client, McpToolDescriptor descriptor, String argumentsJson) {
        try {
            return client.callToolOutput(descriptor.name(), argumentsJson);
        } catch (Exception e) {
            return ToolOutput.text("MCP 工具调用失败 (" + descriptor.serverName() + "/" + descriptor.name() + "): "
                    + e.getMessage());
        }
    }

    private McpTransport createTransport(McpServer server) throws IOException {
        McpServerConfig config = server.config();
        if (config.isHttp()) {
            if (config.getOauth() != null) {
                if (server.oauth == null) server.oauth = new McpOAuthSession(config.getUrl(), config.getOauth());
                return new StreamableHttpTransport(config.getUrl(), config.getHeaders(), server.oauth);
            }
            return new StreamableHttpTransport(config.getUrl(), config.getHeaders());
        }
        return new StdioTransport(config.getCommand(), config.getArgs(), config.getEnv(), projectDir);
    }

    private void validateNoDuplicateTools(String serverName, List<McpToolDescriptor> tools) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (McpToolDescriptor tool : tools) {
            counts.merge(tool.name(), 1, Integer::sum);
        }
        List<String> duplicates = new ArrayList<>();
        counts.forEach((name, count) -> {
            if (count > 1) duplicates.add(name);
        });
        if (!duplicates.isEmpty()) {
            throw new IllegalArgumentException("MCP server " + serverName + " 返回重复工具名: " + duplicates);
        }
    }

    private void unregisterTools(McpServer server) {
        for (McpToolDescriptor tool : server.tools()) {
            toolRegistry.unregisterMcpTool(tool.namespacedName());
        }
        server.tools(List.of());
    }

    private static long elapsedMillis(long startedAtNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
    }

    public record ResourceReadResult(String content, String mimeType) {
        static ResourceReadResult from(List<McpResourceContent> contents) {
            if (contents == null || contents.isEmpty()) {
                return new ResourceReadResult("", "text/plain");
            }
            StringBuilder text = new StringBuilder();
            String firstMimeType = null;
            for (McpResourceContent content : contents) {
                if (firstMimeType == null || firstMimeType.isBlank()) {
                    firstMimeType = content.mimeType();
                }
                if (content.isText()) {
                    text.append(content.text());
                } else {
                    text.append("[binary resource blob omitted, base64 length=")
                            .append(content.blob() == null ? 0 : content.blob().length())
                            .append(']');
                }
                text.append(System.lineSeparator());
            }
            return new ResourceReadResult(text.toString().trim(), firstMimeType);
        }
    }

    private static String formatDuration(Duration duration) {
        long seconds = duration.toSeconds();
        if (seconds < 60) return seconds + "s";
        long minutes = seconds / 60;
        if (minutes < 60) return minutes + "m";
        return (minutes / 60) + "h";
    }

    @Override
    public synchronized void close() {
        closed = true;
        servers.values().forEach(this::stop);
        maintenance.shutdownNow();
    }
}
