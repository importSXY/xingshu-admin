package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.AuthConfigResponse;
import com.xingshu.mcp.admin.auth.dto.ChangePasswordRequest;
import com.xingshu.mcp.admin.auth.dto.LoginRequest;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.dto.MeResponse;
import com.xingshu.mcp.admin.auth.dto.SsoCallbackRequest;
import com.xingshu.mcp.admin.auth.dto.SsoConfigResponse;
import com.xingshu.mcp.admin.common.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 认证端点（03 篇 §2）：登录方式下发、账号密码登录、SSO 回调、会话与登出。
 *
 * <p>认证方式由 xingshu.auth.mode 决定，前端通过 GET /auth/config 获知当前方式。
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final SsoProperties ssoProperties;

    /** 免登白名单：健康检查。 */
    @GetMapping("/health")
    public Result<Map<String, Object>> health() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        data.put("service", "mcp-gateway-admin-service");
        return Result.ok(data);
    }

    /** 免登白名单：登录方式下发（mode / envTag / ssoUrl+appid，secret 永不下发）。 */
    @GetMapping("/auth/config")
    public Result<AuthConfigResponse> config() {
        return Result.ok(authService.config());
    }

    /** 免登白名单：账号密码登录（仅 local 模式）。 */
    @PostMapping("/auth/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return Result.ok(authService.login(request.getUsername(), request.getPassword()));
    }

    /** 免登白名单：前端路由 /sso/callback 拿到 code 后换取平台 token（仅 sso 模式）。 */
    @PostMapping("/auth/sso/callback")
    public Result<LoginResponse> ssoCallback(@Valid @RequestBody SsoCallbackRequest request) {
        return Result.ok(authService.ssoCallback(request.getCode()));
    }

    /** 免登白名单：只读下发 ssoUrl + appid + envTag，secret 永不下发。 */
    @GetMapping("/auth/sso-config")
    public Result<SsoConfigResponse> ssoConfig() {
        return Result.ok(new SsoConfigResponse(ssoProperties.getBaseUrl(), ssoProperties.getAppid(),
                ssoProperties.getEnvTag()));
    }

    /** 当前会话：{ user, roles }（前端路由守卫依赖角色）。 */
    @GetMapping("/auth/me")
    public Result<MeResponse> me() {
        return Result.ok(authService.me(SecurityUtils.currentUser().userId()));
    }

    /** 修改密码（local 模式）。 */
    @PostMapping("/auth/password")
    public Result<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(SecurityUtils.currentUser().userId(),
                request.getOldPassword(), request.getNewPassword());
        return Result.ok();
    }

    @PostMapping("/auth/logout")
    public Result<Void> logout(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith("Bearer ")) {
            authService.logout(header.substring(7));
        }
        return Result.ok();
    }
}
