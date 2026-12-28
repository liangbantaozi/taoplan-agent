package com.paicli.mcp.oauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.mcp.protocol.McpInitializeRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** One server, one in-memory grant. Only an explicit user action starts authorization. */
public final class McpOAuthSession implements AutoCloseable {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_DOCUMENT = 64 * 1024;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(10, TimeUnit.SECONDS).build();
    private final HttpUrl resource;
    private final String clientId;
    private final String scope;
    private final int callbackPort;
    private String accessToken;
    private Instant expiresAt;
    private CompletableFuture<String> active;
    private boolean closed;

    public McpOAuthSession(String resourceUrl, McpOAuthConfig config) {
        resource = endpoint(resourceUrl);
        clientId = config.getClientId();
        scope = config.getScope();
        callbackPort = config.getCallbackPort();
        if (clientId == null || clientId.isBlank() || clientId.length() > 1024
                || callbackPort < 0 || callbackPort > 65535) {
            throw new IllegalArgumentException("Invalid OAuth public client configuration");
        }
    }

    public void authorize(Consumer<URI> showUrl) throws IOException {
        Objects.requireNonNull(showUrl);
        CompletableFuture<String> result = new CompletableFuture<>();
        synchronized (this) {
            if (closed || active != null) throw new IOException("OAuth session closed or login in progress");
            active = result;
        }
        HttpServer listener = null;
        try {
            Endpoints endpoints = discover();
            String verifier = nonce();
            String state = nonce();
            listener = HttpServer.create(new InetSocketAddress("127.0.0.1", callbackPort), 4);
            int port = listener.getAddress().getPort();
            String redirect = "http://127.0.0.1:" + port + "/callback";
            listener.createContext("/callback", exchange -> callback(exchange, port, state, result));
            listener.start();
            HttpUrl.Builder authorization = endpoints.authorization.newBuilder()
                    .addQueryParameter("response_type", "code").addQueryParameter("client_id", clientId)
                    .addQueryParameter("redirect_uri", redirect).addQueryParameter("state", state)
                    .addQueryParameter("code_challenge_method", "S256")
                    .addQueryParameter("code_challenge", challenge(verifier));
            if (scope != null && !scope.isBlank()) authorization.addQueryParameter("scope", scope);
            ensureOpen();
            showUrl.accept(authorization.build().uri());
            String code = result.get(120, TimeUnit.SECONDS);
            ensureOpen();
            FormBody form = new FormBody.Builder().add("grant_type", "authorization_code")
                    .add("client_id", clientId).add("redirect_uri", redirect)
                    .add("code_verifier", verifier).add("code", code).build();
            try (Response response = http.newCall(new Request.Builder().url(endpoints.token).post(form).build()).execute()) {
                if (!response.isSuccessful()) throw new IOException("OAuth token exchange rejected (HTTP " + response.code() + ")");
                storeGrant(readDocument(response));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("OAuth login interrupted");
        } catch (TimeoutException e) {
            throw new IOException("OAuth callback timed out");
        } catch (ExecutionException e) {
            throw new IOException("OAuth login cancelled or denied");
        } finally {
            if (listener != null) listener.stop(0);
            synchronized (this) { active = null; }
        }
    }

    private record Endpoints(HttpUrl authorization, HttpUrl token) { }

    private Endpoints discover() throws IOException {
        HttpUrl issuer = resource.newBuilder().encodedPath("/").query(null).build();
        Request request = new Request.Builder().url(issuer.resolve("/.well-known/oauth-authorization-server"))
                .header("MCP-Protocol-Version", McpInitializeRequest.PROTOCOL_VERSION).build();
        try (Response response = http.newCall(request).execute()) {
            if (response.code() == 404) return new Endpoints(issuer.resolve("/authorize"), issuer.resolve("/token"));
            if (!response.isSuccessful()) throw new IOException("OAuth discovery rejected (HTTP " + response.code() + ")");
            JsonNode document = readDocument(response);
            try {
                HttpUrl declared = endpoint(document.path("issuer").asText());
                HttpUrl authorization = endpoint(document.path("authorization_endpoint").asText());
                HttpUrl token = endpoint(document.path("token_endpoint").asText());
                if (!declared.equals(issuer) || !sameOrigin(issuer, authorization) || !sameOrigin(issuer, token)
                        || authorization.query() != null || token.query() != null) throw new IllegalArgumentException();
                return new Endpoints(authorization, token);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid or cross-origin OAuth metadata");
            }
        }
    }

    private static HttpUrl endpoint(String value) {
        HttpUrl url = value == null ? null : HttpUrl.parse(value);
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty() || url.fragment() != null
                || (!url.isHttps() && !url.host().equals("127.0.0.1") && !url.host().equals("::1"))) {
            throw new IllegalArgumentException("OAuth requires HTTPS or a numeric loopback HTTP endpoint");
        }
        return url;
    }

