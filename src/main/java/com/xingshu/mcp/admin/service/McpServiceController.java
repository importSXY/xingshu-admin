package com.xingshu.mcp.admin.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.service.dto.ServiceModels.PublishRequest;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ServiceListItem;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ServiceUpsertRequest;
import com.xingshu.mcp.admin.spi.McpRegistry;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * MCP 服务管理端点（03 篇 §4.1）。读：viewer+；写：developer+。
 */
@RestController
@RequestMapping("/api/v1/mcp-services")
@RequiredArgsConstructor
public class McpServiceController {

    private final McpServiceService serviceService;
    private final McpRegistry mcpRegistry;

    @GetMapping
    public Result<PageResult<ServiceListItem>> list(@RequestParam(defaultValue = "1") int pageNo,
                                                    @RequestParam(defaultValue = "20") int pageSize,
                                                    @RequestParam(required = false) String search,
                                                    @RequestParam(required = false) String searchType) {
        return Result.ok(serviceService.list(pageNo, pageSize, search, searchType));
    }

    @GetMapping("/{name}")
    public Result<Map<String, Object>> detail(@PathVariable String name,
                                              @RequestParam(required = false) String version) {
        return Result.ok(serviceService.detail(name, version));
    }

    /** 客户端接入信息：所属分组、MCP 端点、各实例完整 URL、网关侧工具名。 */
    @GetMapping("/{name}/connection")
    public Result<Map<String, Object>> connection(@PathVariable String name) {
        return Result.ok(serviceService.connection(name));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> create(@Valid @RequestBody ServiceUpsertRequest request) {
        serviceService.create(request);
        return Result.ok();
    }

    @PutMapping("/{name}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> update(@PathVariable String name, @Valid @RequestBody ServiceUpsertRequest request) {
        serviceService.update(name, request);
        return Result.ok();
    }

    @DeleteMapping("/{name}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> delete(@PathVariable String name, @RequestParam(required = false) String version) {
        serviceService.delete(name, version);
        return Result.ok();
    }

    /** 发布新版本。 */
    @PostMapping("/{name}/publish")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> publish(@PathVariable String name, @Valid @RequestBody PublishRequest request) {
        serviceService.publish(name, request.getVersion());
        return Result.ok();
    }

    /** 上线（加入服务清单并验证生效）。 */
    @PostMapping("/{name}/online")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Map<String, Object>> online(@PathVariable String name) {
        return Result.ok(serviceService.online(name));
    }

    /** 下线（移出服务清单并验证生效）。 */
    @PostMapping("/{name}/offline")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Map<String, Object>> offline(@PathVariable String name) {
        return Result.ok(serviceService.offline(name));
    }

    // ------------------------------------------------------------------
    // 批量导入透传（Nacos ≥ 3.1.0）
    // ------------------------------------------------------------------

    @PostMapping("/import/validate")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<JsonNode> importValidate(@RequestBody ImportValidateRequest request) {
        return Result.ok(mcpRegistry.importValidate(request.importType, request.data));
    }

    @Audited(action = "service.import", targetType = "service", targetId = "'bulk-import'")
    @PostMapping("/import/execute")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<JsonNode> importExecute(@RequestBody ImportExecuteRequest request) {
        return Result.ok(mcpRegistry.importExecute(request.data, request.overrideExisting,
                request.skipInvalid, request.selectedServers));
    }

    @GetMapping("/import-tools")
    public Result<JsonNode> importTools(@RequestParam String endpoint,
                                        @RequestParam(required = false) String transportType) {
        return Result.ok(mcpRegistry.importToolsFromMcp(endpoint, transportType));
    }

    /** REF 端点下拉候选：Nacos 命名服务列表（精确路径优先于 /{name}）。 */
    @GetMapping("/naming-services")
    public Result<List<Map<String, String>>> namingServices(@RequestParam(required = false) String keyword,
                                                            @RequestParam(required = false) String groupName,
                                                            @RequestParam(defaultValue = "1") int pageNo,
                                                            @RequestParam(defaultValue = "200") int pageSize) {
        return Result.ok(mcpRegistry.listNamingServices(keyword, groupName, pageNo, pageSize));
    }

    /** 查询命名服务当前实例（含健康状态），供端点绑定页展示。 */
    @GetMapping("/naming-services/instances")
    public Result<List<Map<String, Object>>> namingInstances(@RequestParam String serviceName,
                                                             @RequestParam(required = false) String groupName) {
        return Result.ok(mcpRegistry.listNamingInstances(serviceName, groupName));
    }

    /** 注销命名服务实例（端点绑定页「当前实例」删除）。 */
    @DeleteMapping("/naming-services/instances")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> deregisterNamingInstance(@RequestParam String serviceName,
                                                 @RequestParam(required = false) String groupName,
                                                 @RequestParam String ip,
                                                 @RequestParam int port) {
        mcpRegistry.deregisterNamingInstance(serviceName, groupName, ip, port);
        return Result.ok();
    }

    /** 导入请求 DTO（透传 Nacos）。 */
    public static class ImportValidateRequest {
        public String importType;
        public JsonNode data;
    }

    public static class ImportExecuteRequest {
        public JsonNode data;
        public boolean overrideExisting;
        public boolean skipInvalid;
        public List<String> selectedServers;
    }
}
