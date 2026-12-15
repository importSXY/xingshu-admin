package com.xingshu.mcp.admin.auth;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 认证配置（xingshu.auth.*）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xingshu.auth")
public class AuthProperties {

    /** 认证模式，默认本地账号密码登录。 */
    private AuthMode mode = AuthMode.LOCAL;

    /** 平台对外访问基地址（用于拼接 OIDC redirect_uri），如 http://localhost:5173；留空时按请求地址推导。 */
    private String publicBaseUrl;

    /** SPA 登录页完整地址（OIDC 回调跳转目标），如 http://localhost:5173/login；留空时按请求根路径 + /login 推导。 */
    private String loginPageUrl;

    /** 引导管理员：LOCAL 模式下首次启动自动创建，已存在同名账号则跳过。 */
    private Bootstrap bootstrap = new Bootstrap();

    @Data
    public static class Bootstrap {

        /** 是否自动创建引导管理员，生产建议创建后置 false。 */
        private boolean enabled = true;

        private String username = "admin";

        /** 不设代码级默认口令：dev 值见 application-dev.yml，prod 必须经环境变量注入。 */
        private String password;

        private String email = "admin@local";

        private String displayName = "系统管理员";

    }

}
