package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

import java.util.List;

/**
 * 登录响应：平台 JWT + 用户信息 + 角色。
 */
@Data
public class LoginResponse {

    /** 平台会话 JWT */
    private String token;

    private UserView user;

    private List<String> roles;

    @Data
    public static class UserView {
        private Long id;
        private String email;
        private String name;
        /** 是否设置了本地密码；外部身份源自动建档用户为 false */
        private boolean hasPassword;
    }
}