    private static boolean sameOrigin(HttpUrl first, HttpUrl second) {
        return first.scheme().equals(second.scheme()) && first.host().equals(second.host()) && first.port() == second.port();
    }

    private static JsonNode readDocument(Response response) throws IOException {
        if (response.body() == null) throw new IOException("Empty OAuth document");
        byte[] bytes = response.body().byteStream().readNBytes(MAX_DOCUMENT + 1);
        if (bytes.length > MAX_DOCUMENT) throw new IOException("OAuth document exceeds limit");
        // Parser exceptions can quote credential-bearing response bytes.
        try {
            JsonNode doc = JSON.readTree(bytes);
            if (doc != null && doc.isObject()) return doc;
        } catch (IOException ignored) { }
        throw new IOException("Invalid OAuth JSON document");
    }

    private static String nonce() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return BASE64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void callback(HttpExchange exchange, int port, String state, CompletableFuture<String> result)
            throws IOException {
        int status = 400;
        boolean denied = false;
        String acceptedCode = null;
        try (exchange) {
            URI uri = exchange.getRequestURI();
            if ("GET".equals(exchange.getRequestMethod()) && !uri.isAbsolute()
                    && ("127.0.0.1:" + port).equals(exchange.getRequestHeaders().getFirst("Host"))
                    && "/callback".equals(uri.getRawPath()) && uri.getRawQuery() != null && uri.getRawQuery().length() <= 8192) {
                Map<String, String> params = query(uri.getRawQuery());
                if (state.equals(params.get("state"))) {
                    String code = params.get("code");
                    if (params.containsKey("error")) {
                        denied = true;
                    } else if (code != null && !code.isBlank() && !result.isDone()) {
                        acceptedCode = code;
                        status = 200;
                    }
                }
            }
            byte[] message = (status == 200 ? "Callback received. Return to TaoPlan." : "Invalid or denied callback.")
                    .getBytes(StandardCharsets.US_ASCII);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(status, message.length);
            exchange.getResponseBody().write(message);
        } finally {
            if (denied) result.completeExceptionally(new IOException("Denied"));
            else if (acceptedCode != null) result.complete(acceptedCode);
        }
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> query = new HashMap<>();
        try {
            for (String pair : raw.split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length != 2 || query.putIfAbsent(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(parts[1], StandardCharsets.UTF_8)) != null) return Map.of();
            }
        } catch (IllegalArgumentException e) { return Map.of(); }
        return query;
    }

    private synchronized void storeGrant(JsonNode doc) throws IOException {
        ensureOpen();
        String token = doc.path("access_token").asText("");
        if (!doc.path("access_token").isTextual() || token.isEmpty() || token.length() > 8192
                || !token.matches("[A-Za-z0-9._~+/=-]+") || !"bearer".equalsIgnoreCase(doc.path("token_type").asText())) {
            throw new IOException("Invalid OAuth bearer grant");
        }
        JsonNode seconds = doc.get("expires_in");
        if (seconds != null && (!seconds.isIntegralNumber() || !seconds.canConvertToInt() || seconds.intValue() <= 0))
            throw new IOException("Invalid OAuth grant lifetime");
        expiresAt = seconds == null ? null : Instant.now().plusSeconds(seconds.intValue());
        accessToken = token;
    }

    private synchronized void ensureOpen() throws IOException {
        if (closed) throw new IOException("OAuth session closed");
    }

    /** The caller attaches this header only to a request with redirects disabled. */
    public synchronized String authorizationHeader(String url) throws IOException {
        ensureOpen();
        if (!resource.equals(HttpUrl.parse(url))) throw new IOException("OAuth resource mismatch");
        if (expiresAt != null && !expiresAt.isAfter(Instant.now())) accessToken = null;
        if (accessToken == null) throw new IOException("OAuth login required");
        return "Bearer " + accessToken;
    }

    public synchronized void unauthorized(String sentHeader) {
        if (accessToken != null && ("Bearer " + accessToken).equals(sentHeader)) accessToken = null;
    }

    @Override public synchronized void close() {
        closed = true;
        accessToken = null;
        if (active != null) active.completeExceptionally(new IOException("Closed"));
        http.dispatcher().cancelAll();
    }
}
