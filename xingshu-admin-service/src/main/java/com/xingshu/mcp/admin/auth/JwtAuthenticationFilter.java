package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * JWT 会话过滤器：解析 Bearer Token → 注入 SecurityContext；滑动续期经响应头下发新 Token。
 *
 * <p>会话角色以数据库为准（每次请求按 userId 刷新），令牌内 roles 仅作降级兜底，
 * 因此管理员调整角色或停用账号后立即生效，无需等待令牌过期。
 *
 * <p>NONE 模式下不解析票据，直接以匿名管理员身份放行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /** 滑动续期响应头（前端 axios 拦截器读取并替换本地 token） */
    public static final String REFRESH_HEADER = "X-Refresh-Token";

    private final JwtTokenProvider tokenProvider;
    private final JwtTokenBlacklist blacklist;
    private final AuthProperties authProperties;
    private final NoneAuthProvider noneAuthProvider;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // 免认证模式：无视任何票据，固定以匿名管理员身份执行
        if (authProperties.getMode() == AuthMode.NONE) {
            authenticate(noneAuthProvider.anonymousUser());
            chain.doFilter(request, response);
            return;
        }

        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (!StringUtils.hasText(header) || !header.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }
        String token = header.substring(7);
        try {
            if (blacklist.isBlocked(token)) {
                throw new IllegalStateException("blocked");
            }
            Claims claims = tokenProvider.parse(token);
            CurrentUser user = resolveCurrentUser(tokenProvider.toCurrentUser(claims));
            authenticate(user);

            // 滑动续期：剩余寿命不足一半时签发新 token
            if (tokenProvider.shouldRenew(claims)) {
                String renewed = tokenProvider.generate(user.userId(), user.email(), user.roles());
                response.setHeader(REFRESH_HEADER, renewed);
            }
        } catch (Exception e) {
            SecurityContextHolder.clearContext();
            writeUnauthorized(response);
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * 以数据库为准刷新会话身份：令牌内 roles 仅在数据库不可用时兜底。
     * 这样管理员调整角色后立即生效，不必等旧 token（最长 8h）过期。
     *
     * <p>用户被删除或停用时抛出异常，由调用方统一回 401。
     */
    private CurrentUser resolveCurrentUser(CurrentUser tokenUser) {
        User dbUser;
        try {
            dbUser = userMapper.selectById(tokenUser.userId());
        } catch (Exception e) {
            log.warn("会话角色刷新失败，回退令牌内角色: userId={}, reason={}", tokenUser.userId(), e.toString());
            return tokenUser;
        }
        if (dbUser == null) {
            throw new IllegalStateException("user-not-found");
        }
        if ("DISABLED".equalsIgnoreCase(dbUser.getStatus())) {
            throw new IllegalStateException("user-disabled");
        }
        List<String> roles;
        try {
            roles = userRoleService.roleCodesOf(dbUser.getId());
        } catch (Exception e) {
            log.warn("会话角色读取失败，回退令牌内角色: userId={}, reason={}", tokenUser.userId(), e.toString());
            return tokenUser;
        }
        if (roles.isEmpty()) {
            // 角色行缺失（历史数据）时保留令牌角色，避免全员被降级为无权限
            return tokenUser;
        }
        return new CurrentUser(dbUser.getId(), dbUser.getEmail(), roles);
    }

    private void authenticate(CurrentUser user) {
        List<SimpleGrantedAuthority> authorities = user.roles().stream()
                .map(r -> new SimpleGrantedAuthority("ROLE_" + r.toUpperCase()))
                .toList();
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(user, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(
                Result.error(ErrorCode.UNAUTHORIZED.getCode(), ErrorCode.UNAUTHORIZED.getDefaultMessage())));
    }
}
