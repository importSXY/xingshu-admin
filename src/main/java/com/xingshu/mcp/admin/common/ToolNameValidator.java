package com.xingshu.mcp.admin.common;

import java.util.regex.Pattern;

/**
 * 工具名约束（03 篇 §4.3）：
 * 网关运行时注册名 = {serviceName}_tools_{toolName}，Nacos 中仅存 toolName；
 * toolName 仅允许 [a-zA-Z0-9_-]，且禁止内含 "_tools_"（避免分隔歧义）。
 */
public final class ToolNameValidator {

    public static final String TOOLS_SEPARATOR = "_tools_";

    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]+$");

    private ToolNameValidator() {
    }

    public static void validate(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            throw new BizException(ErrorCode.TOOL_NAME_INVALID, "工具名不能为空");
        }
        if (!NAME_PATTERN.matcher(toolName).matches()) {
            throw new BizException(ErrorCode.TOOL_NAME_INVALID,
                    "工具名仅允许字母、数字、下划线、中划线: " + toolName);
        }
        if (toolName.contains(TOOLS_SEPARATOR)) {
            throw new BizException(ErrorCode.TOOL_NAME_INVALID,
                    "工具名禁止包含保留分隔串 " + TOOLS_SEPARATOR + ": " + toolName);
        }
    }

    /** 平台展示用的运行时注册名。 */
    public static String runtimeName(String serviceName, String toolName) {
        return serviceName + TOOLS_SEPARATOR + toolName;
    }
}
