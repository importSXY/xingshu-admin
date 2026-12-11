package com.xingshu.mcp.admin.tenant.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.auth.AuthResponses;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.service.InstanceTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 网关 → 管理端内部接口的令牌校验（{@code /internal/**}）。
 *
 * <p>令牌由各网关在自身配置文件里自定义，管理端按实例登记，所以请求头只有令牌、没有来源标识：
 * 校验方式是「与全部实例令牌指纹比对，任一命中即放行」，从而一套管理端能接收多把不同令牌的网关上报。
 * 库中没有任何令牌时一律拒绝（fail-closed），避免内部接口裸奔。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalTokenFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Internal-Token";

    private final ObjectMapper objectMapper;
    private final InstanceTokenService tokenService;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String provided = request.getHeader(HEADER);
        if (!StringUtils.hasText(provided) || !tokenService.matches(provided)) {
            log.warn("内部调用令牌校验失败: remote={}, uri={}", request.getRemoteAddr(), request.getRequestURI());
            AuthResponses.write(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                    ErrorCode.UNAUTHORIZED);
            return;
        }
        filterChain.doFilter(request, response);
    }
}
