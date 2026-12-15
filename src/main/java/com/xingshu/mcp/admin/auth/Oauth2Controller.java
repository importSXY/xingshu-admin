package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.identity.Oauth2Config;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * OAuth2 单点登录（授权码模式）端点（免登白名单 /api/v1/auth/oauth2/**）：
 * authorize 302 到 SSO → callback 换 token / 用户信息并回跳登录页携带一次性 ticket。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/auth/oauth2")
@RequiredArgsConstructor
public class Oauth2Controller {

    private final Oauth2LoginService oauth2LoginService;
    private final IdentityProviderRegistry registry;
    private final IdentityProviderConfigSupport configSupport;
    private final AuthProperties authProperties;

    @GetMapping("/{code}/authorize")
    public ResponseEntity<Void> authorize(@PathVariable("code") String providerCode, HttpServletRequest request) {
        try {
            IdentityProvider provider = requireProvider(providerCode);
            String redirectUri = redirectUri(provider, providerCode, request);
            String loginPage = resolveLoginPageUrl(request, true);
            String authorizeUrl = oauth2LoginService.buildAuthorizeUrl(provider, redirectUri, loginPage);
            return redirect(authorizeUrl);
        } catch (Exception e) {
            log.warn("发起 OAuth2 授权失败: provider={}, reason={}", providerCode, e.getMessage());
            return redirectToLoginError(resolveLoginPageUrl(request, true), e.getMessage());
        }
    }

    @GetMapping("/{code}/callback")
    public ResponseEntity<Void> callback(@PathVariable("code") String providerCode,
                                         @RequestParam(value = "code", required = false) String code,
                                         @RequestParam(value = "state", required = false) String state,
                                         @RequestParam(value = "error", required = false) String error,
                                         @RequestParam(value = "error_description", required = false) String errorDescription,
                                         HttpServletRequest request) {
        // 回调由 SSO 域跳转而来，Referer 已不是前端页面；优先使用发起授权时记录的前端登录页
        String loginPage = resolveLoginPageUrl(request, false);
        if (StringUtils.hasText(error)) {
            log.warn("OAuth2 回调返回错误: provider={}, error={}, desc={}", providerCode, error, errorDescription);
            return redirectToLoginError(loginPage, "身份源返回错误: " + error
                    + (StringUtils.hasText(errorDescription) ? "（" + errorDescription + "）" : ""));
        }
        try {
            IdentityProvider provider = requireProvider(providerCode);
            String storedLoginPage = oauth2LoginService.loginPageUrlFromState(provider.getId(), state);
            if (StringUtils.hasText(storedLoginPage)) {
                loginPage = storedLoginPage;
            }
            String ticket = oauth2LoginService.handleCallback(provider, code, state);
            String target = loginPage + (loginPage.contains("?") ? "&" : "?")
                    + "ticket=" + urlEncode(ticket);
            return redirect(target);
        } catch (Exception e) {
            log.warn("处理 OAuth2 回调失败: provider={}, reason={}", providerCode, e.getMessage());
            return redirectToLoginError(loginPage, e.getMessage());
        }
    }

    private IdentityProvider requireProvider(String providerCode) {
        IdentityProvider provider = registry.findEnabledByCode(providerCode)
                .orElseThrow(() -> new BizException(ErrorCode.AUTH_PROVIDER_NOT_FOUND,
                        "身份源 " + providerCode + " 不存在或未启用"));
        if (!IdentityProviderType.OAUTH2.name().equalsIgnoreCase(provider.getType())) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_NOT_FOUND,
                    "身份源 " + providerCode + " 类型为 " + provider.getType() + "，OAuth2 登录入口仅支持 OAUTH2 类型");
        }
        return provider;
    }

    private String redirectUri(IdentityProvider provider, String providerCode, HttpServletRequest request) {
        Oauth2Config cfg = configSupport.oauth2Config(provider);
        if (StringUtils.hasText(cfg.getRedirectUri())) {
            return cfg.getRedirectUri().trim();
        }
        return publicBase(request) + "/api/v1/auth/oauth2/" + providerCode + "/callback";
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

    /**
     * 解析前端登录页地址：配置了 AUTH_LOGIN_PAGE_URL 则优先使用；
     * authorize 阶段未配置时可从浏览器 Referer/Origin 推断前端 origin，避免回跳到后端端口。
     */
    private String resolveLoginPageUrl(HttpServletRequest request, boolean useBrowserOrigin) {
        if (StringUtils.hasText(authProperties.getLoginPageUrl())) {
            return authProperties.getLoginPageUrl().trim();
        }
        if (useBrowserOrigin) {
            String origin = originOf(request.getHeader("Referer"));
            if (origin == null) {
                origin = originOf(request.getHeader("Origin"));
            }
            if (origin != null) {
                return origin + "/login";
            }
        }
        return loginPageUrl(request);
    }

    private String originOf(String url) {
        if (!StringUtils.hasText(url)) {
            return null;
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return null;
            }
            if (!StringUtils.hasText(uri.getHost())) {
                return null;
            }
            int port = uri.getPort();
            boolean defaultPort = ("http".equalsIgnoreCase(scheme) && port == 80)
                    || ("https".equalsIgnoreCase(scheme) && port == 443);
            return scheme.toLowerCase() + "://" + uri.getHost() + (port <= 0 || defaultPort ? "" : ":" + port);
        } catch (Exception e) {
            return null;
        }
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

    private ResponseEntity<Void> redirectToLoginError(String loginPage, String message) {
        String base = loginPage;
        String target = base + (base.contains("?") ? "&" : "?") + "ssoError="
                + urlEncode(StringUtils.hasText(message) ? message : "单点登录失败，请稍后重试");
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(target)).build();
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
