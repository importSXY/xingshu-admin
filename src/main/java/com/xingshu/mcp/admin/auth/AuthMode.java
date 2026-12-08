package com.xingshu.mcp.admin.auth;

/**
 * 认证模式（xingshu.auth.mode / 环境变量 AUTH_MODE）。
 *
 * <ul>
 *   <li>{@link #LOCAL}：平台账号密码登录（默认），账号由管理员创建、BCrypt 存储</li>
 *   <li>{@link #NONE}：关闭认证，仅限本地体验/内网演示，切勿用于生产</li>
 * </ul>
 */
public enum AuthMode {

    LOCAL,

    NONE

}
