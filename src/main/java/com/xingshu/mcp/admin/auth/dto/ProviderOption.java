package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

/**
 * 登录页可用的外部身份源入口。
 */
@Data
public class ProviderOption {

    private Long id;
    private String code;
    private String name;
    /** LDAP / OIDC */
    private String type;
    /** password：登录页账号密码表单选择该身份源；redirect：点击跳转 IdP 授权 */
    private String loginType;
}
