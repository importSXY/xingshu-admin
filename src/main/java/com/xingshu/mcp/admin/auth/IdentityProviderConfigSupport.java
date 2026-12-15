package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.identity.LdapConfig;
import com.xingshu.mcp.admin.auth.identity.Oauth2Config;
import com.xingshu.mcp.admin.auth.identity.OidcConfig;
import com.xingshu.mcp.admin.auth.identity.ProvisionPolicy;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 身份源配置解析：config_json → 类型化配置，secret_cipher → 明文凭据（仅服务端内存使用）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IdentityProviderConfigSupport {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;
    private final CryptoUtils cryptoUtils;

    public Map<String, Object> configMap(String configJson) {
        if (!StringUtils.hasText(configJson)) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(configJson, MAP_TYPE);
        } catch (Exception e) {
            log.warn("身份源配置 JSON 解析失败: {}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    public String writeConfigJson(Map<String, Object> config) {
        try {
            Map<String, Object> safe = new LinkedHashMap<>(config == null ? Map.of() : config);
            // 敏感凭据只入 secret_cipher，不允许混入 config_json
            safe.remove("clientSecret");
            safe.remove("bindPassword");
            safe.remove("secret");
            return objectMapper.writeValueAsString(safe);
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "身份源配置序列化失败: " + e.getMessage());
        }
    }

    public String decryptSecret(IdentityProvider provider) {
        if (provider == null || !StringUtils.hasText(provider.getSecretCipher())) {
            return null;
        }
        return cryptoUtils.decrypt(provider.getSecretCipher());
    }

    public OidcConfig oidcConfig(IdentityProvider provider) {
        Map<String, Object> map = configMap(provider.getConfigJson());
        OidcConfig cfg = objectMapper.convertValue(map, OidcConfig.class);
        if (cfg.getScopes() == null || cfg.getScopes().isEmpty()) {
            cfg.setScopes(new ArrayList<>(List.of("openid", "profile", "email")));
        }
        if (cfg.getAllowedEmailDomains() == null) {
            cfg.setAllowedEmailDomains(new ArrayList<>());
        }
        if (cfg.getAutoProvision() == null) {
            cfg.setAutoProvision(true);
        }
        String secret = decryptSecret(provider);
        if (StringUtils.hasText(secret)) {
            cfg.setClientSecret(secret);
        }
        return cfg;
    }

    public LdapConfig ldapConfig(IdentityProvider provider) {
        Map<String, Object> map = configMap(provider.getConfigJson());
        LdapConfig cfg = objectMapper.convertValue(map, LdapConfig.class);
        if (cfg.getAttributeMapping() == null) {
            cfg.setAttributeMapping(new LdapConfig.AttributeMapping());
        }
        if (cfg.getAllowedEmailDomains() == null) {
            cfg.setAllowedEmailDomains(new ArrayList<>());
        }
        if (cfg.getAutoProvision() == null) {
            cfg.setAutoProvision(true);
        }
        String secret = decryptSecret(provider);
        if (StringUtils.hasText(secret)) {
            cfg.setBindPassword(secret);
        }
        return cfg;
    }

    public ProvisionPolicy oidcPolicy(OidcConfig cfg) {
        return new ProvisionPolicy(cfg.getDefaultRole(), !Boolean.FALSE.equals(cfg.getAutoProvision()),
                cfg.getAllowedEmailDomains());
    }

    public Oauth2Config oauth2Config(IdentityProvider provider) {
        Map<String, Object> map = configMap(provider.getConfigJson());
        Oauth2Config cfg = objectMapper.convertValue(map, Oauth2Config.class);
        if (!StringUtils.hasText(cfg.getExternalIdClaim())) {
            cfg.setExternalIdClaim("empId");
        }
        if (!StringUtils.hasText(cfg.getUsernameClaim())) {
            cfg.setUsernameClaim("email");
        }
        if (!StringUtils.hasText(cfg.getEmailClaim())) {
            cfg.setEmailClaim("email");
        }
        if (!StringUtils.hasText(cfg.getNameClaim())) {
            cfg.setNameClaim("empName");
        }
        if (!StringUtils.hasText(cfg.getDefaultRole())) {
            cfg.setDefaultRole("viewer");
        }
        if (cfg.getAllowedEmailDomains() == null) {
            cfg.setAllowedEmailDomains(new ArrayList<>());
        }
        if (cfg.getAutoProvision() == null) {
            cfg.setAutoProvision(true);
        }
        String secret = decryptSecret(provider);
        if (StringUtils.hasText(secret)) {
            cfg.setClientSecret(secret);
        }
        return cfg;
    }

    public ProvisionPolicy oauth2Policy(Oauth2Config cfg) {
        return new ProvisionPolicy(cfg.getDefaultRole(), !Boolean.FALSE.equals(cfg.getAutoProvision()),
                cfg.getAllowedEmailDomains());
    }

    public ProvisionPolicy ldapPolicy(LdapConfig cfg) {
        return new ProvisionPolicy(cfg.getDefaultRole(), !Boolean.FALSE.equals(cfg.getAutoProvision()),
                cfg.getAllowedEmailDomains());
    }
}
