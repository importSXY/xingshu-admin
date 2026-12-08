package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

import java.util.List;

/**
 * 当前会话信息：{ user, roles }，与 LoginResponse 的用户/角色部分同构。
 */
@Data
public class MeResponse {

    private LoginResponse.UserView user;

    private List<String> roles;
}
