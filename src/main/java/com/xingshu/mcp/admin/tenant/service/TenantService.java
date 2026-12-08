package com.xingshu.mcp.admin.tenant.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.nacos.ServiceListPublisher;
import com.xingshu.mcp.admin.service.mapper.ServiceBindingMapper;
import com.xingshu.mcp.admin.tenant.dto.GroupCountRow;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.entity.GatewayApiKey;
import com.xingshu.mcp.admin.tenant.entity.GatewayApiKeyGroup;
import com.xingshu.mcp.admin.tenant.entity.GatewayGroupLimit;
import com.xingshu.mcp.admin.tenant.entity.GatewayTenant;
import com.xingshu.mcp.admin.tenant.mapper.GatewayApiKeyGroupMapper;
import com.xingshu.mcp.admin.tenant.mapper.GatewayApiKeyMapper;
import com.xingshu.mcp.admin.tenant.mapper.GatewayGroupLimitMapper;
import com.xingshu.mcp.admin.tenant.mapper.GatewayTenantMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 租户管理与分组目录。
 *
 * <p>租户是鉴权与限流的责任主体；分组目录（服务数 / 已授权密钥 / Σ rpm / 生效总阀）
 * 来自 {@code service_bindings} 与授权表的聚合，不额外维护分组主数据。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantService {

    public static final String DEFAULT_GROUP = "default";

    private final GatewayTenantMapper tenantMapper;
    private final GatewayApiKeyMapper apiKeyMapper;
    private final GatewayApiKeyGroupMapper keyGroupMapper;
    private final GatewayGroupLimitMapper groupLimitMapper;
    private final ServiceBindingMapper serviceBindingMapper;
    private final AuthzPublisher authzPublisher;

    /** 租户列表：密钥数 + 备注 + 创建时间（PRD T-1）。 */
    public List<TenantModels.TenantView> list() {
        List<GatewayTenant> tenants = tenantMapper.selectList(
                Wrappers.<GatewayTenant>lambdaQuery().orderByDesc(GatewayTenant::getCreatedAt));
        Map<Long, Long> keyCount = apiKeyMapper.selectList(null).stream()
                .filter(key -> !key.revoked())
                .collect(Collectors.groupingBy(GatewayApiKey::getTenantId, Collectors.counting()));

        List<TenantModels.TenantView> result = new ArrayList<>();
        for (GatewayTenant tenant : tenants) {
            TenantModels.TenantView view = new TenantModels.TenantView();
            view.setId(tenant.getId());
            view.setName(tenant.getName());
            view.setStatus(tenant.getStatus());
            view.setNote(tenant.getNote() == null ? "" : tenant.getNote());
            view.setKeyCount(keyCount.getOrDefault(tenant.getId(), 0L));
            view.setCreatedAt(text(tenant.getCreatedAt()));
            result.add(view);
        }
        return result;
    }

    @Transactional
    public TenantModels.TenantView create(TenantModels.TenantRequest request, String operator) {
        GatewayTenant tenant = new GatewayTenant();
        tenant.setName(request.getName().trim());
        tenant.setStatus(GatewayTenant.STATUS_ENABLED);
        tenant.setNote(trim(request.getNote()));
        tenant.setCreatedBy(operator == null ? "" : operator);
        try {
            tenantMapper.insert(tenant);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "租户名已存在: " + tenant.getName());
        }
        return toView(tenant, 0L);
    }

    @Transactional
    public TenantModels.TenantView update(Long id, TenantModels.TenantRequest request) {
        GatewayTenant tenant = require(id);
        tenant.setName(request.getName().trim());
        if (request.getNote() != null) {
            tenant.setNote(request.getNote().trim());
        }
        try {
            tenantMapper.updateById(tenant);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "租户名已存在: " + tenant.getName());
        }
        // 租户名会随密钥下发到网关（日志与拒绝原因展示），改名后需刷新快照
        publishAuthz();
        return toView(tenant, 0L);
    }

    /** 启用/停用：停用后该租户下所有密钥立即失效（PRD T-4）。 */
    @Transactional
    public TenantModels.TenantView updateStatus(Long id, String status) {
        GatewayTenant tenant = require(id);
        tenant.setStatus(normalizeStatus(status));
        tenantMapper.updateById(tenant);
        publishAuthz();
        return toView(tenant, 0L);
    }

    @Transactional
    public void delete(Long id) {
        GatewayTenant tenant = require(id);
        Long keyCount = apiKeyMapper.selectCount(
                Wrappers.<GatewayApiKey>lambdaQuery().eq(GatewayApiKey::getTenantId, id));
        if (keyCount != null && keyCount > 0) {
            throw new BizException(ErrorCode.TENANT_IN_USE, "租户 " + tenant.getName() + " 下仍有 "
                    + keyCount + " 把密钥，请先吊销或删除密钥");
        }
        tenantMapper.deleteById(id);
    }

    public GatewayTenant require(Long id) {
        GatewayTenant tenant = tenantMapper.selectById(id);
        if (tenant == null) {
            throw new BizException(ErrorCode.TENANT_NOT_FOUND, "租户不存在: id=" + id);
        }
        return tenant;
    }

    /** 分组目录（PRD C）：已授权密钥数 / Σ rpm / 生效总阀 / 是否覆盖。 */
    public List<TenantModels.GroupView> groups() {
        Map<String, Integer> serviceCount = new LinkedHashMap<>();
        for (GroupCountRow row : serviceBindingMapper.countByServerGroup()) {
            serviceCount.merge(ServiceListPublisher.normalizeGroup(row.getServerGroup()),
                    row.getServiceCount() == null ? 0 : row.getServiceCount().intValue(), Integer::sum);
        }

        Map<String, Integer> overrides = new HashMap<>();
        for (GatewayGroupLimit limit : groupLimitMapper.selectList(null)) {
            overrides.put(limit.getGroupName(), limit.getRpm());
        }

        List<GatewayApiKey> usableKeys = usableKeys(LocalDateTime.now());
        Map<Long, GatewayApiKey> keyById = usableKeys.stream()
                .collect(Collectors.toMap(GatewayApiKey::getId, key -> key));

        Map<String, Integer> keysRpm = new LinkedHashMap<>();
        Map<String, Integer> activeKeys = new LinkedHashMap<>();
        for (GatewayApiKeyGroup grant : keyGroupMapper.selectList(null)) {
            GatewayApiKey key = keyById.get(grant.getApiKeyId());
            if (key == null) {
                continue;
            }
            keysRpm.merge(grant.getGroupName(), rpmOf(key), Integer::sum);
            activeKeys.merge(grant.getGroupName(), 1, Integer::sum);
        }

        Set<String> names = new LinkedHashSet<>();
        names.add(DEFAULT_GROUP);
        names.addAll(serviceCount.keySet());
        names.addAll(keysRpm.keySet());
        names.addAll(overrides.keySet());

        List<TenantModels.GroupView> result = new ArrayList<>();
        for (String name : names) {
            int sum = keysRpm.getOrDefault(name, 0);
            Integer override = overrides.get(name);
            TenantModels.GroupView view = new TenantModels.GroupView();
            view.setName(name);
            view.setEndpoint(ServiceListPublisher.endpointOf(name));
            view.setServiceCount(serviceCount.getOrDefault(name, 0));
            view.setActiveKeys(activeKeys.getOrDefault(name, 0));
            view.setKeysRpm(sum);
            view.setOverridden(override != null && override > 0);
            view.setEffectiveRpm(view.isOverridden() ? override : sum);
            result.add(view);
        }
        result.sort(Comparator.comparing((TenantModels.GroupView v) -> !DEFAULT_GROUP.equals(v.getName()))
                .thenComparing(TenantModels.GroupView::getName));
        return result;
    }

    /** 覆盖分组总阀；rpm 为空表示恢复默认（Σ 密钥 rpm）。 */
    @Transactional
    public void updateGroupLimit(String group, Integer rpm, String operator) {
        String name = ServiceListPublisher.normalizeGroup(group);
        GatewayGroupLimit existing = groupLimitMapper.selectOne(
                Wrappers.<GatewayGroupLimit>lambdaQuery().eq(GatewayGroupLimit::getGroupName, name));
        if (rpm == null || rpm <= 0) {
            if (existing != null) {
                groupLimitMapper.deleteById(existing.getId());
            }
        } else if (existing == null) {
            GatewayGroupLimit limit = new GatewayGroupLimit();
            limit.setGroupName(name);
            limit.setRpm(rpm);
            limit.setUpdatedBy(operator == null ? "" : operator);
            groupLimitMapper.insert(limit);
        } else {
            existing.setRpm(rpm);
            existing.setUpdatedBy(operator == null ? "" : operator);
            groupLimitMapper.updateById(existing);
        }
        publishAuthz();
    }

    /** 手动重试发布（Nacos 短暂不可用时使用）。 */
    public boolean publishAuthz() {
        return authzPublisher.publish();
    }

    /** 现存可用（未吊销、未过期）密钥，供分组目录与快照复用。 */
    public List<GatewayApiKey> usableKeys(LocalDateTime now) {
        return apiKeyMapper.selectList(
                        Wrappers.<GatewayApiKey>lambdaQuery()
                                .ne(GatewayApiKey::getStatus, GatewayApiKey.STATUS_REVOKED))
                .stream()
                .filter(key -> !key.expired(now))
                .toList();
    }

    /** 允许授权的分组名集合（PRD G-2：拒绝幽灵分组）。 */
    public Set<String> knownGroups() {
        Set<String> names = new LinkedHashSet<>();
        for (GroupCountRow row : serviceBindingMapper.countByServerGroup()) {
            names.add(ServiceListPublisher.normalizeGroup(row.getServerGroup()));
        }
        for (GatewayGroupLimit limit : groupLimitMapper.selectList(null)) {
            names.add(limit.getGroupName());
        }
        for (GatewayApiKeyGroup grant : keyGroupMapper.selectList(null)) {
            names.add(grant.getGroupName());
        }
        names.add(DEFAULT_GROUP);
        return names;
    }

    public static int rpmOf(GatewayApiKey key) {
        return key.getRpm() == null || key.getRpm() <= 0 ? 600 : key.getRpm();
    }

    private static String normalizeStatus(String status) {
        if (!StringUtils.hasText(status)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "状态不能为空");
        }
        String value = status.trim().toUpperCase();
        if (!GatewayTenant.STATUS_ENABLED.equals(value) && !GatewayTenant.STATUS_DISABLED.equals(value)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "status 只能是 ENABLED 或 DISABLED");
        }
        return value;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String text(LocalDateTime time) {
        return time == null ? "" : time.toString();
    }

    private static TenantModels.TenantView toView(GatewayTenant tenant, long keyCount) {
        TenantModels.TenantView view = new TenantModels.TenantView();
        view.setId(tenant.getId());
        view.setName(tenant.getName());
        view.setStatus(tenant.getStatus());
        view.setNote(tenant.getNote() == null ? "" : tenant.getNote());
        view.setKeyCount(keyCount);
        view.setCreatedAt(text(tenant.getCreatedAt()));
        return view;
    }
}
