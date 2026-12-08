package com.xingshu.mcp.admin.tenant.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.auth.AuthResponses;
import com.xingshu.mcp.admin.common.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 网关 → 管理端内部接口的共享令牌校验（{@code /internal/**}）。
 *
 * <p>不依赖 JWT：网关侧没有平台账号，只用部署时约定的 {@code xingshu.gateway.internal-token}。
 * 未配置令牌时一律拒绝（fail-closed），避免误把内部接口裸奔到公网。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalTokenFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Internal-Token";

    private final ObjectMapper objectMapper;

    @Value("${xingshu.gateway.internal-token:}")
    private String internalToken;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!StringUtils.hasText(internalToken)) {
            log.warn("收到内部调用但未配置 xingshu.gateway.internal-token，已拒绝: {}", request.getRequestURI());
            AuthResponses.write(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                    ErrorCode.UNAUTHORIZED);
            return;
        }
        String provided = request.getHeader(HEADER);
        if (provided == null || !MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8), internalToken.getBytes(StandardCharsets.UTF_8))) {
            log.warn("内部令牌不匹配: remote={}, uri={}", request.getRemoteAddr(), request.getRequestURI());
            AuthResponses.write(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                    ErrorCode.UNAUTHORIZED);
            return;
        }
        filterChain.doFilter(request, response);
    }
}
