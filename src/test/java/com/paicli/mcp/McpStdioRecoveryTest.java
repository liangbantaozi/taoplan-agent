package com.paicli.mcp;

import com.paicli.mcp.config.McpConfigLoader;
import com.paicli.mcp.config.McpServerConfig;
import com.paicli.mcp.sampling.McpSampling;
import com.paicli.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class McpStdioRecoveryTest {
    @TempDir Path dir;
    final ToolRegistry tools = new ToolRegistry();
    McpServerManager manager;
    McpServer server;

    @AfterEach void close() {
        if (manager != null) manager.close();
    }

    @Test void dropsPendingWithoutReplayAndPublishesNewSession() throws Exception {
        configure(true, "serve");
        manager.startAll();
        assertEquals(McpServerStatus.READY, server.status(), server.errorMessage());
        assertTrue(manager.resourceIndexForPrompt().contains("demo://1"));
        CompletableFuture<String> call = CompletableFuture.supplyAsync(() -> tools.executeTool("mcp__demo__echo", "{}"));
        assertFalse(call.get(4, TimeUnit.SECONDS).contains("answered"));
        await(() -> server.status() == McpServerStatus.RECOVERING, 2);
        assertTrue(manager.resourceCandidates().isEmpty());
        assertFalse(tools.hasTool("mcp__demo__echo"));
        await(() -> server.status() == McpServerStatus.READY, 7);
        assertTrue(manager.resourceIndexForPrompt().contains("demo://2"));
        assertFalse(manager.resourceIndexForPrompt().contains("demo://1"));
        assertEquals(1, countLines("calls"));
        assertTrue(tools.executeTool("mcp__demo__echo", "{}").contains("answered"));
        assertEquals(2, countLines("calls"));
    }

    @Test void defaultLeavesDisconnectedServerInError() throws Exception {
        configure(false, "serve");
        manager.startAll();
        tools.executeTool("mcp__demo__echo", "{}");
        await(() -> server.status() == McpServerStatus.ERROR, 3);
        assertTrue(manager.resourceCandidates().isEmpty());
        assertFalse(tools.hasTool("mcp__demo__echo"));
        assertEquals(1, countLines("starts"));
    }

    @Test void recoveryExhaustionStopsAfterThreeAttempts() throws Exception {
        configure(true, "exit-on-init");
        manager.startAll();
        await(() -> server.status() == McpServerStatus.ERROR && server.recoveryAttempts == 3, 20);
        assertEquals(4, countLines("starts"));
        assertNull(server.client());
        assertFalse(tools.hasTool("mcp__demo__echo"));
    }

    @Test void disablingCancelsScheduledRecovery() throws Exception {
        configure(true, "serve");
        manager.startAll();
        tools.executeTool("mcp__demo__echo", "{}");
        await(() -> server.status() == McpServerStatus.RECOVERING, 3);
        manager.disable("demo");
        TimeUnit.MILLISECONDS.sleep(1300);
        assertEquals(McpServerStatus.DISABLED, server.status());
        assertEquals(1, countLines("starts"));
        assertTrue(manager.resourceCandidates().isEmpty());
    }

    @Test void closingCancelsRecoveryHandshake() throws Exception {
        configure(true, "stall-on-recovery");
        manager.startAll();
        tools.executeTool("mcp__demo__echo", "{}");
        await(() -> Files.exists(dir.resolve("stalled")), 7);
        long pid = server.processId();
        manager.close();
        await(() -> ProcessHandle.of(pid).map(p -> !p.isAlive()).orElse(true), 4);
        assertNull(server.client());
        assertEquals(McpServerStatus.DISABLED, server.status());
        assertTrue(manager.resourceCandidates().isEmpty());
        assertFalse(tools.hasTool("mcp__demo__echo"));
    }

    @Test void disableCancelsInitialHandshakeAndPreventsLateReady() throws Exception {
        configure(true, "stall-on-init");
        var startup = CompletableFuture.runAsync(() -> manager.startAll());
        await(() -> Files.exists(dir.resolve("stalled")), 6);
        long pid = server.processId();
        manager.disable("demo");
        startup.get(4, TimeUnit.SECONDS);
        assertEquals(McpServerStatus.DISABLED, server.status());
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        assertNull(server.client());
        assertTrue(manager.resourceCandidates().isEmpty());
        assertFalse(tools.hasTool("mcp__demo__echo"));
    }

    @Test void listChangedDuringDiscoveryInvalidatesPublishedResourceIndex() throws Exception {
        configure(false, "invalidate-during-discovery");
        manager.startAll();
        assertEquals(McpServerStatus.READY, server.status());
        await(() -> manager.resourceCandidates().isEmpty(), 4);
    }

    @Test void samplingSwitchRenegotiatesReadyAndPreservesRetryBudget() throws Exception {
        configure(true, "serve");
        server.config().setSampling(true);
        manager.startAll();
        tools.executeTool("mcp__demo__echo", "{}");
        await(() -> server.status() == McpServerStatus.READY && server.recoveryAttempts == 1, 7);
        McpSampling sampling = availableSampling();
        manager.setSampling(sampling);
        manager.clearSampling(availableSampling());
        manager.setSampling(sampling);
        manager.clearSampling(sampling);
        assertEquals(McpServerStatus.READY, server.status(), server.errorMessage());
        assertEquals(List.of("false", "false", "true", "false"), Files.readAllLines(dir.resolve("sampling")));
        assertEquals(1, server.recoveryAttempts);
        assertEquals(1, countLines("calls"));
        manager.disable("demo");
        manager.setSampling(sampling);
        assertEquals(4, countLines("starts"));
        assertEquals(McpServerStatus.DISABLED, server.status());
    }

    @Test void samplingSwitchReplacesPendingInitializeAndDoesNotReviveError() throws Exception {
        configure(false, "stall-first-init");
        server.config().setSampling(true);
        var startup = CompletableFuture.runAsync(() -> manager.startAll());
        await(() -> Files.exists(dir.resolve("stalled")), 6);
        long oldPid = server.processId();
        McpSampling sampling = availableSampling();
        manager.setSampling(sampling);
        startup.get(4, TimeUnit.SECONDS);
        assertEquals(McpServerStatus.READY, server.status(), server.errorMessage());
        assertFalse(ProcessHandle.of(oldPid).map(ProcessHandle::isAlive).orElse(false));
        assertEquals(List.of("false", "true"), Files.readAllLines(dir.resolve("sampling")));
        server.config().setArgs(List.of("-version"));
        manager.restart("demo");
        assertEquals(McpServerStatus.ERROR, server.status());
        long generation = server.generation;
        manager.clearSampling(sampling);
        assertEquals(generation, server.generation);
        assertEquals(McpServerStatus.ERROR, server.status());
    }

    private static McpSampling availableSampling() {
        McpSampling sampling = mock(McpSampling.class);
        when(sampling.available("demo")).thenReturn(true);
        return sampling;
    }

    private void configure(boolean restart, String mode) throws Exception {
        McpServerConfig config = new McpServerConfig();
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        config.setCommand(Path.of(System.getProperty("java.home"), "bin", java).toString());
        Path classes = Path.of(WireServer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        config.setArgs(List.of("-XX:-UsePerfData", "-cp", classes.toString(), WireServer.class.getName(), mode));
        config.setAutoRestart(restart);
        manager = new McpServerManager(tools, dir, new McpConfigLoader(dir) {
            @Override public Map<String, McpServerConfig> load() { return Map.of("demo", config); }
        });
        manager.loadConfiguredServers();
        server = manager.server("demo");
    }

    private int countLines(String file) throws Exception {
        return Files.readAllLines(dir.resolve(file)).size();
    }

    private static void await(BooleanSupplier condition, int seconds) throws InterruptedException {
        long start = System.nanoTime();
        while (!condition.getAsBoolean() && System.nanoTime() - start < Duration.ofSeconds(seconds).toNanos()) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "timed out waiting for lifecycle transition");
    }

    /** Separate Java process with stdin/stdout JSON-RPC and local counters observable by the test. */
    public static final class WireServer {
        public static void main(String[] args) throws Exception {
            Path starts = Path.of("starts");
            Files.writeString(starts, "start\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            int generation = Files.readAllLines(starts).size();
            var ids = Pattern.compile("\\\"id\\\"\\s*:\\s*(\\d+)");
            var reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null;) {
                var match = ids.matcher(line);
                if (!match.find()) continue;
                String result;
                if (line.contains("\"initialize\"")) {
                    Files.writeString(Path.of("sampling"), line.contains("\"sampling\"") + "\n",
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    if (args[0].equals("exit-on-init")) return;
                    if (args[0].equals("stall-on-init") || (args[0].equals("stall-first-init") && generation == 1)
                            || (args[0].equals("stall-on-recovery") && generation > 1)) {
                        Files.writeString(Path.of("stalled"), "true");
                        while (reader.readLine() != null) { /* wait for EOF */ }
                        return;
                    }
                    result = "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{\"resources\":{}}}";
                } else if (line.contains("\"tools/list\"")) {
                    result = "{\"tools\":[{\"name\":\"echo\",\"inputSchema\":{\"type\":\"object\"}}]}";
                } else if (line.contains("\"resources/list\"")) {
                    if (args[0].equals("invalidate-during-discovery")) {
                        System.out.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/resources/list_changed\"}");
                    }
                    result = "{\"resources\":[{\"uri\":\"demo://" + generation + "\",\"name\":\"demo\"}]}";
                } else if (line.contains("\"tools/call\"")) {
                    Files.writeString(Path.of("calls"), "call\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    if (generation == 1) return;
                    result = "{\"content\":[{\"type\":\"text\",\"text\":\"answered\"}]}";
                } else {
                    continue;
                }
                System.out.println("{\"jsonrpc\":\"2.0\",\"id\":" + match.group(1) + ",\"result\":" + result + "}");
                System.out.flush();
            }
        }
    }
}
