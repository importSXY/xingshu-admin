package com.xingshu.mcp.admin.common;

import com.xingshu.mcp.admin.auth.AuthMode;
import com.xingshu.mcp.admin.auth.AuthProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 启动期安全守卫：识别仍在使用的 dev 弱密钥。
 *
 * <p>策略（方案 B+）：
 * <ul>
 *   <li>{@code prod} profile：任一项为空白、短于要求或仍等于 dev 弱值 → <b>拒绝启动</b>，
 *       避免「配置漏了但服务照常起来」的静默降级；</li>
 *   <li>非 prod（默认 dev）：打印醒目告警横幅，保留本地一键体验。</li>
 * </ul>
 *
 * <p>基础 application.yml 不再提供这些密钥的默认值，dev 弱值仅存在于 application-dev.yml。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityStartupGuard {

    /** 与 application-dev.yml 保持一致的 dev 弱值，用于识别「尚未替换」。 */
    private static final String DEV_JWT_SECRET = "dev-only-insecure-jwt-secret-please-override-32bytes";
    private static final String DEV_INTERNAL_TOKEN = "dev-internal-token";
    private static final String DEV_AES_KEY = "dev-only-insecure-yapi-aes-key";
    private static final String DEV_BOOTSTRAP_PASSWORD = "admin123456";
    private static final String DEV_MYSQL_PASSWORD = "root";
    private static final String DEV_NACOS_PASSWORD = "nacos";

    private static final int MIN_JWT_SECRET_BYTES = 32;

    private final Environment environment;
    private final AuthProperties authProperties;

    @PostConstruct
    void verify() {
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));

        String jwtSecret = environment.getProperty("xingshu.jwt.secret", "");
        String internalToken = environment.getProperty("xingshu.gateway.internal-token", "");
        String aesKey = environment.getProperty("xingshu.yapi.aes-key", "");

        List<String> insecure = new ArrayList<>();
        if (!StringUtils.hasText(jwtSecret)) {
            insecure.add("xingshu.jwt.secret（JWT_SECRET）为空");
        } else if (DEV_JWT_SECRET.equals(jwtSecret)) {
            insecure.add("xingshu.jwt.secret（JWT_SECRET）仍是 dev 弱密钥");
        } else if (jwtSecret.getBytes(StandardCharsets.UTF_8).length < MIN_JWT_SECRET_BYTES) {
            insecure.add("xingshu.jwt.secret（JWT_SECRET）短于 " + MIN_JWT_SECRET_BYTES + " 字节");
        }
        if (!StringUtils.hasText(internalToken)) {
            insecure.add("xingshu.gateway.internal-token（GATEWAY_INTERNAL_TOKEN）为空");
        } else if (DEV_INTERNAL_TOKEN.equals(internalToken)) {
            insecure.add("xingshu.gateway.internal-token（GATEWAY_INTERNAL_TOKEN）仍是 dev 弱令牌");
        }
        if (!StringUtils.hasText(aesKey)) {
            insecure.add("xingshu.yapi.aes-key（YAPI_AES_KEY）为空");
        } else if (DEV_AES_KEY.equals(aesKey)) {
            insecure.add("xingshu.yapi.aes-key（YAPI_AES_KEY）仍是 dev 弱密钥");
        }
        String mysqlPassword = environment.getProperty("spring.datasource.password", "");
        if (!StringUtils.hasText(mysqlPassword)) {
            insecure.add("spring.datasource.password（MYSQL_PASSWORD）为空");
        } else if (DEV_MYSQL_PASSWORD.equals(mysqlPassword)) {
            insecure.add("spring.datasource.password（MYSQL_PASSWORD）仍是 root");
        }
        String nacosPassword = environment.getProperty("xingshu.nacos.password", "");
        if (!StringUtils.hasText(nacosPassword)) {
            insecure.add("xingshu.nacos.password（NACOS_PASSWORD）为空");
        } else if (DEV_NACOS_PASSWORD.equals(nacosPassword)) {
            insecure.add("xingshu.nacos.password（NACOS_PASSWORD）仍是 nacos");
        }
        String corsOrigins = environment.getProperty("xingshu.cors.allowed-origins", "");
        if (Arrays.stream(corsOrigins.split(",")).map(String::trim).anyMatch("*"::equals)) {
            insecure.add("xingshu.cors.allowed-origins（CORS_ALLOWED_ORIGINS）含通配符 *");
        }
        if (authProperties.getBootstrap().isEnabled()) {
            String bootstrapPassword = authProperties.getBootstrap().getPassword();
            if (!StringUtils.hasText(bootstrapPassword)) {
                insecure.add("xingshu.auth.bootstrap.password（BOOTSTRAP_ADMIN_PASSWORD）为空");
            } else if (DEV_BOOTSTRAP_PASSWORD.equals(bootstrapPassword)) {
                insecure.add("xingshu.auth.bootstrap.password（BOOTSTRAP_ADMIN_PASSWORD）仍是默认密码 admin123456");
            }
        }

        if (prod) {
            if (authProperties.getMode() == AuthMode.NONE) {
                insecure.add("xingshu.auth.mode=AUTH_MODE=none（prod 下等于无鉴权）");
            }
            if (!insecure.isEmpty()) {
                throw new IllegalStateException("""
                        生产环境启动被拒绝：检测到不安全的默认配置。
                          - %s
                        处理方式：通过环境变量注入强随机值后重启，例如
                          JWT_SECRET=$(openssl rand -base64 32)
                          MCP_GATEWAY_INTERNAL_TOKEN=$(openssl rand -hex 24)
                          YAPI_AES_KEY=$(openssl rand -base64 32)
                          BOOTSTRAP_ADMIN_PASSWORD=<首次登录后立即修改>
                        本地体验请使用 dev profile（默认），不要在生产开启 none 模式。""".formatted(String.join("\n  - ", insecure)));
            }
            return;
        }

        if (!insecure.isEmpty()) {
            log.warn("""

                    ============================================================
                      安全提示：检测到 dev 默认配置，仅可用于本地开发
                    ------------------------------------------------------------
                      {}
                    ------------------------------------------------------------
                      公网部署前请使用 prod profile 并通过环境变量注入真实密钥，
                      否则任何人都能伪造管理员会话或调用网关内部接口。
                    ============================================================""",
                    String.join("\n  - ", insecure));
        }
    }
}
