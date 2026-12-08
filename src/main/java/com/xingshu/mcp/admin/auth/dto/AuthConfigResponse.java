package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

/**
 * 登录方式下发（免登白名单）：前端据此渲染登录页。
 */
@Data
public class AuthConfigResponse {

    /** 认证模式：local / none */
    private String mode;

    /** 是否支持账号密码登录 */
    private boolean passwordLogin;

    /** 环境标签：TEST / PROD（顶栏徽章） */
    private String envTag;
}
