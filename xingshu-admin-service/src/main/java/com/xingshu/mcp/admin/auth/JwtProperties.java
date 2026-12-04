package com.xingshu.mcp.admin.auth;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 平台会话 JWT 配置（HS256）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xingshu.jwt")
public class JwtProperties {

    /** HS256 密钥，要求 >= 32 字节 */
    private String secret;

    private int ttlHours = 8;
}
