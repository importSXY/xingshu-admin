package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;

/**
 * 认证方式 SPI：每种 {@link AuthMode} 一个实现，由 {@link AuthService} 按当前模式路由。
 *
 * <p>新增认证方式（如 OIDC、LDAP）只需实现本接口并注册为 Spring Bean，
 * 无需改动 SecurityConfig 与业务代码。
 */
public interface AuthProvider {

    /** 该实现负责的认证模式。 */
    AuthMode mode();

    /** 是否支持账号密码登录（前端据此决定是否展示登录表单）。 */
    default boolean supportsPasswordLogin() {
        return false;
    }

    /** 账号密码登录。 */
    default LoginResponse login(String username, String password) {
        throw new BizException(ErrorCode.AUTH_MODE_UNSUPPORTED);
    }

    /** 授权码登录（SSO / OIDC 类）。 */
    default LoginResponse loginByCode(String code) {
        throw new BizException(ErrorCode.AUTH_MODE_UNSUPPORTED);
    }

    /** 修改密码（仅本地账号密码模式支持）。 */
    default void changePassword(Long userId, String oldPassword, String newPassword) {
        throw new BizException(ErrorCode.AUTH_MODE_UNSUPPORTED);
    }

    /** NONE 模式下的匿名管理员；其他模式返回 null。 */
    default CurrentUser anonymousUser() {
        return null;
    }

}
