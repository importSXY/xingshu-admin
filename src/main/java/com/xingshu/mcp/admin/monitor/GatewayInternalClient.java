package com.xingshu.mcp.admin.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.monitor.model.MetricsRow;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.InstanceTokenService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网关 /internal/gateway/** 只读端点客户端（携带实例自己的 X-Internal-Token）。
 * 每实例复用 RestClient（连接 3s / 读 5s）；令牌按实例取，故一个管理端可同时连多把令牌的网关。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GatewayInternalClient {

    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    private final InstanceTokenService tokenService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, RestClient> clients = new ConcurrentHashMap<>();

    /** /internal/gateway/metrics → 全量工具聚合。 */
    public List<MetricsRow> fetchMetrics(GatewayInstance instance) {
        String raw = get(instance.getBaseUrl(), tokenService.tokenOf(instance), "/internal/gateway/metrics");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            JsonNode array = node.has("data") ? node.get("data") : node;
            CollectionType type = objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, MetricsRow.class);
            return objectMapper.convertValue(array, type);
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关指标失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/service-list → 清单生效状态原样返回。 */
    public JsonNode fetchServiceList(GatewayInstance instance) {
        String raw = get(instance.getBaseUrl(), tokenService.tokenOf(instance), "/internal/gateway/service-list");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "{}" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关清单状态失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/servers → 虚拟 Server 分组快照（调试用来定位工具所属端点）。 */
    public JsonNode fetchServers(GatewayInstance instance) {
        String raw = get(instance.getBaseUrl(), tokenService.tokenOf(instance), "/internal/gateway/servers");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关分组端点失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/tools → 运行时真实工具集（调试对账用）。 */
    public JsonNode fetchTools(GatewayInstance instance) {
        String raw = get(instance.getBaseUrl(), tokenService.tokenOf(instance), "/internal/gateway/tools");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关工具清单失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/consumers → 消费端活跃度快照（谁在调、最近的请求计数）。 */
    public JsonNode fetchConsumers(GatewayInstance instance) {
        String raw = get(instance.getBaseUrl(), tokenService.tokenOf(instance), "/internal/gateway/consumers");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关消费端快照失败: " + e.getMessage());
        }
    }

    /**
     * 测试连接：用给定令牌请求一次指标端点，返回耗时毫秒。
     *
     * <p>用于「保存前验证」：令牌填错时立刻报 401，而不是等 10s 轮询把实例刷成离线。</p>
     */
    public long probe(String baseUrl, String token) {
        long started = System.currentTimeMillis();
        get(baseUrl, token, "/internal/gateway/metrics");
        return System.currentTimeMillis() - started;
    }

    private String get(String instanceBaseUrl, String token, String path) {
        if (!StringUtils.hasText(token)) {
            throw new BizException(ErrorCode.GATEWAY_ERROR,
                    "实例未登记内部令牌，无法调用网关 /internal/**；请在实例配置中填写与网关一致的令牌");
        }
        String baseUrl = normalize(instanceBaseUrl);
        RestClient client = clients.computeIfAbsent(baseUrl, url -> {
            HttpClient httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(Duration.ofSeconds(5));
            return RestClient.builder().requestFactory(factory).baseUrl(url).build();
        });
        try {
            return client.get().uri(path)
                    .header(INTERNAL_TOKEN_HEADER, token)
                    .retrieve()
                    .body(String.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_UNREACHABLE,
                    "网关实例不可达 [" + baseUrl + "]: " + e.getMessage());
        }
    }

    private String normalize(String baseUrl) {
        if (baseUrl == null) {
            return "";
        }
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }
}
