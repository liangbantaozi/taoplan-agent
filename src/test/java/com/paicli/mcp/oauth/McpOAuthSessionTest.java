package com.paicli.mcp.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.mcp.transport.StreamableHttpTransport;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class McpOAuthSessionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final MockWebServer server = new MockWebServer();
    private final OkHttpClient browser = new OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build();
    private String issuer;
    private String resource;
    private McpOAuthConfig config;
    private McpOAuthSession oauth;

    @BeforeEach void start() throws IOException {
        server.start(InetAddress.getByName("127.0.0.1"), 0);
        issuer = "http://127.0.0.1:" + server.getPort();
        resource = issuer + "/v1/mcp";
        config = new McpOAuthConfig();
        config.setClientId("public-cli");
        config.setScope("tools:read");
        oauth = new McpOAuthSession(resource, config);
    }

    @AfterEach void stop() throws IOException { oauth.close(); server.shutdown(); }

    private int visit(HttpUrl url) {
        try (Response response = browser.newCall(new Request.Builder().url(url).build()).execute()) {
            return response.code();
        } catch (IOException e) { throw new AssertionError(e); }
    }

    private void metadata(String tokenUrl) throws Exception {
        server.enqueue(new MockResponse().setBody(JSON.writeValueAsString(Map.of(
                "issuer", issuer, "authorization_endpoint", issuer + "/authz", "token_endpoint", tokenUrl))));
    }

    private static MockResponse grant() {
        return new MockResponse().setBody("{\"access_token\":\"fixture.only\",\"token_type\":\"Bearer\",\"expires_in\":60}");
    }

    private RecordedRequest next() throws InterruptedException {
        RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(request);
        return request;
    }

    @Test void discoveryPkceCallbackAndAuthenticatedMcpLifecycle() throws Exception {
        metadata(issuer + "/exchange");
        server.enqueue(grant());
        AtomicReference<String> challenge = new AtomicReference<>();
        AtomicReference<String> redirect = new AtomicReference<>();
        oauth.authorize(uri -> {
            HttpUrl auth = HttpUrl.get(uri);
            assertEquals("/authz", auth.encodedPath());
            assertEquals("code", auth.queryParameter("response_type"));
            assertEquals("public-cli", auth.queryParameter("client_id"));
            assertEquals("tools:read", auth.queryParameter("scope"));
            assertEquals("S256", auth.queryParameter("code_challenge_method"));
            challenge.set(auth.queryParameter("code_challenge"));
            redirect.set(auth.queryParameter("redirect_uri"));
            HttpUrl callback = HttpUrl.get(redirect.get());
            assertEquals("127.0.0.1", callback.host());
            assertTrue(callback.port() > 0);
            HttpUrl valid = callback.newBuilder().addQueryParameter("state", auth.queryParameter("state"))
                    .addQueryParameter("code", "sample-code").build();
            assertEquals(400, visit(valid.newBuilder().setQueryParameter("state", "wrong").build()));
            assertEquals(400, visit(valid.newBuilder().addQueryParameter("code", "duplicate").build()));
            assertEquals(400, visit(valid.newBuilder().encodedPath("/callback/trailing").build()));
            assertEquals(200, visit(valid));
        });
        RecordedRequest discovery = next();
        assertEquals("/.well-known/oauth-authorization-server", discovery.getPath());
        assertNotNull(discovery.getHeader("MCP-Protocol-Version"));
        assertNull(discovery.getHeader("Authorization"));
        RecordedRequest exchange = next();
        assertEquals("POST", exchange.getMethod());
        assertEquals("/exchange", exchange.getPath());
        assertNull(exchange.getHeader("Authorization"));
        HttpUrl form = HttpUrl.get(issuer + "/?" + exchange.getBody().readUtf8());
        assertEquals("authorization_code", form.queryParameter("grant_type"));
        assertEquals("public-cli", form.queryParameter("client_id"));
        assertEquals("sample-code", form.queryParameter("code"));
        assertNull(form.queryParameter("client_secret"));
        assertEquals(redirect.get(), form.queryParameter("redirect_uri"));
        String verifier = form.queryParameter("code_verifier");
        assertEquals(challenge.get(), Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII))));

        assertThrows(IOException.class, () -> oauth.authorizationHeader(issuer + "/other"));
        assertThrows(IllegalArgumentException.class,
                () -> new StreamableHttpTransport(resource, Map.of("authorization", "static"), oauth));
        assertThrows(IllegalArgumentException.class,
                () -> new StreamableHttpTransport(resource, Map.of("Host", "other.invalid"), oauth));
        StreamableHttpTransport transport = new StreamableHttpTransport(resource, Map.of("X-Tenant", "sample"), oauth);
        server.enqueue(new MockResponse().setResponseCode(202).setHeader("Mcp-Session-Id", "session-fixture"));
        server.enqueue(new MockResponse().setResponseCode(204));
        transport.send(JSON.createObjectNode());
        transport.close();
        for (String method : new String[]{"POST", "DELETE"}) {
            RecordedRequest request = next();
            assertEquals(method, request.getMethod());
            assertEquals("/v1/mcp", request.getPath());
            assertEquals("Bearer fixture.only", request.getHeader("Authorization"));
            assertEquals("sample", request.getHeader("X-Tenant"));
        }
    }

    @Test void redirectsStayUnfollowedAnd401RevokesGrant() throws Exception {
        try (MockWebServer other = new MockWebServer()) {
            other.start(InetAddress.getByName("127.0.0.1"), 0);
            server.enqueue(new MockResponse().setResponseCode(404));
            server.enqueue(grant());
            oauth.authorize(uri -> {
                HttpUrl auth = HttpUrl.get(uri);
                assertEquals("/authorize", auth.encodedPath());
                assertEquals(200, visit(HttpUrl.get(auth.queryParameter("redirect_uri")).newBuilder()
                        .addQueryParameter("state", auth.queryParameter("state")).addQueryParameter("code", "fixture").build()));
            });
            next();
            assertEquals("/token", next().getPath());
            StreamableHttpTransport transport = new StreamableHttpTransport(resource, Map.of(), oauth);
            server.enqueue(new MockResponse().setResponseCode(307).setHeader("Location", other.url("/other")));
            assertThrows(IOException.class, () -> transport.send(JSON.createObjectNode()));
            assertEquals(0, other.getRequestCount());
            server.enqueue(new MockResponse().setResponseCode(401));
            assertThrows(IOException.class, () -> transport.send(JSON.createObjectNode()));
            assertThrows(IOException.class, () -> transport.send(JSON.createObjectNode()));
            assertEquals(4, server.getRequestCount());
        }
    }

    @Test void deniedCallbackDiscardsCodeAndNeverExchanges() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThrows(IOException.class, () -> oauth.authorize(uri -> {
            HttpUrl auth = HttpUrl.get(uri);
            assertEquals(400, visit(HttpUrl.get(auth.queryParameter("redirect_uri")).newBuilder()
                    .addQueryParameter("state", auth.queryParameter("state")).addQueryParameter("error", "access_denied")
                    .addQueryParameter("code", "unused").build()));
        }));
        assertThrows(IOException.class, () -> oauth.authorizationHeader(resource));
        assertEquals(1, server.getRequestCount());
    }

    @Test void crossOriginMetadataAndRemotePlaintextFailClosed() throws Exception {
        metadata("https://other.invalid/token");
        assertThrows(IOException.class, () -> oauth.authorize(uri -> fail("foreign endpoint")));
        assertEquals(1, server.getRequestCount());
        assertThrows(IllegalArgumentException.class, () -> new McpOAuthSession("http://remote.invalid/mcp", config));
    }

    @Test void closeCancelsPendingLoginAndSubsequentUse() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        CompletableFuture<Void> shown = new CompletableFuture<>();
        CompletableFuture<Void> login = CompletableFuture.runAsync(() -> {
            try { oauth.authorize(uri -> shown.complete(null)); }
            catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });
        shown.get(5, TimeUnit.SECONDS);
        assertThrows(IOException.class, () -> oauth.authorize(uri -> fail("concurrent login")));
        oauth.close();
        assertThrows(ExecutionException.class, () -> login.get(5, TimeUnit.SECONDS));
        assertThrows(IOException.class, () -> oauth.authorizationHeader(resource));
        assertEquals(1, server.getRequestCount());
    }
}
