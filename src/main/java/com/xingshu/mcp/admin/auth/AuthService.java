package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.AuthConfigResponse;
import com.xingshu.mcp.admin.auth.dto.LoginRequest;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.dto.MeResponse;
import com.xingshu.mcp.admin.auth.dto.ProviderOption;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.identity.ExternalIdentity;
import com.xingshu.mcp.admin.auth.identity.LdapConfig;
import com.xingshu.mcp.admin.common.AppProperties;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 认证门面：按 xingshu.auth.mode 路由到对应 {@link AuthProvider}，并对外提供会话相关能力。
 *
 * <p>会话票据统一为平台 JWT（HS256），与认证方式解耦：切换 LOCAL / NONE 不影响下游鉴权逻辑。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final List<AuthProvider> providers;
    private final AuthProperties authProperties;
    private final AppProperties appProperties;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final JwtTokenProvider tokenProvider;
    private final JwtTokenBlacklist blacklist;
    private final IdentityProviderRegistry providerRegistry;
    private final IdentityProviderConfigSupport configSupport;
    private final LdapAuthService ldapAuthService;
    private final IdentityResolver identityResolver;

    /** 登录方式下发（免登白名单）：前端据此渲染登录页（本地表单 + 已启用的 SSO/LDAP 入口）。 */
    public AuthConfigResponse config() {
        AuthConfigResponse response = new AuthConfigResponse();
        response.setMode(authProperties.getMode().name().toLowerCase(Locale.ROOT));
        response.setEnvTag(appProperties.getEnvTag());
        response.setPasswordLogin(activeProvider().supportsPasswordLogin());
        if (authProperties.getMode() != AuthMode.NONE) {
            List<ProviderOption> options = new ArrayList<>();
            for (IdentityProvider provider : providerRegistry.listEnabled()) {
                ProviderOption option = new ProviderOption();
                option.setId(provider.getId());
                option.setCode(provider.getCode());
                option.setName(provider.getName());
                option.setType(provider.getType());
                option.setLoginType(IdentityProviderType.OIDC.name().equalsIgnoreCase(provider.getType())
                        || IdentityProviderType.OAUTH2.name().equalsIgnoreCase(provider.getType())
                        ? "redirect" : "password");
                options.add(option);
            }
            response.setProviders(options);
        }
        return response;
    }

    public LoginResponse login(String username, String password) {
        return activeProvider().login(username, password);
    }

    /**
     * 统一登录入口：不传 providerId 走当前模式的本地认证；
     * 传入时按页面配置的身份源路由（LDAP 走 bind 校验，OIDC 需走授权码流程）。
     */
    public LoginResponse login(LoginRequest request) {
        if (request.getProviderId() == null) {
            return login(request.getUsername(), request.getPassword());
        }
        IdentityProvider provider = providerRegistry.findEnabledById(request.getProviderId())
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_PROVIDER_NOT_FOUND));
        IdentityProviderType type = IdentityProviderType.parse(provider.getType());
        if (type == IdentityProviderType.LDAP) {
            LdapConfig cfg = configSupport.ldapConfig(provider);
            ExternalIdentity ext = ldapAuthService.authenticate(cfg, request.getUsername(), request.getPassword());
            return identityResolver.login(provider, ext, configSupport.ldapPolicy(cfg));
        }
        throw new BizException(ErrorCode.AUTH_MODE_UNSUPPORTED, "该身份源请通过页面的单点登录入口访问");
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
