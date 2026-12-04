package com.xingshu.mcp.admin.debug;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 在线调试 MCP Client 管理（03 篇 §6）：
 * 每实例一个 Streamable HTTP 客户端（{gateway}/mcp）；失败按需重建（带去抖与重试）。
 */
@Slf4j
@Component
public class McpClientManager implements DisposableBean {

    /** 重建去抖：同一实例两次重建最小间隔 */
    private static final long RECREATE_DEBOUNCE_MS = 5_000L;

    private final long callTimeoutMs;
    private final Map<Long, ClientHolder> clients = new ConcurrentHashMap<>();

    public McpClientManager(@Value("${xingshu.debug.call-timeout-ms:35000}") long callTimeoutMs) {
        this.callTimeoutMs = callTimeoutMs;
    }

    /**
     * 在目标实例客户端上执行操作；连接类异常时重建重试一次。
     */
    public <T> T withClient(GatewayInstance instance, Function<McpSyncClient, T> action) {
        ClientHolder holder = clients.computeIfAbsent(instance.getId(), id -> new ClientHolder());
        synchronized (holder) {
            try {
                return action.apply(clientOf(holder, instance));
            } catch (Exception first) {
                log.warn("调试调用失败，重建 MCP 客户端后重试: instance={}, error={}",
                        instance.getBaseUrl(), first.getMessage());
                closeQuietly(holder);
                try {
                    return action.apply(clientOf(holder, instance));
                } catch (Exception second) {
                    closeQuietly(holder);
                    throw translate(second, instance);
                }
            }
        }
    }

    /** 实例配置变更/删除时释放连接。 */
    public void evict(Long instanceId) {
        ClientHolder holder = clients.remove(instanceId);
        if (holder != null) {
            synchronized (holder) {
                closeQuietly(holder);
            }
        }
    }

    @Override
    public void destroy() {
        clients.keySet().forEach(this::evict);
    }

    // ------------------------------------------------------------------

    private McpSyncClient clientOf(ClientHolder holder, GatewayInstance instance) {
        if (holder.client != null) {
            return holder.client;
        }
        long now = System.currentTimeMillis();
        if (now - holder.lastCreateAt < RECREATE_DEBOUNCE_MS) {
            throw new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                    "调试客户端重建过于频繁，请稍后重试: " + instance.getBaseUrl());
        }
        holder.lastCreateAt = now;
        String baseUrl = normalize(instance.getBaseUrl());
        // 网关 2.x 默认协议为 Streamable HTTP（MCP 2025-06-18），SSE 已废弃
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl)
                .endpoint("/mcp")
                .build();
        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofMillis(callTimeoutMs))
                .initializationTimeout(Duration.ofSeconds(10))
                .build();
        try {
            client.initialize();
        } catch (Exception e) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
            throw translate(e, instance);
        }
        holder.client = client;
        log.info("MCP 调试客户端已建立: {}", baseUrl);
        return client;
    }

    private BizException translate(Exception e, GatewayInstance instance) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (message.toLowerCase().contains("timeout")) {
            return new BizException(ErrorCode.GATEWAY_UNREACHABLE,
                    "调用超时（上限 " + callTimeoutMs + "ms）: " + instance.getBaseUrl());
        }
        return new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                "调试会话失败 [" + instance.getBaseUrl() + "]: " + message);
    }

    private void closeQuietly(ClientHolder holder) {
        if (holder.client != null) {
            try {
                holder.client.closeGracefully();
            } catch (Exception e) {
                log.debug("关闭 MCP 客户端异常（忽略）: {}", e.getMessage());
            }
            holder.client = null;
        }
    }

    private String normalize(String baseUrl) {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /** 每实例客户端持有器。 */
    private static class ClientHolder {
        private McpSyncClient client;
        private volatile long lastCreateAt;
    }
}
