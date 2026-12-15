package com.xingshu.mcp.admin.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.dto.IdentityProviderRequest;
import com.xingshu.mcp.admin.auth.dto.IdentityProviderView;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.entity.UserIdentity;
import com.xingshu.mcp.admin.auth.mapper.IdentityProviderMapper;
import com.xingshu.mcp.admin.auth.mapper.UserIdentityMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 身份源页面配置：CRUD、启停；敏感凭据 AES 加密入库、只回显掩码。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdentityProviderService {

    private static final Pattern CODE_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,63}$");

    private final IdentityProviderMapper mapper;
    private final UserIdentityMapper identityMapper;
    private final IdentityProviderRegistry registry;
    private final IdentityProviderConfigSupport configSupport;
    private final CryptoUtils cryptoUtils;

    public List<IdentityProviderView> list() {
        List<IdentityProvider> rows = mapper.selectList(Wrappers.<IdentityProvider>lambdaQuery()
                .ne(IdentityProvider::getType, IdentityProviderType.LOCAL.name())
                .orderByAsc(IdentityProvider::getSortOrder)
                .orderByAsc(IdentityProvider::getId));
        List<IdentityProviderView> views = new ArrayList<>();
        for (IdentityProvider row : rows) {
            views.add(toView(row));
        }
        return views;
    }

    public IdentityProvider require(Long id) {
        IdentityProvider provider = id == null ? null : mapper.selectById(id);
        if (provider == null) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_NOT_FOUND);
        }
        return provider;
    }

    @Transactional(rollbackFor = Exception.class)
    @Audited(action = "identity-provider.create", targetType = "identity-provider", targetId = "#request.code")
    public IdentityProviderView create(IdentityProviderRequest request) {
        IdentityProvider entity = new IdentityProvider();
        applyRequest(entity, request, true);
        Long exists = mapper.selectCount(Wrappers.<IdentityProvider>lambdaQuery()
                .eq(IdentityProvider::getCode, entity.getCode()));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_DUPLICATE);
        }
        LocalDateTime now = LocalDateTime.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        entity.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
        mapper.insert(entity);
        registry.invalidate();
        log.info("身份源已创建: id={}, code={}, type={}", entity.getId(), entity.getCode(), entity.getType());
        return toView(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    @Audited(action = "identity-provider.update", targetType = "identity-provider", targetId = "#id")
    public IdentityProviderView update(Long id, IdentityProviderRequest request) {
        IdentityProvider entity = require(id);
        applyRequest(entity, request, false);
        Long dup = mapper.selectCount(Wrappers.<IdentityProvider>lambdaQuery()
                .eq(IdentityProvider::getCode, entity.getCode())
                .ne(IdentityProvider::getId, id));
        if (dup != null && dup > 0) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_DUPLICATE);
        }
        entity.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(entity);
        registry.invalidate();
        log.info("身份源已更新: id={}, code={}, type={}", entity.getId(), entity.getCode(), entity.getType());
        return toView(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    @Audited(action = "identity-provider.delete", targetType = "identity-provider", targetId = "#id")
    public void delete(Long id) {
        IdentityProvider entity = require(id);
        mapper.deleteById(id);
        // 清理已绑定到该身份源的外部身份映射，避免残留脏数据
        identityMapper.delete(Wrappers.<UserIdentity>lambdaQuery().eq(UserIdentity::getProviderId, id));
        registry.invalidate();
        log.info("身份源已删除: id={}, code={}", id, entity.getCode());
    }

    @Transactional(rollbackFor = Exception.class)
    @Audited(action = "identity-provider.toggle", targetType = "identity-provider", targetId = "#id")
    public IdentityProviderView toggle(Long id, boolean enabled) {
        IdentityProvider entity = require(id);
        entity.setEnabled(enabled);
        entity.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(entity);
        registry.invalidate();
        log.info("身份源启停变更: id={}, code={}, enabled={}", id, entity.getCode(), enabled);
        return toView(entity);
    }

    private void applyRequest(IdentityProvider entity, IdentityProviderRequest request, boolean creating) {
        String code = request.getCode() == null ? "" : request.getCode().trim().toLowerCase();
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "标识仅支持小写字母、数字、下划线和中划线，长度 2-64，且以字母或数字开头");
        }
        if (!StringUtils.hasText(request.getName()) || request.getName().trim().length() > 128) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "名称不能为空且长度不超过 128");
        }
        IdentityProviderType type = IdentityProviderType.parse(request.getType());
        if (type == IdentityProviderType.LOCAL) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "本地账号为平台内置，无需配置");
        }
        Map<String, Object> config = request.getConfig() == null ? new LinkedHashMap<>() : request.getConfig();
        validateConfig(type, config);
        validateRedirectUri(type, code, config);

        entity.setCode(code);
        entity.setName(request.getName().trim());
        entity.setType(type.name());
        entity.setEnabled(request.getEnabled() == null || request.getEnabled());
        entity.setSortOrder(request.getSortOrder() == null ? 0 : request.getSortOrder());
        entity.setConfigJson(configSupport.writeConfigJson(config));

        if (StringUtils.hasText(request.getSecret())) {
            String secret = request.getSecret().trim();
            entity.setSecretCipher(cryptoUtils.encrypt(secret));
            entity.setSecretHint(hint(secret));
        } else if (creating) {
            entity.setSecretCipher(null);
            entity.setSecretHint("");
        }
    }

    private void validateConfig(IdentityProviderType type, Map<String, Object> config) {
        if (type == IdentityProviderType.LDAP) {
            if (!hasText(config, "host") || !hasText(config, "baseDn")) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "LDAP 配置缺少 host 或 baseDn");
            }
            return;
        }
        if (type == IdentityProviderType.OAUTH2) {
            if (!hasText(config, "clientId")) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "公司 SSO 配置缺少 AppID/clientId");
            }
            if (!hasText(config, "authorizationEndpoint")) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "公司 SSO 配置缺少授权端点");
            }
            if (!hasText(config, "tokenEndpoint")) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "公司 SSO 配置缺少令牌端点");
            }
            if (!hasText(config, "profileEndpoint")) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "公司 SSO 配置缺少用户信息端点");
            }
            return;
        }
        // OIDC
        if (!hasText(config, "clientId")) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "OIDC 配置缺少 clientId");
        }
        if (!hasText(config, "issuer") && !hasText(config, "authorizationEndpoint")) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "OIDC 配置需提供 issuer 或 authorizationEndpoint");
        }
    }

    private boolean hasText(Map<String, Object> config, String key) {
        Object value = config.get(key);
        return value != null && StringUtils.hasText(String.valueOf(value));
    }

    /** 回调地址覆盖必须指向当前身份源对应类型的回调路径，避免 code 与地址不一致导致回调找不到身份源。 */
    private void validateRedirectUri(IdentityProviderType type, String code, Map<String, Object> config) {
        if (!hasText(config, "redirectUri")) {
            return;
        }
        String redirectUri = String.valueOf(config.get("redirectUri")).trim();
        String segment = type == IdentityProviderType.OAUTH2 ? "oauth2" : "oidc";
        String expectedPath = "/api/v1/auth/" + segment + "/" + code + "/callback";
        String path;
        try {
            path = URI.create(redirectUri).getPath();
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "回调地址覆盖不是合法的 URL");
        }
        if (path == null || !path.endsWith(expectedPath)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "回调地址覆盖必须以 " + expectedPath + " 结尾（当前身份源标识为 " + code + "），或直接留空自动生成");
        }
    }

    private String hint(String secret) {
        String value = secret.trim();
        if (value.length() <= 4) {
            return "••••";
        }
        return "••••" + value.substring(value.length() - 4);
    }

    private IdentityProviderView toView(IdentityProvider entity) {
        IdentityProviderView view = new IdentityProviderView();
        view.setId(entity.getId());
        view.setCode(entity.getCode());
        view.setName(entity.getName());
        view.setType(entity.getType());
        view.setEnabled(entity.getEnabled());
        view.setSortOrder(entity.getSortOrder());
        view.setConfig(configSupport.configMap(entity.getConfigJson()));
        view.setHasSecret(StringUtils.hasText(entity.getSecretCipher()));
        view.setSecretHint(entity.getSecretHint());
        view.setCreatedBy(entity.getCreatedBy());
        view.setCreatedAt(entity.getCreatedAt());
        view.setUpdatedAt(entity.getUpdatedAt());
        return view;
    }
}
