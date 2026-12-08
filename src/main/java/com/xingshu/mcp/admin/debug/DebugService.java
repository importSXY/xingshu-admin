package com.xingshu.mcp.admin.debug;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.debug.dto.DebugModels.CallToolResult;
import com.xingshu.mcp.admin.debug.dto.DebugModels.ToolInfo;
import com.xingshu.mcp.admin.monitor.GatewayInternalClient;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 在线调试代理（03 篇 §6）。仅 developer 及以上角色（控制器侧 @PreAuthorize 控制）。
 *
 * <p>
 * 网关多虚拟 Server 模式下，工具分散在多个端点：{@code default → /mcp}，其余分组
 * {@code → /mcp/{group}}。这里先经 /internal/gateway/servers 解析端点，再逐个端点聚合工具；
 * 调用时按工具名定位所属端点，避免把请求发给空分组。
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DebugService {

    /** 兜底端点：单分组部署或内网端点不可用时的默认路径。 */
    private static final String DEFAULT_ENDPOINT = "/mcp";

    private final GatewayInstanceService instanceService;
    private final McpClientManager clientManager;
    private final GatewayInternalClient internalClient;
    private final ObjectMapper objectMapper;

    /** 实例 → (工具名 → 端点)，用于 callTool 定位目标分组。 */
    private final Map<Long, ConcurrentMap<String, String>> toolEndpoints = new ConcurrentHashMap<>();

    /** 工具列表：GET /debug/{instanceId}/tools */
    public List<ToolInfo> listTools(Long instanceId) {
        GatewayInstance instance = requireEnabled(instanceId);
        List<String> endpoints = resolveEndpoints(instance);
        Map<String, ToolInfo> merged = new LinkedHashMap<>();
        Map<String, String> located = new LinkedHashMap<>();
        BizException lastError = null;

        for (String endpoint : endpoints) {
            try {
                McpSchema.ListToolsResult result = clientManager.withClient(instance, endpoint,
                        client -> client.listTools());
                for (McpSchema.Tool tool : result.tools()) {
                    merged.putIfAbsent(tool.name(), toToolInfo(tool));
                    located.put(tool.name(), endpoint);
                }
            } catch (BizException e) {
                lastError = e;
                log.warn("端点 {} 拉取工具失败: {}", endpoint, e.getMessage());
            } catch (Exception e) {
                lastError = new BizException(ErrorCode.DEBUG_SESSION_ERROR,
                        "端点 " + endpoint + " 拉取工具失败: " + e.getMessage());
                log.warn("端点 {} 拉取工具失败", endpoint, e);
            }
        }

        ConcurrentMap<String, String> index = indexOf(instanceId);
        index.clear();
        index.putAll(located);

        if (merged.isEmpty() && lastError != null) {
            throw lastError;
        }
        if (merged.isEmpty()) {
            log.info("实例 [{}] 端点 {} 均未返回工具（检查服务是否已在网关注册）", instance.getBaseUrl(), endpoints);
        }
        return new ArrayList<>(merged.values());
    }

    /** 工具调用：POST /debug/{instanceId}/call（审计） */
    @Audited(action = "debug.invoke", targetType = "instance",
            targetId = "#instanceId + '/' + #toolName")
    public CallToolResult callTool(Long instanceId, String toolName, Map<String, Object> arguments) {
        if (!StringUtils.hasText(toolName)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "toolName 不能为空");
        }
        GatewayInstance instance = requireEnabled(instanceId);
        McpSchema.CallToolRequest request = new McpSchema.CallToolRequest(toolName,
                arguments == null ? Map.of() : arguments);
        String endpoint = endpointOf(instance, toolName);
        long start = System.nanoTime();
        McpSchema.CallToolResult result = clientManager.withClient(instance, endpoint,
                client -> client.callTool(request));
        long latencyMs = (System.nanoTime() - start) / 1_000_000L;

        CallToolResult dto = new CallToolResult();
        dto.setContent(convertContent(result));
        dto.setStructuredContent(result.structuredContent());
        dto.setIsError(result.isError());
        dto.setLatencyMs(latencyMs);
        log.info("调试调用完成: instance={}, endpoint={}, tool={}, isError={}, latencyMs={}",
                instance.getBaseUrl(), endpoint, toolName, result.isError(), latencyMs);
        return dto;
    }

    // ------------------------------------------------------------------

    /**
     * 解析实例暴露的 MCP 端点：跳过没有服务也没有工具的空分组。
     * 内网端点不可用时回退到 {@link #DEFAULT_ENDPOINT}，保证单分组部署仍可用。
     */
    private List<String> resolveEndpoints(GatewayInstance instance) {
        try {
            JsonNode servers = internalClient.fetchServers(instance);
            List<String> endpoints = new ArrayList<>();
            if (servers != null && servers.isArray()) {
                for (JsonNode server : servers) {
                    String endpoint = server.path("endpoint").asText("");
                    if (!endpoint.startsWith("/")) {
                        continue;
                    }
                    int toolCount = server.path("toolCount").asInt(0);
                    boolean hasServices = server.path("serviceNames").isArray()
                            && !server.path("serviceNames").isEmpty();
                    if (toolCount <= 0 && !hasServices) {
                        continue; // 空分组不建会话
                    }
                    if (!endpoints.contains(endpoint)) {
                        endpoints.add(endpoint);
                    }
                }
            }
            if (!endpoints.isEmpty()) {
                return endpoints;
            }
        } catch (Exception e) {
            log.warn("读取网关分组端点失败，回退 {}: {}", DEFAULT_ENDPOINT, e.getMessage());
        }
        return List.of(DEFAULT_ENDPOINT);
    }

    /** 定位工具所在端点；未知工具（清单刚变更）时逐端点探测一次。 */
    private String endpointOf(GatewayInstance instance, String toolName) {
        ConcurrentMap<String, String> index = indexOf(instance.getId());
        String known = index.get(toolName);
        if (known != null) {
            return known;
        }
        for (String endpoint : resolveEndpoints(instance)) {
            try {
                McpSchema.ListToolsResult tools = clientManager.withClient(instance, endpoint,
                        client -> client.listTools());
                for (McpSchema.Tool tool : tools.tools()) {
                    index.put(tool.name(), endpoint);
                }
            } catch (Exception e) {
                log.debug("端点 {} 探测工具失败: {}", endpoint, e.getMessage());
            }
        }
        return index.getOrDefault(toolName, DEFAULT_ENDPOINT);
    }

    private ConcurrentMap<String, String> indexOf(Long instanceId) {
        return toolEndpoints.computeIfAbsent(instanceId, ignored -> new ConcurrentHashMap<>());
    }

    private GatewayInstance requireEnabled(Long instanceId) {
        GatewayInstance instance = instanceService.require(instanceId);
        if (!"ENABLED".equalsIgnoreCase(instance.getStatus())) {
            throw new BizException(ErrorCode.GATEWAY_UNREACHABLE,
                    "网关实例已停用，不可调试: " + instance.getBaseUrl());
        }
        return instance;
    }

    private ToolInfo toToolInfo(McpSchema.Tool tool) {
        ToolInfo info = new ToolInfo();
        info.setName(tool.name());
        info.setTitle(tool.title());
        info.setDescription(tool.description());
        info.setInputSchema(toMap(tool.inputSchema()));
        info.setOutputSchema(toMap(tool.outputSchema()));
        info.setAnnotations(toMap(tool.annotations()));
        return info;
    }

    private Map<String, Object> toMap(Object value) {
        if (value == null) {
            return null;
        }
        return objectMapper.convertValue(value,
                objectMapper.getTypeFactory().constructMapType(Map.class, String.class, Object.class));
    }

    private List<Object> convertContent(McpSchema.CallToolResult result) {
        if (result.content() == null) {
            return List.of();
        }
        return result.content().stream()
                .map(c -> objectMapper.convertValue(c, Object.class))
                .map(Object.class::cast)
                .toList();
    }
}
