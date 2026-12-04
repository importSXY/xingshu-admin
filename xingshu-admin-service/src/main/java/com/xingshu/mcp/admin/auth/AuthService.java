package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.AuthConfigResponse;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.dto.MeResponse;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * 认证门面：按 xingshu.auth.mode 路由到对应 {@link AuthProvider}，并对外提供会话相关能力。
 *
 * <p>会话票据统一为平台 JWT（HS256），与认证方式解耦：切换 LOCAL / SSO 不影响下游鉴权逻辑。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final List<AuthProvider> providers;
    private final AuthProperties authProperties;
    private final SsoProperties ssoProperties;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final JwtTokenProvider tokenProvider;
    private final JwtTokenBlacklist blacklist;

    /** 登录方式下发（免登白名单）：前端据此渲染登录页或跳转 SSO。 */
    public AuthConfigResponse config() {
        AuthMode mode = authProperties.getMode();
        AuthProvider provider = activeProvider();
        AuthConfigResponse response = new AuthConfigResponse();
        response.setMode(mode.name().toLowerCase(Locale.ROOT));
        response.setEnvTag(ssoProperties.getEnvTag());
        response.setPasswordLogin(provider.supportsPasswordLogin());
        if (mode == AuthMode.SSO) {
            response.setSsoUrl(ssoProperties.getBaseUrl());
            response.setAppid(ssoProperties.getAppid());
        }
        return response;
    }

    public LoginResponse login(String username, String password) {
        return activeProvider().login(username, password);
    }

    public LoginResponse ssoCallback(String code) {
        return activeProvider().loginByCode(code);
    }

    public void changePassword(Long userId, String oldPassword, String newPassword) {
        activeProvider().changePassword(userId, oldPassword, newPassword);
    }

    public MeResponse me(Long userId) {
        if (authProperties.getMode() == AuthMode.NONE) {
            return anonymousMe();
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return AuthViews.me(user, userRoleService.roleCodesOf(userId));
    }

    /** 登出：JWT 加入内存黑名单直至其自然过期。 */
    public void logout(String rawToken) {
        try {
            var claims = tokenProvider.parse(rawToken);
            blacklist.block(rawToken, claims.getExpiration().getTime());
        } catch (BizException e) {
            // 已过期/非法 token 无需加入黑名单
            log.debug("登出忽略非法 token");
        }
    }

    private AuthProvider activeProvider() {
        AuthMode mode = authProperties.getMode();
        return providers.stream()
                .filter(provider -> provider.mode() == mode)
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_MODE_UNSUPPORTED, "未实现的认证模式: " + mode));
    }

    private MeResponse anonymousMe() {
        CurrentUser anonymous = providers.stream()
                .filter(provider -> provider.mode() == AuthMode.NONE)
                .map(AuthProvider::anonymousUser)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_MODE_UNSUPPORTED, "缺少免认证模式实现"));
        LoginResponse.UserView view = new LoginResponse.UserView();
        view.setId(anonymous.userId());
        view.setEmail(anonymous.email());
        view.setName("匿名管理员");
        MeResponse response = new MeResponse();
        response.setUser(view);
        response.setRoles(anonymous.roles());
        return response;
    }

}
