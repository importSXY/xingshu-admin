package com.xingshu.mcp.admin.debug;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.debug.dto.DebugModels.CallToolResult;
import com.xingshu.mcp.admin.debug.dto.DebugModels.ToolInfo;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 在线调试代理（03 篇 §6）：经 MCP SSE 长连调用网关上已发布工具。
 * 仅 developer 及以上角色（控制器侧 @PreAuthorize 控制）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DebugService {

    private final GatewayInstanceService instanceService;
    private final McpClientManager clientManager;
    private final ObjectMapper objectMapper;

    /** 工具列表：GET /debug/{instanceId}/tools */
    public List<ToolInfo> listTools(Long instanceId) {
        GatewayInstance instance = requireEnabled(instanceId);
        McpSchema.ListToolsResult result = clientManager.withClient(instance,
                client -> client.listTools());
        return result.tools().stream().map(this::toToolInfo).toList();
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
        long start = System.nanoTime();
        McpSchema.CallToolResult result = clientManager.withClient(instance,
                client -> client.callTool(request));
        long latencyMs = (System.nanoTime() - start) / 1_000_000L;

        CallToolResult dto = new CallToolResult();
        dto.setContent(convertContent(result));
        dto.setStructuredContent(result.structuredContent());
        dto.setIsError(result.isError());
        dto.setLatencyMs(latencyMs);
        log.info("调试调用完成: instance={}, tool={}, isError={}, latencyMs={}",
                instance.getBaseUrl(), toolName, result.isError(), latencyMs);
        return dto;
    }

    // ------------------------------------------------------------------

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
