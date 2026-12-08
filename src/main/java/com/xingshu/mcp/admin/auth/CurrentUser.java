package com.xingshu.mcp.admin.auth;

import java.util.List;

/**
 * 当前会话用户（JWT 载荷解析结果）。
 */
public record CurrentUser(Long userId, String email, List<String> roles) {

    public boolean hasRole(String role) {
        return roles != null && roles.stream().anyMatch(r -> r.equalsIgnoreCase(role));
    }
}
