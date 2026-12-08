package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.AuthConfigResponse;
import com.xingshu.mcp.admin.auth.dto.ChangePasswordRequest;
import com.xingshu.mcp.admin.auth.dto.LoginRequest;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.dto.MeResponse;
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
 * 认证端点（03 篇 §2）：登录方式下发、账号密码登录、会话与登出。
 *
 * <p>认证方式由 xingshu.auth.mode 决定，前端通过 GET /auth/config 获知当前方式。
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /** 免登白名单：健康检查。 */
    @GetMapping("/health")
    public Result<Map<String, Object>> health() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        data.put("service", "mcp-gateway-admin-service");
        return Result.ok(data);
    }

    /** 免登白名单：登录方式下发（mode / passwordLogin / envTag）。 */
    @GetMapping("/auth/config")
    public Result<AuthConfigResponse> config() {
        return Result.ok(authService.config());
    }

    /** 免登白名单：账号密码登录（仅 local 模式）。 */
    @PostMapping("/auth/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return Result.ok(authService.login(request.getUsername(), request.getPassword()));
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
