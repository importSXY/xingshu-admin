package com.xingshu.mcp.admin.service;

import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToggleRequest;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolUpsertRequest;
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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 工具管理端点（03 篇 §4.1）。
 */
@RestController
@RequestMapping("/api/v1/mcp-services/{name}/tools")
@RequiredArgsConstructor
public class ToolController {

    private final McpServiceService serviceService;

    @GetMapping
    public Result<List<Map<String, Object>>> list(@PathVariable String name) {
        return Result.ok(serviceService.listTools(name));
    }

    @GetMapping("/{tool}")
    public Result<Map<String, Object>> get(@PathVariable String name, @PathVariable String tool) {
        return Result.ok(serviceService.getTool(name, tool));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> add(@PathVariable String name, @Valid @RequestBody ToolUpsertRequest request) {
        serviceService.addTool(name, request);
        return Result.ok();
    }

    @PutMapping("/{tool}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> update(@PathVariable String name, @PathVariable String tool,
                               @Valid @RequestBody ToolUpsertRequest request) {
        serviceService.updateTool(name, tool, request);
        return Result.ok();
    }

    @DeleteMapping("/{tool}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> delete(@PathVariable String name, @PathVariable String tool) {
        serviceService.deleteTool(name, tool);
        return Result.ok();
    }

    /** 启用/停用（toolsMeta.enabled）。 */
    @PostMapping("/{tool}/toggle")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> toggle(@PathVariable String name, @PathVariable String tool,
                               @RequestBody(required = false) ToggleRequest request) {
        boolean enabled = request == null || request.getEnabled() == null || request.getEnabled();
        serviceService.toggleTool(name, tool, enabled);
        return Result.ok();
    }
}
