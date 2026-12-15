package com.xingshu.mcp.admin.auth.identity;

import java.util.List;

/**
 * 外部身份首次登录的建档策略（来自身份源 config_json）。
 */
public record ProvisionPolicy(
        String defaultRole,
        boolean autoProvision,
        List<String> allowedEmailDomains
) {
}
