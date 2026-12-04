package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

/**
 * 登录方式下发（免登白名单）：secret 永不下发。
 */
@Data
public class AuthConfigResponse {

    /** 认证模式：local / sso / none */
    private String mode;

    /** 是否支持账号密码登录 */
    private boolean passwordLogin;

    /** 环境标签：TEST / PROD（顶栏徽章） */
    private String envTag;

    /** SSO 授权页地址（仅 sso 模式下发） */
    private String ssoUrl;

    /** SSO 应用标识（仅 sso 模式下发） */
    private String appid;
}
