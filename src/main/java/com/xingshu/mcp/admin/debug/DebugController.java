package com.xingshu.mcp.admin.debug;

import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.debug.dto.DebugModels.CallToolRequest;
import com.xingshu.mcp.admin.debug.dto.DebugModels.CallToolResult;
import com.xingshu.mcp.admin.debug.dto.DebugModels.ToolInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 在线调试代理端点（03 篇 §6）。
 * GET  /api/v1/debug/{instanceId}/tools
 * POST /api/v1/debug/{instanceId}/call  { toolName, arguments } -> { content, isError, latencyMs }
 */
@RestController
@RequestMapping("/api/v1/debug")
@RequiredArgsConstructor
public class DebugController {

    private final DebugService debugService;

    /** 拉取目标实例上已发布的 MCP 工具清单。 */
    @GetMapping("/{instanceId}/tools")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<List<ToolInfo>> listTools(@PathVariable Long instanceId) {
        return Result.ok(debugService.listTools(instanceId));
    }

    /** 在线调用工具（审计写入 debug.invoke）。 */
    @PostMapping("/{instanceId}/call")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<CallToolResult> callTool(@PathVariable Long instanceId,
                                           @RequestBody CallToolRequest request) {
        return Result.ok(debugService.callTool(instanceId, request.getToolName(), request.getArguments()));
    }
}
