package com.xingshu.mcp.admin.debug;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.InstanceTokenService;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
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
 *
 * <p>
 * 鉴权：调试属管理面行为，请求统一带 {@code X-Internal-Token} 直通网关鉴权（网关侧识别后
 * 不计限流、不写调用明细）。因此不需要为调试单独签发租户 API Key，也不会因为「分组没授权」
 * 而 403——分组增减与调试通道解耦。
 * </p>
 */
@Slf4j
@Component
public class McpClientManager implements DisposableBean {

    /** 管理端内部令牌请求头，与 /internal/gateway/** 一致。 */
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    /** 建连失败后的冷却：避免网关不可达/鉴权失败时，每次前端轮询都重新握手。 */
    private static final long FAILURE_BACKOFF_MS = 3_000L;

    private final long callTimeoutMs;
    private final InstanceTokenService tokenService;
    private final Map<ClientKey, ClientHolder> clients = new ConcurrentHashMap<>();

    public McpClientManager(@Value("${xingshu.debug.call-timeout-ms:35000}") long callTimeoutMs,
            InstanceTokenService tokenService) {
        this.callTimeoutMs = callTimeoutMs;
        this.tokenService = tokenService;
    }

    /**
     * 在目标实例指定 MCP 端点上执行操作；调用类异常时重建重试一次。
     *
     * @param endpoint 端点路径，如 {@code /mcp}、{@code /mcp/finance}
     */
    public <T> T withClient(GatewayInstance instance, String endpoint, Function<McpSyncClient, T> action) {
        String path = normalizeEndpoint(endpoint);
        ClientKey key = new ClientKey(instance.getId(), path);
        ClientHolder holder = clients.computeIfAbsent(key, ignored -> new ClientHolder());
        synchronized (holder) {
            // 建连失败直接抛出（已翻译），不做同调用内重试：鉴权/网络问题重试也只会得到同样结果
            McpSyncClient client = clientOf(holder, instance, path);
            try {
                return action.apply(client);
            } catch (Exception first) {
                log.warn("调试调用失败，重建 MCP 客户端后重试: instance={}, endpoint={}, cause={}",
                        instance.getBaseUrl(), path, describe(first));
                closeQuietly(holder);
                // 同一次调用内的重建是场景所需的，不受失败冷却限制
                McpSyncClient fresh = create(holder, instance, path, true);
                try {
                    return action.apply(fresh);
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
        if (holder.client != null && !Objects.equals(holder.baseUrl, instance.getBaseUrl())) {
            // 实例地址被修改：丢弃旧连接，按新地址重建
            log.info("网关实例地址变更，重建调试客户端: {} → {}", holder.baseUrl, instance.getBaseUrl());
            closeQuietly(holder);
        }
        if (holder.client != null) {
            return holder.client;
        }
        return create(holder, instance, endpoint, false);
    }

    /**
     * 建立并初始化调试客户端。
     *
     * @param force true 表示本次重建由调用失败触发的重试，跳过失败冷却
     */
    private McpSyncClient create(ClientHolder holder, GatewayInstance instance, String endpoint, boolean force) {
        String internalToken = tokenService.tokenOf(instance);
        if (internalToken.isEmpty()) {
            throw new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                    "实例 [" + instance.getName() + "] 未登记内部令牌，调试请求会被网关鉴权拒绝；"
                            + "请在网关实例配置中填写与该网关 xingshu.mcp.gateway.internal-token 一致的值");
        }
        long now = System.currentTimeMillis();
        if (!force && holder.lastFailureAt > 0 && now - holder.lastFailureAt < FAILURE_BACKOFF_MS) {
            long waitSeconds = Math.max(1L, (FAILURE_BACKOFF_MS - (now - holder.lastFailureAt)) / 1000 + 1);
            throw new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                    "调试会话建连失败，冷却中（约 " + waitSeconds + "s 后自动重试）: "
                            + instance.getBaseUrl() + endpoint);
        }
        String baseUrl = gatewayRoot(instance.getBaseUrl());
        // 网关 2.x 默认协议为 Streamable HTTP（MCP 2025-06-18），端点由分组清单决定；
        // 内部令牌直通鉴权：调试属管理面行为，不占用租户 API Key 的分组授权与配额
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl)
                .endpoint(endpoint)
                .httpRequestCustomizer((builder, method, uri, body, context) -> builder
                        .header(INTERNAL_TOKEN_HEADER, internalToken))
                .build();
        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofMillis(callTimeoutMs))
                .initializationTimeout(Duration.ofSeconds(10))
                .build();
        try {
            client.initialize();
        } catch (Exception e) {
            holder.lastFailureAt = System.currentTimeMillis();
            try {
                client.close();
            } catch (Exception ignored) {
            }
            throw translate(e, instance);
        }
        holder.client = client;
        holder.baseUrl = instance.getBaseUrl();
        holder.lastFailureAt = 0L;
        log.info("MCP 调试客户端已建立: {}{}", baseUrl, endpoint);
        return client;
    }

    private BizException translate(Exception e, GatewayInstance instance) {
        String detail = describe(e);
        String lower = detail.toLowerCase();
        if (lower.contains("timeout") || lower.contains("timed out")) {
            return new BizException(ErrorCode.GATEWAY_UNREACHABLE,
                    "调用超时（上限 " + callTimeoutMs + "ms）[" + instance.getBaseUrl() + "]: " + detail);
        }
        if (hasCause(e, ConnectException.class) || hasCause(e, UnknownHostException.class)
                || hasCause(e, ClosedChannelException.class)) {
            return new BizException(ErrorCode.GATEWAY_UNREACHABLE,
                    "无法连接网关 [" + instance.getBaseUrl() + "]: " + detail + "；请确认地址端口可达、网关已启动");
        }
        if (lower.contains(" 401") || lower.contains(" 403") || lower.contains("unauthorized")
                || lower.contains("forbidden")) {
            return new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                    "网关拒绝调试通道 [" + instance.getBaseUrl() + "]: " + detail
                            + "；请核对实例 " + instance.getName() + " 登记的令牌与该网关 xingshu.mcp.gateway.internal-token 是否一致");
        }
        return new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                "调试会话失败 [" + instance.getBaseUrl() + "]: " + detail);
    }

    /**
     * 拼接异常链消息：SDK 只抛通用文案（如 Client failed to initialize by explicit API call），
     * 真正的 401/连接失败都在 cause 里，带上才能定位。
     */
    private static String describe(Throwable error) {
        StringBuilder sb = new StringBuilder();
        Throwable cursor = error;
        for (int depth = 0; cursor != null && depth < 6; depth++) {
            String message = cursor.getMessage();
            if (message != null && !message.isBlank() && sb.indexOf(message.trim()) < 0) {
                if (sb.length() > 0) {
                    sb.append(" <- ");
                }
                sb.append(message.trim());
            }
            Throwable cause = cursor.getCause();
            if (cause == cursor) {
                break;
            }
            cursor = cause;
        }
        return sb.length() == 0 ? error.getClass().getSimpleName() : sb.toString();
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable cursor = error;
        for (int depth = 0; cursor != null && depth < 10; depth++) {
            if (type.isInstance(cursor)) {
                return true;
            }
            Throwable cause = cursor.getCause();
            if (cause == cursor) {
                break;
            }
            cursor = cause;
        }
        return false;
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

        /** 最近一次建连失败时间，用于失败冷却（0 表示当前无失败记录）。 */
        private volatile long lastFailureAt;

    }
}
