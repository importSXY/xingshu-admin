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
        /** 展示名（MCP 2025-06-18 起新增，缺省时前端回退 name） */
        private String title;
        private String description;
        private Map<String, Object> inputSchema;
        /** 结构化输出 schema（MCP 2025-06-18 起新增） */
        private Map<String, Object> outputSchema;
        /** 工具注解（readOnlyHint / destructiveHint / idempotentHint / openWorldHint） */
        private Map<String, Object> annotations;
    }

    /** 工具调用结果：{ content, structuredContent, isError, latencyMs } */
    @Data
    public static class CallToolResult {
        /** MCP content 数组（原样透传，可能含 text/image/resource 等） */
        private List<Object> content;
        /** 结构化结果（MCP 2025-06-18 起，与 outputSchema 对应；无则为空） */
        private Object structuredContent;
        private Boolean isError;
        private Long latencyMs;
    }
}
