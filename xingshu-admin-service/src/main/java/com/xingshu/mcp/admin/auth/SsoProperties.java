package com.xingshu.mcp.admin.auth;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 公司 SSO 配置（凭据经环境变量注入，secret 永不下发前端）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xingshu.sso")
public class SsoProperties {

    /** 如 https://sso.example.com */
    private String baseUrl;

    private String appid;

    private String clientSecret;

    /** 环境标签（TEST/PROD），顶栏环境徽章展示用 */
    private String envTag = "TEST";
}
