package com.xingshu.mcp.admin.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台用户（SSO 自动建档）。
 */
@Data
@TableName("users")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** SSO 唯一标识 / 本地登录邮箱 */
    private String email;

    /** 本地登录名（local 模式），SSO 用户为空 */
    private String username;

    /** 本地登录密码（BCrypt），SSO 用户为空；永不对外下发 */
    private String passwordHash;

    private String emplId;

    private String name;

    private String department;

    /** ACTIVE / DISABLED */
    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime lastLoginAt;
}
