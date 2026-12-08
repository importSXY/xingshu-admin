package com.xingshu.mcp.admin.spi;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.EndpointSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpListResult;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpServerDetail;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ServerSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ToolSpecification;
import com.xingshu.mcp.admin.service.dto.ServiceModels.NamingInstanceDto;

import java.util.List;
import java.util.Map;

/**
 * MCP 注册中心扩展点（SPI）：管理 MCP 服务的增删改查、批量导入与命名服务实例。
 *
 * <p>默认实现为 {@link com.xingshu.mcp.admin.nacos.NacosMcpAdminClient}（Nacos 3 控制台 API）。
 * 想接入别的注册中心（自研元数据中心、K8s CRD 等）时，只需新增一个实现本接口的 Spring Bean，
 * 并停用默认实现，业务层无需改动。</p>
 *
 * <p>方法签名中的 DTO 描述的是 MCP 服务资源模型本身（服务/工具/端点声明），
 * 不绑定具体注册中心的传输细节。</p>
 */
public interface McpRegistry {

    /** 实现标识，用于能力探测与排障，如 nacos。 */
    String id();

    /** 是否已完成配置、可发起调用。 */
    boolean available();

    /** 不可用原因（available() 为 true 时返回 null），直接用于前端提示。 */
    String unavailableReason();

    McpListResult list(int pageNo, int pageSize, String search, String searchType);

    McpServerDetail get(String mcpName, String version);

    void create(ServerSpecification serverSpec, ToolSpecification toolSpec, EndpointSpecification endpointSpec);

    void update(ServerSpecification serverSpec, ToolSpecification toolSpec,
                EndpointSpecification endpointSpec, boolean latest);

    void delete(String mcpName, String version);

    JsonNode importValidate(String importType, JsonNode data);

    JsonNode importExecute(JsonNode data, boolean overrideExisting, boolean skipInvalid,
                           List<String> selectedServers);

    JsonNode importToolsFromMcp(String endpoint, String transportType);

    List<Map<String, String>> listNamingServices(String keyword, String groupName,
                                                 int pageNo, int pageSize);

    void registerNamingInstances(String serviceName, String groupName, List<NamingInstanceDto> instances);

    void deregisterNamingInstance(String serviceName, String groupName, String ip, int port);

    List<Map<String, Object>> listNamingInstances(String serviceName, String groupName);
}
