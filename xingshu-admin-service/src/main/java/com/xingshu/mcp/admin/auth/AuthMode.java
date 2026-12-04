package com.xingshu.mcp.admin.auth;

/**
 * 认证模式（xingshu.auth.mode / 环境变量 AUTH_MODE）。
 *
 * <ul>
 *   <li>{@link #LOCAL}：平台账号密码登录，开箱即用，无需外部认证服务</li>
 *   <li>{@link #SSO}：外部 OAuth2.0 授权码模式（原有公司 SSO 链路）</li>
 *   <li>{@link #NONE}：关闭认证，仅限本地体验/内网演示，切勿用于生产</li>
 * </ul>
 */
public enum AuthMode {

    LOCAL,

    SSO,

    NONE

}
