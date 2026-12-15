package com.xingshu.mcp.admin.auth.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 身份源新增/编辑请求。
 */
@Data
public class IdentityProviderRequest {

    /** 仅连通性测试时使用：已有身份源可只传 id 避免重复填写密文 */
    private Long id;

    @NotBlank(message = "标识不能为空")
    private String code;

    @NotBlank(message = "名称不能为空")
    private String name;

    /** LDAP / OIDC */
    @NotBlank(message = "类型不能为空")
    private String type;

    private Boolean enabled = true;

    private Integer sortOrder = 0;

    /** 非敏感配置（结构见 OidcConfig / LdapConfig） */
    private Map<String, Object> config = new LinkedHashMap<>();

    /** 敏感凭据明文（OIDC clientSecret / LDAP bindPassword）：新增可填，编辑留空表示不修改 */
    private String secret;
}
