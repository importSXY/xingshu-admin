package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 登录方式下发（免登白名单）：前端据此渲染登录页（本地表单 + 多个外部身份源入口）。
 */
@Data
public class AuthConfigResponse {

    /** 认证模式：local / none */
    private String mode;

    /** 是否支持本地账号密码登录 */
    private boolean passwordLogin;

    /** 环境标签：TEST / PROD（顶栏徽章） */
    private String envTag;

    /** 页面已启用的外部身份源 */
    private List<ProviderOption> providers = new ArrayList<>();
}
