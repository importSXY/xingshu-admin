package com.xingshu.mcp.admin.auth.identity;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * LDAP / AD 身份源非敏感配置（对应 identity_providers.config_json）。
 */
@Data
public class LdapConfig {

    /** 主机，可带 ldaps:// 前缀 */
    private String host;
    private Integer port;
    private String baseDn;
    /** 用户搜索过滤器，如 (|(uid={0})(mail={0})) */
    private String userSearchFilter;
    /** 直接 bind 模式 DN 模板，如 uid={0},ou=users（未含 baseDn 时自动追加） */
    private String userDnPattern;
    /** 服务账号 DN，为空时匿名搜索 */
    private String bindDn;
    /** 服务账号密码明文读取自 secret_cipher */
    private String bindPassword;
    private Boolean sslEnabled = false;
    private Boolean startTls = false;
    private Integer connectTimeoutMs = 3000;
    private Integer readTimeoutMs = 3000;
    private AttributeMapping attributeMapping = new AttributeMapping();
    private String defaultRole = "viewer";
    private Boolean autoProvision = true;
    private List<String> allowedEmailDomains = new ArrayList<>();

    @Data
    public static class AttributeMapping {
        private String username = "uid";
        private String email = "mail";
        private String name = "cn";
        private String externalId = "entryUUID";
    }
}
