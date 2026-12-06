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
 * 在线调试 MCP Client 管理（03 篇 §6）。
 *
 * <p>
 * 网关多虚拟 Server 模式下，一个实例会暴露多个端点：{@code default → /mcp}，其余分组
 * {@code → /mcp/{group}}，且空分组端点同样存在。因此客户端必须按「实例 + 端点」缓存：
 * 若只按实例缓存并写死 {@code /mcp}，调试请求会连到空分组，工具列表恒为空。
 * </p>
 */
@Slf4j
@Component
public class McpClientManager implements DisposableBean {

    /** 重建去抖：同一实例同端点两次重建最小间隔 */
    private static final long RECREATE_DEBOUNCE_MS = 5_000L;

    private final long callTimeoutMs;
    private final Map<ClientKey, ClientHolder> clients = new ConcurrentHashMap<>();

    public McpClientManager(@Value("${xingshu.debug.call-timeout-ms:35000}") long callTimeoutMs) {
        this.callTimeoutMs = callTimeoutMs;
    }

    /**
     * 在目标实例指定 MCP 端点上执行操作；连接类异常时重建重试一次。
     *
     * @param endpoint 端点路径，如 {@code /mcp}、{@code /mcp/finance}
     */
    public <T> T withClient(GatewayInstance instance, String endpoint, Function<McpSyncClient, T> action) {
        String path = normalizeEndpoint(endpoint);
        ClientKey key = new ClientKey(instance.getId(), path);
        ClientHolder holder = clients.computeIfAbsent(key, ignored -> new ClientHolder());
        synchronized (holder) {
            try {
                return action.apply(clientOf(holder, instance, path));
            } catch (Exception first) {
                log.warn("调试调用失败，重建 MCP 客户端后重试: instance={}, endpoint={}, error={}",
                        instance.getBaseUrl(), path, first.getMessage());
                closeQuietly(holder);
                try {
                    return action.apply(clientOf(holder, instance, path));
                } catch (Exception second) {
                    closeQuietly(holder);
                    throw translate(second, instance);
                }
            }
        }
    }

    /** 实例配置变更/删除时释放该实例的所有端点连接。 */
    public void evict(Long instanceId) {
        clients.entrySet().removeIf(entry -> {
            if (!entry.getKey().instanceId().equals(instanceId)) {
                return false;
            }
            synchronized (entry.getValue()) {
                closeQuietly(entry.getValue());
            }
            return true;
        });
    }

    @Override
    public void destroy() {
        // 先物化实例 id，避免在 removeIf 修改 map 时流式遍历 keySet
        clients.keySet().stream().map(ClientKey::instanceId).distinct().toList().forEach(this::evict);
    }

    // ------------------------------------------------------------------

    private McpSyncClient clientOf(ClientHolder holder, GatewayInstance instance, String endpoint) {
        if (holder.client != null && !holder.baseUrl.equals(instance.getBaseUrl())) {
            // 实例地址被修改：丢弃旧连接，按新地址重建
            log.info("网关实例地址变更，重建调试客户端: {} → {}", holder.baseUrl, instance.getBaseUrl());
            closeQuietly(holder);
        }
        if (holder.client != null) {
            return holder.client;
        }
        long now = System.currentTimeMillis();
        if (now - holder.lastCreateAt < RECREATE_DEBOUNCE_MS) {
            throw new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                    "调试客户端重建过于频繁，请稍后重试: " + instance.getBaseUrl() + endpoint);
        }
        holder.lastCreateAt = now;
        String baseUrl = gatewayRoot(instance.getBaseUrl());
        // 网关 2.x 默认协议为 Streamable HTTP（MCP 2025-06-18），端点由分组清单决定
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl)
                .endpoint(endpoint)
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
        holder.baseUrl = instance.getBaseUrl();
        log.info("MCP 调试客户端已建立: {}{}", baseUrl, endpoint);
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

    /** 端点规整：空值兜底 /mcp，补前导斜杠，去掉尾部斜杠。 */
    private static String normalizeEndpoint(String endpoint) {
        String path = (endpoint == null || endpoint.isBlank()) ? "/mcp" : endpoint.trim();
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    /**
     * 实例 baseUrl 规整：允许运维把地址填到 {@code http://host:18080/mcp}，
     * 统一裁成根地址后再拼分组端点，避免出现 {@code /mcp/mcp}。
     */
    private static String gatewayRoot(String baseUrl) {
        String url = (baseUrl == null) ? "" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/mcp")) {
            url = url.substring(0, url.length() - "/mcp".length());
        }
        return url;
    }

    /** 客户端缓存键：实例 + 端点。 */
    private record ClientKey(Long instanceId, String endpoint) {
    }

    /** 每实例每端点的客户端持有器。 */
    private static class ClientHolder {

        private McpSyncClient client;

        /** 建连时的实例地址，用于识别配置变更。 */
        private String baseUrl;

        private volatile long lastCreateAt;

    }
}
