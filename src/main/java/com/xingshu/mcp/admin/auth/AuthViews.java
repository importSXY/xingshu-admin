package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.dto.MeResponse;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 认证结果装配：统一 User → DTO 映射与角色兜底，供各 AuthProvider 复用。
 */
final class AuthViews {

    private AuthViews() {
    }

    static LoginResponse login(User user, List<String> roles, String token) {
        LoginResponse response = new LoginResponse();
        response.setToken(token);
        response.setUser(userView(user));
        response.setRoles(roles);
        return response;
    }

    static MeResponse me(User user, List<String> roles) {
        MeResponse response = new MeResponse();
        response.setUser(userView(user));
        response.setRoles(roles);
        return response;
    }

    static LoginResponse.UserView userView(User user) {
        LoginResponse.UserView view = new LoginResponse.UserView();
        view.setId(user.getId());
        view.setEmail(user.getEmail());
        view.setName(user.getName());
        view.setHasPassword(StringUtils.hasText(user.getPasswordHash()));
        return view;
    }

    /** 角色兜底：无任何角色时补默认只读角色，避免登录后无权限。 */
    static List<String> ensureRoles(User user, UserRoleService userRoleService) {
        List<String> roles = userRoleService.roleCodesOf(user.getId());
        if (roles.isEmpty()) {
            userRoleService.assignDefaultRole(user.getId());
            return List.of(UserRoleService.ROLE_VIEWER);
        }
        return roles;
    }

}
