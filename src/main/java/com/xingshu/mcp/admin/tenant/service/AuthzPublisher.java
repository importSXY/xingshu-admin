package com.xingshu.mcp.admin.tenant.service;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.nacos.NacosProperties;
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
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 鉴权快照发布：租户 / 密钥 / 分组授权 / 分组总阀的全量视图（PRD §9.1）。
 *
 * <p>发布到 Nacos 配置 {@code mcp-gateway-authz.json}（group {@code mcp-gateway}），
 * 网关 10s 拉取 + 本地缓存；网关校验失败返回 503 AUTHZ_NOT_READY 而不是放行。</p>
 *
 * <pre>
 * {
 *   "version": 1736300000000,
 *   "generatedAt": "2026-12-08T10:00:00Z",
 *   "keys": [{
 *     "id": 1, "prefix": "xs_live_9f3c8a21", "hash": "sha256 hex",
 *     "tenantId": 1, "tenantName": "财务部", "rpm": 600,
 *     "expiresAt": "2026-12-31T23:59:59Z", "rotatingUntil": null,
 *     "tenantDisabled": false, "groups": ["default"]
 *   }],
 *   "groups": [{ "name": "default", "rpm": 600 }]
 * }
 * </pre>
 *
 * <p>说明：PRD §9.1 原意是「不下发已吊销 / 已过期密钥」。这里仍不下发这两类，
 * 但会下发 DISABLED 租户的密钥并带 {@code tenantDisabled} 标记，
 * 以便网关返回 401 TENANT_DISABLED 而不是笼统的 INVALID_KEY（PRD §8.2）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthzPublisher {

    private final NacosProperties props;
    private final GatewayTenantMapper tenantMapper;
    private final GatewayApiKeyMapper apiKeyMapper;
    private final GatewayApiKeyGroupMapper keyGroupMapper;
    private final GatewayGroupLimitMapper groupLimitMapper;
    private final ObjectMapper objectMapper;

    private final Object publishLock = new Object();

    private volatile ConfigService configService;

    /** Nacos 未配置时返回 false：本地开发允许「只落库、不推送」。 */
    public boolean available() {
        return StringUtils.hasText(props.getConsoleBaseUrl());
    }

    /**
     * 全量发布当前鉴权快照。
     *
     * @return true = 已推送；false = 未配置 Nacos，跳过推送
     */
    public boolean publish() {
        if (!available()) {
            log.warn("未配置 Nacos 地址，鉴权快照未推送（网关将拒绝 MCP 调用直到快照可用）");
            return false;
        }
        synchronized (publishLock) {
            publishInternal();
            return true;
        }
    }

    /**
     * 启动后补发一次，避免网关在首次写入前因快照缺失而对其全部 MCP 请求返回 503。
     *
     * <p>失败只告警：例如数据库尚未执行升级脚本时，不应阻断应用启动，
     * 管理员可在后台「手动重试推送」。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void publishOnStartup() {
        if (!available()) {
            return;
        }
        try {
            publish();
        } catch (Exception e) {
            log.warn("启动时发布鉴权快照失败（可在控制台手动重试）: {}", e.getMessage());
        }
    }

    /** 只构建快照内容，便于单测与本地排查。 */
    public String buildSnapshot() {
        LocalDateTime now = LocalDateTime.now();
        Map<Long, GatewayTenant> tenants = tenantMapper.selectList(null).stream()
                .collect(Collectors.toMap(GatewayTenant::getId, t -> t));
        Map<Long, List<String>> grantsByKey = keyGroupMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(GatewayApiKeyGroup::getApiKeyId,
                        Collectors.mapping(GatewayApiKeyGroup::getGroupName, Collectors.toList())));
        Map<String, Integer> overrides = new LinkedHashMap<>();
        for (GatewayGroupLimit limit : groupLimitMapper.selectList(null)) {
            overrides.put(limit.getGroupName(), limit.getRpm());
        }

        List<GatewayApiKey> keys = apiKeyMapper.selectList(
                Wrappers.<GatewayApiKey>lambdaQuery().ne(GatewayApiKey::getStatus, GatewayApiKey.STATUS_REVOKED));

        ObjectNode root = objectMapper.createObjectNode();
        root.put("version", System.currentTimeMillis());
        root.put("generatedAt", Instant.now().toString());
        ArrayNode keyArray = root.putArray("keys");

        // 分组总阀：显式覆盖优先；未覆盖时取该分组下 ACTIVE 密钥 rpm 之和（PRD R-2）
        Map<String, Integer> grantedRpm = new LinkedHashMap<>();

        for (GatewayApiKey key : keys) {
            GatewayTenant tenant = tenants.get(key.getTenantId());
            if (tenant == null || key.expired(now)) {
                continue;
            }
            List<String> groups = grantsByKey.getOrDefault(key.getId(), List.of());
            ObjectNode node = keyArray.addObject();
            node.put("id", key.getId());
            // 密钥名随快照下发，网关据此在「调用方」拓扑中展示可读身份
            node.put("keyName", key.getName());
            node.put("prefix", key.getKeyPrefix());
            node.put("hash", key.getKeyHash());
            node.put("tenantId", tenant.getId());
            node.put("tenantName", tenant.getName());
            node.put("rpm", TenantService.rpmOf(key));
            node.put("expiresAt", key.getExpiresAt() == null ? null : instant(key.getExpiresAt()));
            node.put("rotatingUntil", key.rotatingUntil() == null ? null : instant(key.rotatingUntil()));
            node.put("tenantDisabled", tenant.disabled());
            ArrayNode groupArray = node.putArray("groups");
            groups.forEach(groupArray::add);

            if (GatewayApiKey.STATUS_ACTIVE.equalsIgnoreCase(key.getStatus()) && !tenant.disabled()) {
                for (String group : groups) {
                    grantedRpm.merge(group, TenantService.rpmOf(key), Integer::sum);
                }
            }
        }

        ArrayNode groupArray = root.putArray("groups");
        Set<String> names = new LinkedHashSet<>(overrides.keySet());
        names.addAll(grantedRpm.keySet());
        for (String name : names) {
            Integer override = overrides.get(name);
            int effective = override != null && override > 0 ? override : grantedRpm.getOrDefault(name, 0);
            ObjectNode node = groupArray.addObject();
            node.put("name", name);
            node.put("rpm", effective);
        }

        try {
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTHZ_PUBLISH_ERROR, "鉴权快照序列化失败: " + e.getMessage());
        }
    }

    private static String instant(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toString();
    }

    private void publishInternal() {
        try {
            String content = buildSnapshot();
            boolean ok = configService().publishConfig(
                    props.getAuthz().getDataId(), props.getAuthz().getGroup(), content, "json");
            if (!ok) {
                throw new BizException(ErrorCode.AUTHZ_PUBLISH_ERROR, "Nacos publishConfig 返回 false");
            }
            log.info("鉴权快照已发布: dataId={}, bytes={}", props.getAuthz().getDataId(), content.length());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTHZ_PUBLISH_ERROR, "鉴权快照发布失败: " + e.getMessage());
        }
    }

    private ConfigService configService() {
        if (!available()) {
            throw new BizException(ErrorCode.MCP_REGISTRY_UNAVAILABLE, "未配置 Nacos 地址");
        }
        if (configService == null) {
            synchronized (this) {
                if (configService == null) {
                    try {
                        Properties properties = new Properties();
                        properties.put(com.alibaba.nacos.api.PropertyKeyConst.SERVER_ADDR, props.serverAddr());
                        properties.put(com.alibaba.nacos.api.PropertyKeyConst.NAMESPACE, props.getNamespace());
                        if (StringUtils.hasText(props.getUsername())) {
                            properties.put(com.alibaba.nacos.api.PropertyKeyConst.USERNAME, props.getUsername());
                            properties.put(com.alibaba.nacos.api.PropertyKeyConst.PASSWORD, props.getPassword());
                        }
                        configService = NacosFactory.createConfigService(properties);
                    } catch (NacosException e) {
                        throw new BizException(ErrorCode.AUTHZ_PUBLISH_ERROR,
                                "初始化 Nacos ConfigService 失败: " + e.getMessage());
                    }
                }
            }
        }
        return configService;
    }
}
