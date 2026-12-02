package com.paicli.mcp.jsonrpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.mcp.transport.McpTransport;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class JsonRpcClient implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long DEFAULT_TIMEOUT_SECONDS = 60;

    private final McpTransport transport;
    private final AtomicLong ids = new AtomicLong(1);
    private final ConcurrentHashMap<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final List<Consumer<JsonNode>> notificationListeners = new CopyOnWriteArrayList<>();
    private final ThreadPoolExecutor requests = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), r -> {
                Thread thread = new Thread(r, "paicli-mcp-server-request");
                thread.setDaemon(true);
                return thread;
            });
    public interface ServerHandler {
        JsonNode handle(String method, JsonNode params, BooleanSupplier toolCallActive);
    }
    private final ServerHandler serverHandler;
    private final ConcurrentHashMap<Long, CompletableFuture<JsonNode>> toolCalls = new ConcurrentHashMap<>();
    private volatile boolean disconnected;

    public JsonRpcClient(McpTransport transport) {
        this(transport, null);
    }

    public JsonRpcClient(McpTransport transport, ServerHandler serverHandler) {
        this.transport = transport;
        this.serverHandler = serverHandler;
        transport.onReceive(this::handleMessage);
        transport.onDisconnect(this::disconnect);
    }

    public JsonNode request(String method, JsonNode params) throws IOException {
        return request(method, params, DEFAULT_TIMEOUT_SECONDS);
    }

    public JsonNode request(String method, JsonNode params, long timeoutSeconds) throws IOException {
        long id = ids.getAndIncrement();
        ObjectNode request = MAPPER.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        if (params != null) {
            request.set("params", params);
        }

        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        synchronized (this) {
            if (disconnected) {
                throw new IOException("MCP connection closed");
            }
            pending.put(id, future);
            if ("tools/call".equals(method)) toolCalls.put(id, future);
        }

        long started = System.nanoTime();
        try {
            transport.send(request);
            // HTTP send() 本身同步等待响应，必须计入既有调用时限。
            long remainingNanos = TimeUnit.SECONDS.toNanos(timeoutSeconds) - (System.nanoTime() - started);
            if (remainingNanos <= 0) {
                throw new TimeoutException(method);
            }
            return future.get(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof JsonRpcException error) {
                throw error;
            }
            throw new IOException("MCP request failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("MCP request interrupted", e);
        } catch (TimeoutException e) {
            throw new IOException("JSON-RPC request timed out: " + method, e);
        } finally {
            synchronized (this) {
                pending.remove(id);
                toolCalls.remove(id);
            }
        }
    }

    public void sendNotification(String method, JsonNode params) throws IOException {
        ObjectNode notification = MAPPER.createObjectNode();
        notification.put("jsonrpc", "2.0");
        notification.put("method", method);
        if (params != null) {
            notification.set("params", params);
        }
        transport.send(notification);
    }

    public void onNotification(Consumer<JsonNode> listener) {
        if (listener != null) {
            notificationListeners.add(listener);
        }
    }

    private void handleMessage(JsonNode message) {
        if (disconnected || message == null || !message.isObject()) {
            return;
        }
        JsonNode id = message.get("id");
        if (message.has("method")) {
            if (!message.path("method").isTextual()) {
                return;
            }
            if (id == null) {
                notificationListeners.forEach(listener -> listener.accept(message));
            } else if ((id.isIntegralNumber() || id.isTextual()) && "stdio".equals(transport.transportName())) {
                dispatchRequest(message);
            }
            return;
        }
        // 本端只分配整数 ID；字符串 "1" 不得完成整数 1 的请求。
        if (id == null || !id.isIntegralNumber() || !id.canConvertToLong()
                || message.has("error") == message.has("result")) {
            return;
        }
        CompletableFuture<JsonNode> future;
        synchronized (this) {
            future = pending.remove(id.longValue());
            toolCalls.remove(id.longValue());
        }
        if (future != null) {
            JsonNode error = message.get("error");
            if (error != null) {
                future.completeExceptionally(new JsonRpcException(
                        error.path("code").asInt(-32603), error.path("message").asText("JSON-RPC error")));
            } else {
                future.complete(message.get("result"));
            }
        }
    }

    private void dispatchRequest(JsonNode message) {
        // 2025-03-26 没有父请求 ID。仅在接收时有唯一待处理工具请求时允许采样。
        Map.Entry<Long, CompletableFuture<JsonNode>> parent;
        synchronized (this) {
            parent = toolCalls.size() == 1 ? toolCalls.entrySet().iterator().next() : null;
        }
        BooleanSupplier scope = () -> toolScopeActive(parent);
        try {
            requests.execute(() -> replyToRequest(message, scope));
        } catch (RejectedExecutionException e) {
            // 读线程不能等待审批或写入堵塞的管道；过载时终止该连接。
            if (disconnect()) {
                Thread closer = new Thread(transport::close, "paicli-mcp-overload-close");
                closer.setDaemon(true);
                closer.start();
            }
        }
    }

    private synchronized boolean toolScopeActive(Map.Entry<Long, CompletableFuture<JsonNode>> parent) {
        return !disconnected && parent != null && toolCalls.size() == 1
                && toolCalls.get(parent.getKey()) == parent.getValue();
    }

    private void replyToRequest(JsonNode message, BooleanSupplier scope) {
        ObjectNode response = MAPPER.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", message.get("id"));
        try {
            if (serverHandler == null) {
                throw new JsonRpcException(-32601, "Method not found");
            }
            response.set("result", serverHandler.handle(message.path("method").textValue(), message.path("params"), scope));
        } catch (JsonRpcException e) {
            response.putObject("error").put("code", e.code()).put("message", e.getMessage());
        } catch (RuntimeException e) {
            response.putObject("error").put("code", -32603).put("message", "Server request failed");
        }
        if (!disconnected) {
            try {
                transport.send(response);
            } catch (IOException e) {
                if (disconnect()) {
                    transport.close();
                }
            }
        }
    }

    private synchronized boolean disconnect() {
        if (disconnected) {
            return false;
        }
        disconnected = true;
        pending.values().forEach(f -> f.completeExceptionally(new IOException("MCP connection closed")));
        pending.clear();
        toolCalls.clear();
        requests.shutdownNow();
        return true;
    }

    @Override
    public void close() {
        disconnect();
        transport.close();
    }
}
