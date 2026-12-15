package com.xingshu.mcp.admin.auth.identity;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * OIDC 身份源非敏感配置（对应 identity_providers.config_json）。
 */
@Data
public class OidcConfig {

    private String issuer;
    private String authorizationEndpoint;
    private String tokenEndpoint;
    private String jwksEndpoint;
    private String userinfoEndpoint;
    private String clientId;
    private String clientSecret;
    /** 回调地址覆盖；为空时按平台配置推导 */
    private String redirectUri;
    private List<String> scopes = new ArrayList<>(List.of("openid", "profile", "email"));
    private String usernameClaim = "preferred_username";
    private String emailClaim = "email";
    private String nameClaim = "name";
    private String defaultRole = "viewer";
    private Boolean autoProvision = true;
    private List<String> allowedEmailDomains = new ArrayList<>();
}
