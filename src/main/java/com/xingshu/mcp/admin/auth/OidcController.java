package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.dto.OidcExchangeRequest;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.identity.OidcConfig;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * OIDC 单点登录端点（免登白名单 /api/v1/auth/oidc/**）：
 * authorize 302 到 IdP → callback 处理回调并回跳前端登录页携带一次性 ticket →
 * exchange 换取平台 JWT。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/auth/oidc")
@RequiredArgsConstructor
public class OidcController {

    private final OidcLoginService oidcLoginService;
    private final IdentityProviderRegistry registry;
    private final IdentityProviderConfigSupport configSupport;
    private final AuthProperties authProperties;

    @GetMapping("/{code}/authorize")
    public ResponseEntity<Void> authorize(@PathVariable("code") String providerCode, HttpServletRequest request) {
        try {
            IdentityProvider provider = requireOidcProvider(providerCode);
            String redirectUri = redirectUri(provider, providerCode, request);
            String authorizeUrl = oidcLoginService.buildAuthorizeUrl(provider, redirectUri);
            return redirect(authorizeUrl);
        } catch (Exception e) {
            log.warn("发起 OIDC 授权失败: provider={}, reason={}", providerCode, e.getMessage());
            return redirectToLoginError(request, e.getMessage());
        }
    }

    @GetMapping("/{code}/callback")
    public ResponseEntity<Void> callback(@PathVariable("code") String providerCode,
                                         @RequestParam(value = "code", required = false) String code,
                                         @RequestParam(value = "state", required = false) String state,
                                         @RequestParam(value = "error", required = false) String error,
                                         @RequestParam(value = "error_description", required = false) String errorDescription,
                                         HttpServletRequest request) {
        if (StringUtils.hasText(error)) {
            log.warn("IdP 回调返回错误: provider={}, error={}, desc={}", providerCode, error, errorDescription);
            return redirectToLoginError(request, "身份源返回错误: " + error
                    + (StringUtils.hasText(errorDescription) ? "（" + errorDescription + "）" : ""));
        }
        try {
            IdentityProvider provider = requireOidcProvider(providerCode);
            String redirectUri = redirectUri(provider, providerCode, request);
            String ticket = oidcLoginService.handleCallback(provider, code, state, redirectUri);
            String target = loginPageUrl(request) + (loginPageUrl(request).contains("?") ? "&" : "?")
                    + "ticket=" + urlEncode(ticket);
            return redirect(target);
        } catch (Exception e) {
            log.warn("处理 OIDC 回调失败: provider={}, reason={}", providerCode, e.getMessage());
            return redirectToLoginError(request, e.getMessage());
        }
    }

    @PostMapping("/exchange")
    public Result<LoginResponse> exchange(@Valid @RequestBody OidcExchangeRequest request) {
        return Result.ok(oidcLoginService.exchange(request.getTicket()));
    }

    private IdentityProvider requireOidcProvider(String providerCode) {
        IdentityProvider provider = registry.findEnabledByCode(providerCode)
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_PROVIDER_NOT_FOUND,
                        "身份源 " + providerCode + " 不存在或未启用"));
        if (!IdentityProviderType.OIDC.name().equalsIgnoreCase(provider.getType())) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_NOT_FOUND,
                    "身份源 " + providerCode + " 类型为 " + provider.getType() + "，OIDC 登录入口仅支持 OIDC 类型");
        }
        return provider;
    }

    private String redirectUri(IdentityProvider provider, String providerCode, HttpServletRequest request) {
        OidcConfig cfg = configSupport.oidcConfig(provider);
        if (StringUtils.hasText(cfg.getRedirectUri())) {
            return cfg.getRedirectUri().trim();
        }
        return publicBase(request) + "/api/v1/auth/oidc/" + providerCode + "/callback";
    }

    private String publicBase(HttpServletRequest request) {
        if (StringUtils.hasText(authProperties.getPublicBaseUrl())) {
            return trimSlash(authProperties.getPublicBaseUrl().trim());
        }
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
        String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
        return scheme + "://" + host + (defaultPort ? "" : ":" + port) + trimSlash(contextPath);
    }

    private String loginPageUrl(HttpServletRequest request) {
        if (StringUtils.hasText(authProperties.getLoginPageUrl())) {
            return authProperties.getLoginPageUrl().trim();
        }
        return publicBase(request) + "/login";
    }

    private String trimSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private ResponseEntity<Void> redirect(String target) {
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "非法的重定向地址");
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
    }

    private ResponseEntity<Void> redirectToLoginError(HttpServletRequest request, String message) {
        String base = loginPageUrl(request);
        String target = base + (base.contains("?") ? "&" : "?") + "ssoError="
                + urlEncode(StringUtils.hasText(message) ? message : "单点登录失败，请稍后重试");
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
