package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfigurationSource;

import jakarta.servlet.http.HttpServletResponse;

/**
 * 安全过滤链：无状态 JWT；白名单仅健康检查与登录相关端点；
 * 方法级 RBAC 由 @EnableMethodSecurity + @PreAuthorize 实现。
 *
 * <p>NONE 模式下全量放行（仅限本地体验），启动时打印告警。
 */
@Slf4j
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final AuthProperties authProperties;
    /** 复用 Spring 容器内的 ObjectMapper，保证与全局 JSON 配置一致。 */
    private final ObjectMapper objectMapper;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   CorsConfigurationSource corsConfigurationSource) throws Exception {
        http.csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        if (authProperties.getMode() == AuthMode.NONE) {
            log.warn("认证模式为 none：全部接口无需登录即可访问，仅可用于本地体验或内网演示");
            http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        } else {
            http.authorizeHttpRequests(auth -> auth
                    .requestMatchers("/api/v1/health",
                            "/api/v1/auth/config",
                            "/api/v1/auth/login",
                            // SSO：authorize / callback / ticket 换取免登
                            "/api/v1/auth/oidc/**",
                            "/api/v1/auth/oauth2/**").permitAll()
                    // 网关内部上报：由 InternalTokenFilter 用实例令牌校验，不走 JWT
                    .requestMatchers("/internal/**").permitAll()
                    .anyRequest().authenticated());
        }

        http.exceptionHandling(eh -> eh
                        .authenticationEntryPoint((req, res, ex) ->
                                AuthResponses.write(res, objectMapper,
                                        HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((req, res, ex) ->
                                AuthResponses.write(res, objectMapper,
                                        HttpServletResponse.SC_FORBIDDEN, ErrorCode.FORBIDDEN)))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** 本地账号密码模式使用 BCrypt 存储密码。 */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
