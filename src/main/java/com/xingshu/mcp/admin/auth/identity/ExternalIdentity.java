package com.xingshu.mcp.admin.auth.identity;

/**
 * 外部认证成功后解析出的身份信息，供 {@code IdentityResolver} 绑定/建档。
 */
public record ExternalIdentity(
        String externalId,
        String username,
        String email,
        String name
) {
}
