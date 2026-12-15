package com.xingshu.mcp.admin.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 外部身份源配置（LDAP / OIDC），由管理员在「系统设置 → 登录与认证」页面维护。
 *
 * <p>非敏感配置以 JSON 存 {@code configJson}；敏感凭据（clientSecret / bindPassword）
 * 经 {@code CryptoUtils} AES-256-GCM 加密后存 {@code secretCipher}，永不回显明文。</p>
 */
@Data
@TableName("identity_providers")
public class IdentityProvider {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 身份源标识（回调 URL 用） */
    private String code;

    /** 展示名称（登录页按钮/下拉文案） */
    private String name;

    /** LDAP / OIDC */
    private String type;

    /** 是否启用 */
    private Boolean enabled;

    private Integer sortOrder;

    /** 非敏感配置 JSON */
    private String configJson;

    /** 敏感凭据密文 */
    private String secretCipher;

    /** 敏感凭据掩码指纹 */
    private String secretHint;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
