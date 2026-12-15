package com.xingshu.mcp.admin.auth.identity;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * OAuth2 单点登录（授权码模式）身份源配置，对应夜莺等产品的 OAuth2 配置项。
 * 与 OIDC 的区别是无需发现文档、无 id_token / JWKS，直接配置授权、令牌、用户信息三个端点。
 *
 * <p>典型接口形态：authorize(appid, redirect_uri) → 302 带 code；
 * accessToken(code, appid, client_secret) → 文本 access_token=xxx&expires=xxx；
 * profile(access_token) → JSON 用户信息（可包在 data 等节点中）。</p>
 */
@Data
public class Oauth2Config {

    private String authorizationEndpoint;
    private String tokenEndpoint;
    private String profileEndpoint;
    /** 接入文档中的 appid */
    private String clientId;
    /** 接入文档中的 client_secret */
    private String clientSecret;
    /** 回调地址覆盖；为空时按平台配置推导 */
    private String redirectUri;
    /** 可选 scope；为空时不传，兼容不校验 scope 的 SSO */
    private String scope;
    /** 用户信息接口调用方式：GET（默认，access_token 走 query）或 POST（form 表单） */
    private String userInfoMethod = "GET";
    /** 用户信息 JSON 中的业务数据节点（如 data）；节点不存在时直接取根对象 */
    private String userInfoDataPrefix = "data";
    /** 用户信息 JSON 中的字段映射 */
    private String externalIdClaim = "empId";
    private String usernameClaim = "email";
    private String emailClaim = "email";
    private String nameClaim = "empName";
    private String defaultRole = "viewer";
    private Boolean autoProvision = true;
    private List<String> allowedEmailDomains = new ArrayList<>();
}
