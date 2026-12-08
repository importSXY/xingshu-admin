package com.xingshu.mcp.admin.tenant.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.entity.GatewayApiKey;
import com.xingshu.mcp.admin.tenant.entity.GatewayApiKeyGroup;
import com.xingshu.mcp.admin.tenant.entity.GatewayTenant;
import com.xingshu.mcp.admin.tenant.mapper.GatewayApiKeyGroupMapper;
import com.xingshu.mcp.admin.tenant.mapper.GatewayApiKeyMapper;
import com.xingshu.mcp.admin.tenant.mapper.GatewayTenantMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * API Key 的签发、授权、轮换与吊销（PRD FR-KEY / FR-GRANT）。
 *
 * <p>任何写操作成功后立即发布全量鉴权快照，网关侧 ≤30s 生效。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyService {

    private static final int DEFAULT_RPM = 600;

    private static final int MAX_RPM = 1_000_000;

    private static final int MAX_EXPIRES_DAYS = 3650;

    private final GatewayApiKeyMapper apiKeyMapper;
    private final GatewayApiKeyGroupMapper keyGroupMapper;
    private final GatewayTenantMapper tenantMapper;
    private final TenantService tenantService;
    private final AuthzPublisher authzPublisher;

    public List<TenantModels.ApiKeyView> list(Long tenantId) {
        List<GatewayApiKey> keys = apiKeyMapper.selectList(
                Wrappers.<GatewayApiKey>lambdaQuery()
                        .eq(tenantId != null, GatewayApiKey::getTenantId, tenantId)
                        .orderByDesc(GatewayApiKey::getCreatedAt));
        if (keys.isEmpty()) {
            return List.of();
        }
        Map<Long, String> tenantNames = tenantMapper.selectList(null).stream()
                .collect(Collectors.toMap(GatewayTenant::getId, GatewayTenant::getName));
        Map<Long, List<String>> groups = grantsOf(keys.stream().map(GatewayApiKey::getId).toList());
        LocalDateTime now = LocalDateTime.now();
        return keys.stream()
                .map(key -> toView(key, tenantNames.get(key.getTenantId()),
                        groups.getOrDefault(key.getId(), List.of()), now))
                .toList();
    }

    @Transactional
    public TenantModels.IssuedKeyView issue(TenantModels.KeyIssueRequest request, String operator) {
        GatewayTenant tenant = tenantService.require(request.getTenantId());
        if (tenant.disabled()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "租户已停用，请先启用再签发密钥");
        }
        List<String> groups = normalizeGroups(request.getGroups());
        ApiKeyCodec.IssuedKey generated = ApiKeyCodec.issue();

        GatewayApiKey key = new GatewayApiKey();
        key.setTenantId(tenant.getId());
        key.setName(request.getName().trim());
        key.setKeyPrefix(generated.prefix());
        key.setKeyHash(generated.hash());
        key.setRpm(normalizeRpm(request.getRpm()));
        key.setExpiresAt(expiryOf(request.getExpiresInDays()));
        key.setStatus(GatewayApiKey.STATUS_ACTIVE);
        key.setNote(request.getNote() == null ? "" : request.getNote().trim());
        key.setCreatedBy(operator == null ? "" : operator);
        apiKeyMapper.insert(key);
        replaceGrants(key.getId(), groups);
        publishAuthz();

        TenantModels.IssuedKeyView view = new TenantModels.IssuedKeyView();
        view.setId(key.getId());
        view.setTenantId(tenant.getId());
        view.setTenantName(tenant.getName());
        view.setName(key.getName());
        view.setPlaintext(generated.plaintext());
        view.setPrefix(key.getKeyPrefix());
        view.setRpm(key.getRpm());
        view.setExpiresAt(text(key.getExpiresAt()));
        view.setGroups(groups);
        return view;
    }

    /** 覆盖式授权（PRD G-1/G-2），允许空列表表示全拒。 */
    @Transactional
    public TenantModels.ApiKeyView updateGroups(Long id, List<String> groups) {
        GatewayApiKey key = require(id);
        List<String> normalized = normalizeGroups(groups == null ? List.of() : groups);
        replaceGrants(id, normalized);
        publishAuthz();
        GatewayTenant tenant = tenantMapper.selectById(key.getTenantId());
        return toView(key, tenant == null ? "" : tenant.getName(), normalized, LocalDateTime.now());
    }

    /**
     * 轮换（PRD K-7）：旧密钥置 ROTATING，24h 宽限期内仍可用；返回新密钥明文一次。
     */
    @Transactional
    public TenantModels.IssuedKeyView rotate(Long id, String operator) {
        GatewayApiKey old = require(id);
        if (!GatewayApiKey.STATUS_ACTIVE.equalsIgnoreCase(old.getStatus())) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "只有 ACTIVE 状态的密钥可以轮换");
        }
        List<String> groups = grantsOf(List.of(id)).getOrDefault(id, List.of());
        ApiKeyCodec.IssuedKey generated = ApiKeyCodec.issue();

        GatewayApiKey fresh = new GatewayApiKey();
        fresh.setTenantId(old.getTenantId());
        fresh.setName(old.getName());
        fresh.setKeyPrefix(generated.prefix());
        fresh.setKeyHash(generated.hash());
        fresh.setRpm(old.getRpm());
        fresh.setExpiresAt(old.getExpiresAt());
        fresh.setStatus(GatewayApiKey.STATUS_ACTIVE);
        fresh.setNote(old.getNote());
        fresh.setCreatedBy(operator == null ? "" : operator);
        apiKeyMapper.insert(fresh);
        replaceGrants(fresh.getId(), groups);

        old.setStatus(GatewayApiKey.STATUS_ROTATING);
        old.setRotatedAt(LocalDateTime.now());
        apiKeyMapper.updateById(old);
        publishAuthz();

        GatewayTenant tenant = tenantMapper.selectById(old.getTenantId());
        TenantModels.IssuedKeyView view = new TenantModels.IssuedKeyView();
        view.setId(fresh.getId());
        view.setTenantId(fresh.getTenantId());
        view.setTenantName(tenant == null ? "" : tenant.getName());
        view.setName(fresh.getName());
        view.setPlaintext(generated.plaintext());
        view.setPrefix(fresh.getKeyPrefix());
        view.setRpm(fresh.getRpm());
        view.setExpiresAt(text(fresh.getExpiresAt()));
        view.setGroups(groups);
        return view;
    }

    /** 吊销（PRD K-6）：不可恢复，≤30s 生效。 */
    @Transactional
    public void revoke(Long id) {
        GatewayApiKey key = require(id);
        if (key.revoked()) {
            return;
        }
        key.setStatus(GatewayApiKey.STATUS_REVOKED);
        apiKeyMapper.updateById(key);
        publishAuthz();
    }

    private GatewayApiKey require(Long id) {
        GatewayApiKey key = apiKeyMapper.selectById(id);
        if (key == null) {
            throw new BizException(ErrorCode.API_KEY_NOT_FOUND, "API Key 不存在: id=" + id);
        }
        return key;
    }

    private void replaceGrants(Long keyId, List<String> groups) {
        keyGroupMapper.delete(Wrappers.<GatewayApiKeyGroup>lambdaQuery()
                .eq(GatewayApiKeyGroup::getApiKeyId, keyId));
        for (String group : groups) {
            GatewayApiKeyGroup grant = new GatewayApiKeyGroup();
            grant.setApiKeyId(keyId);
            grant.setGroupName(group);
            keyGroupMapper.insert(grant);
        }
    }

    private Map<Long, List<String>> grantsOf(List<Long> keyIds) {
        if (keyIds.isEmpty()) {
            return Map.of();
        }
        return keyGroupMapper.selectList(Wrappers.<GatewayApiKeyGroup>lambdaQuery()
                        .in(GatewayApiKeyGroup::getApiKeyId, keyIds))
                .stream()
                .collect(Collectors.groupingBy(GatewayApiKeyGroup::getApiKeyId,
                        Collectors.mapping(GatewayApiKeyGroup::getGroupName, Collectors.toList())));
    }

    /** 去重 + 去空白 + 存在性校验（拒绝幽灵分组）。 */
    private List<String> normalizeGroups(List<String> groups) {
        if (groups == null) {
            return List.of();
        }
        Set<String> known = tenantService.knownGroups();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String group : groups) {
            if (!StringUtils.hasText(group)) {
                continue;
            }
            String name = group.trim();
            if (!known.contains(name)) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "分组不存在: " + name);
            }
            normalized.add(name);
        }
        return new ArrayList<>(normalized);
    }

    private static int normalizeRpm(Integer rpm) {
        int value = rpm == null ? DEFAULT_RPM : rpm;
        if (value <= 0 || value > MAX_RPM) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "rpm 需在 1 ~ " + MAX_RPM + " 之间");
        }
        return value;
    }

    private static LocalDateTime expiryOf(Integer days) {
        if (days == null) {
            return null;
        }
        if (days <= 0 || days > MAX_EXPIRES_DAYS) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "有效期天数需在 1 ~ " + MAX_EXPIRES_DAYS + " 之间");
        }
        return LocalDateTime.now().plusDays(days);
    }

    private void publishAuthz() {
        authzPublisher.publish();
    }

    private static String text(LocalDateTime time) {
        return time == null ? "" : time.toString();
    }

    private static TenantModels.ApiKeyView toView(GatewayApiKey key, String tenantName,
                                                  List<String> groups, LocalDateTime now) {
        TenantModels.ApiKeyView view = new TenantModels.ApiKeyView();
        view.setId(key.getId());
        view.setTenantId(key.getTenantId());
        view.setTenantName(tenantName == null ? "" : tenantName);
        view.setName(key.getName());
        view.setPrefix(key.getKeyPrefix());
        view.setRpm(TenantService.rpmOf(key));
        view.setExpiresAt(text(key.getExpiresAt()));
        view.setStatus(key.viewStatus(now));
        view.setLastUsedAt(text(key.getLastUsedAt()));
        view.setNote(key.getNote() == null ? "" : key.getNote());
        view.setCreatedAt(text(key.getCreatedAt()));
        view.setGroups(groups);
        return view;
    }
}
