package com.xingshu.mcp.admin.debug;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.debug.dto.DebugModels.CallToolResult;
import com.xingshu.mcp.admin.debug.dto.DebugModels.ToolInfo;
import com.xingshu.mcp.admin.monitor.GatewayInternalClient;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 多分组端点下的调试契约：工具按端点聚合、调用按工具归属路由、内网接口不可用时回退 /mcp。
 */
class DebugServiceTest {

    private static final long INSTANCE_ID = 1L;

    private final List<String> touched = new ArrayList<>();

    private GatewayInternalClient internalClient;
    private DebugService service;

    @BeforeEach
    void setUp() {
        GatewayInstanceService instanceService = mock(GatewayInstanceService.class);
        GatewayInstance instance = new GatewayInstance();
        instance.setId(INSTANCE_ID);
        instance.setBaseUrl("http://gw:18080");
        instance.setStatus("ENABLED");
        when(instanceService.require(INSTANCE_ID)).thenReturn(instance);

        McpClientManager clientManager = mock(McpClientManager.class);
        when(clientManager.withClient(any(), anyString(), any())).thenAnswer(invocation -> {
            String endpoint = invocation.getArgument(1);
            touched.add(endpoint);
            @SuppressWarnings("unchecked")
            Function<McpSyncClient, Object> action = invocation.getArgument(2);
            return action.apply(clientFor(endpoint));
        });

        internalClient = mock(GatewayInternalClient.class);
        service = new DebugService(instanceService, clientManager, internalClient, new ObjectMapper());
    }

    private McpSyncClient clientFor(String endpoint) {
        McpSyncClient client = mock(McpSyncClient.class);
        List<McpSchema.Tool> tools = "/mcp/finance".equals(endpoint) ? List.of(tool("pay_tools_transfer")) : List.of();
        when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(tools, null));
        when(client.callTool(any()))
                .thenReturn(new McpSchema.CallToolResult(List.of(), Boolean.FALSE, null, null));
        return client;
    }

    private McpSchema.Tool tool(String name) {
        return McpSchema.Tool.builder()
                .name(name)
                .description("转账")
                .inputSchema(Map.of("type", "object"))
                .build();
    }

    private void stubServers() {
        when(internalClient.fetchServers(any())).thenReturn(serversJson());
    }

    private com.fasterxml.jackson.databind.JsonNode serversJson() {
        try {
            return new ObjectMapper().readTree("""
                    [
                      {"name":"default","endpoint":"/mcp","serviceNames":[],"toolCount":0},
                      {"name":"finance","endpoint":"/mcp/finance","serviceNames":["pay"],"toolCount":1}
                    ]
                    """);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aggregatesToolsAcrossGroupEndpoints() {
        stubServers();

        List<ToolInfo> tools = service.listTools(INSTANCE_ID);

        assertThat(tools).extracting(ToolInfo::getName).containsExactly("pay_tools_transfer");
        assertThat(touched).containsExactly("/mcp/finance");
    }

    @Test
    void routesCallToOwningEndpoint() {
        stubServers();
        service.listTools(INSTANCE_ID);
        touched.clear();

        CallToolResult result = service.callTool(INSTANCE_ID, "pay_tools_transfer", Map.of());

        assertThat(touched).containsExactly("/mcp/finance");
        assertThat(result.getIsError()).isFalse();
    }

    @Test
    void fallsBackToDefaultEndpointWhenInternalApiUnavailable() {
        when(internalClient.fetchServers(any()))
                .thenThrow(new BizException(ErrorCode.GATEWAY_UNREACHABLE, "internal unreachable"));
        McpClientManager clientManager = mock(McpClientManager.class);
        DebugService fallbackService = new DebugService(
                mockInstanceService(), clientManager, internalClient, new ObjectMapper());
        when(clientManager.withClient(any(), anyString(), any())).thenAnswer(invocation -> {
            touched.add(invocation.getArgument(1));
            @SuppressWarnings("unchecked")
            Function<McpSyncClient, Object> action = invocation.getArgument(2);
            McpSyncClient client = mock(McpSyncClient.class);
            when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(
                    List.of(tool("pay_tools_transfer")), null));
            return action.apply(client);
        });

        List<ToolInfo> tools = fallbackService.listTools(INSTANCE_ID);

        assertThat(tools).extracting(ToolInfo::getName).containsExactly("pay_tools_transfer");
        assertThat(touched).containsExactly("/mcp");
    }

    private GatewayInstanceService mockInstanceService() {
        GatewayInstanceService instanceService = mock(GatewayInstanceService.class);
        GatewayInstance instance = new GatewayInstance();
        instance.setId(INSTANCE_ID);
        instance.setBaseUrl("http://gw:18080");
        instance.setStatus("ENABLED");
        when(instanceService.require(INSTANCE_ID)).thenReturn(instance);
        return instanceService;
    }
}
