package com.xingshu.mcp.admin.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台用户与外部身份（OIDC sub / LDAP entryUUID）的绑定关系。
 */
@Data
@TableName("user_identities")
public class UserIdentity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long providerId;

    /** 外部身份稳定标识：OIDC sub / LDAP entryUUID（缺省回退 DN） */
    private String externalId;

    private String externalUsername;

    private String externalEmail;

    private LocalDateTime createdAt;

    private LocalDateTime lastLoginAt;
}
