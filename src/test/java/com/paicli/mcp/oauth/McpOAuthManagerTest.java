package com.paicli.mcp.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.mcp.McpServerManager;
import com.paicli.mcp.McpServerStatus;
import com.paicli.mcp.config.McpConfigLoader;
import com.paicli.tool.ToolRegistry;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class McpOAuthManagerTest {
    private final MockWebServer remote = new MockWebServer();
    private final ToolRegistry registry = new ToolRegistry();
    private McpServerManager manager;

    @BeforeEach void start(@TempDir Path project) throws Exception {
        remote.start(InetAddress.getByName("127.0.0.1"), 0);
        Path config = project.resolve(".paicli/mcp.json");
        Files.createDirectories(config.getParent());
        new ObjectMapper().writeValue(config.toFile(), Map.of("mcpServers", Map.of(
                "step_search", Map.of("disabled", true),
                "calendar", Map.of("url", "http://127.0.0.1:" + remote.getPort() + "/mcp",
                        "oauth", Map.of("clientId", "test-cli")))));
        manager = new McpServerManager(registry, project, new McpConfigLoader(project.resolve("user.json"), config, project));
        manager.loadConfiguredServers();
        manager.startAll();
        assertEquals(McpServerStatus.ERROR, manager.server("calendar").status());
        assertTrue(manager.formatStatus().contains("OAuth login required"));
        assertEquals(0, remote.getRequestCount());
        assertFalse(registry.hasTool("mcp__calendar__view"));
    }

    @AfterEach void stop() throws IOException {
        if (manager != null) manager.close();
        remote.shutdown();
    }

    private void authorize(URI link) {
        HttpUrl auth = HttpUrl.get(link);
        HttpUrl callback = HttpUrl.get(auth.queryParameter("redirect_uri")).newBuilder()
                .addQueryParameter("state", auth.queryParameter("state")).addQueryParameter("code", "fixture-code").build();
        OkHttpClient browser = new OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build();
        try (Response result = browser.newCall(new Request.Builder().url(callback).build()).execute()) {
            assertEquals(200, result.code());
        } catch (IOException e) { throw new AssertionError(e); }
    }

    private void enqueueGrant() {
        remote.enqueue(new MockResponse().setResponseCode(404));
        remote.enqueue(new MockResponse().setBody("{\"access_token\":\"oauth-fixture\",\"token_type\":\"bearer\"}"));
    }

    @Test void loginFromProjectConfigRegistersToolAndDisablingRemovesGrant() throws Exception {
        enqueueGrant();
        remote.enqueue(new MockResponse().setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"capabilities\":{}}}")
                .setHeader("Mcp-Session-Id", "session"));
        remote.enqueue(new MockResponse().setResponseCode(202));
        remote.enqueue(new MockResponse().setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"view\"}]}}"));
        manager.login("calendar", this::authorize);
        assertEquals(McpServerStatus.READY, manager.server("calendar").status(), manager.formatStatus());
        assertTrue(registry.hasTool("mcp__calendar__view"));
        remote.enqueue(new MockResponse().setBody("""
                {"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"calendar fixture"}]}}
                """));
        assertTrue(registry.executeTool("mcp__calendar__view", "{}").contains("calendar fixture"));
        remote.enqueue(new MockResponse().setResponseCode(204));
        manager.disable("calendar");
        assertEquals(McpServerStatus.DISABLED, manager.server("calendar").status());
        assertFalse(registry.hasTool("mcp__calendar__view"));
        manager.login("calendar", uri -> fail("disabled server prompted for login"));
        manager.enable("calendar");
        assertEquals(McpServerStatus.ERROR, manager.server("calendar").status());
        assertEquals(7, remote.getRequestCount());
        for (int i = 0; i < 7; i++) {
            var request = remote.takeRequest(2, TimeUnit.SECONDS);
            assertNotNull(request);
            if (i < 2) assertNull(request.getHeader("Authorization"));
            else assertEquals("Bearer oauth-fixture", request.getHeader("Authorization"));
            if (i == 5) {
                var call = new ObjectMapper().readTree(request.getBody().readUtf8());
                assertEquals("tools/call", call.path("method").textValue());
                assertEquals("view", call.path("params").path("name").textValue());
            }
            if (i == 6) assertEquals("DELETE", request.getMethod());
        }
    }

    @Test void reflectedCredentialAndParseErrorsCannotEnterManagerStatus() {
        for (String body : new String[]{
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32603,\"message\":\"bad oauth-fixture\"}}",
                "oauth-fixture malformed"
        }) {
            enqueueGrant();
            remote.enqueue(new MockResponse().setBody(body));
            manager.login("calendar", this::authorize);
            assertEquals(McpServerStatus.ERROR, manager.server("calendar").status());
            assertFalse(manager.formatStatus().contains("oauth-fixture"));
            assertFalse(manager.startupSummary().contains("oauth-fixture"));
            assertFalse(manager.logs("calendar").contains("oauth-fixture"));
        }
    }
}
