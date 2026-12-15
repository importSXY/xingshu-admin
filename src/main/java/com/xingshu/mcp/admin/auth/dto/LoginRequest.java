package com.xingshu.mcp.admin.auth.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 账号密码登录请求：不传 providerId 时走平台本地账号，传入时走对应 LDAP/AD 身份源。
 */
@Data
public class LoginRequest {

    @NotBlank(message = "用户名不能为空")
    private String username;

    @NotBlank(message = "密码不能为空")
    private String password;

    /** 外部身份源 ID（LDAP / AD）；为空表示本地账号登录 */
    private Long providerId;
}
