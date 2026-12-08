package com.xingshu.mcp.admin.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.monitor.model.MetricsRow;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网关 /internal/gateway/** 只读端点客户端（携带 X-Internal-Token）。
 * 每实例复用 RestClient（连接 3s / 读 5s）。
 */
@Slf4j
@Component
public class GatewayInternalClient {

    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    private final String internalToken;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, RestClient> clients = new ConcurrentHashMap<>();

    public GatewayInternalClient(@Value("${xingshu.gateway.internal-token}") String internalToken) {
        this.internalToken = internalToken;
    }

    /** /internal/gateway/metrics → 全量工具聚合。 */
    public List<MetricsRow> fetchMetrics(GatewayInstance instance) {
        String raw = get(instance, "/internal/gateway/metrics");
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
        String raw = get(instance, "/internal/gateway/service-list");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "{}" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关清单状态失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/servers → 虚拟 Server 分组快照（调试用来定位工具所属端点）。 */
    public JsonNode fetchServers(GatewayInstance instance) {
        String raw = get(instance, "/internal/gateway/servers");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关分组端点失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/tools → 运行时真实工具集（调试对账用）。 */
    public JsonNode fetchTools(GatewayInstance instance) {
        String raw = get(instance, "/internal/gateway/tools");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关工具清单失败: " + e.getMessage());
        }
    }

    /** /internal/gateway/consumers → 消费端活跃度快照（谁在调、最近的请求计数）。 */
    public JsonNode fetchConsumers(GatewayInstance instance) {
        String raw = get(instance, "/internal/gateway/consumers");
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "[]" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.GATEWAY_ERROR, "解析网关消费端快照失败: " + e.getMessage());
        }
    }

    private String get(GatewayInstance instance, String path) {
        String baseUrl = normalize(instance.getBaseUrl());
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
                    .header(INTERNAL_TOKEN_HEADER, internalToken)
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
