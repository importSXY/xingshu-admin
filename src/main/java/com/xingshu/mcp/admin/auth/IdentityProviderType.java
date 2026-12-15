package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;

/**
 * 身份源类型：local 为平台内置，其余为页面可配置的外部身份源。
 */
public enum IdentityProviderType {

    LOCAL,

    LDAP,

    OIDC,

    /** OAuth2 单点登录（授权码模式，无发现文档、无 id_token / JWKS） */
    OAUTH2;

    public static IdentityProviderType parse(String value) {
        if (value == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "身份源类型不能为空");
        }
        try {
            return IdentityProviderType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "不支持的身份源类型: " + value);
        }
    }
}
