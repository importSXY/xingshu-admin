package com.xingshu.mcp.admin.debug.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 在线调试（03 篇 §6）请求/响应模型。
 */
public final class DebugModels {

    private DebugModels() {
    }

    /** 工具调用请求：{ toolName, arguments } */
    @Data
    public static class CallToolRequest {
        private String toolName;
        private Map<String, Object> arguments;
    }

    /** 工具信息（工具列表项）。 */
    @Data
    public static class ToolInfo {
        private String name;
        private String description;
        private Map<String, Object> inputSchema;
    }

    /** 工具调用结果：{ content, isError, latencyMs } */
    @Data
    public static class CallToolResult {
        /** MCP content 数组（原样透传，可能含 text/image/resource 等） */
        private List<Object> content;
        private Boolean isError;
        private Long latencyMs;
    }
}
