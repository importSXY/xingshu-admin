package com.xingshu.mcp.admin.nacos;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ServiceListStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 网关服务清单发布（03 篇 §4.5）：
 * 服务「上线/下线」= 全量发布 Nacos 配置 mcp-gateway-service-list.json（group mcp-gateway）。
 *
 * <p>清单同时包含两种视图，保证新旧网关都能消费：</p>
 * <pre>
 * {"serviceNames":[...并集...],
 *  "servers":[{"name":"default","endpoint":"/mcp","serverName":"xingshu-mcp-gateway",
 *              "serverVersion":"1.0.0","serviceNames":[...]}]}
 * </pre>
 *
 * <p>冲突保护：本地锁串行化（一期单实例部署），发布前先读现值由调用方做合并。</p>
 */
@Slf4j
@Component
public class ServiceListPublisher implements ServiceListStore {

    private static final long GET_CONFIG_TIMEOUT_MS = 5000L;

    /** 分组名会拼进 MCP 端点路径，限制字符集避免路径注入。 */
    private static final Pattern GROUP_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");

    private static final String DEFAULT_SERVER_NAME = "xingshu-mcp-gateway";

    private static final String DEFAULT_SERVER_VERSION = "1.0.0";

    private final NacosProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** 本地锁：清单发布串行化 */
    private final Object publishLock = new Object();

    private volatile ConfigService configService;

    public ServiceListPublisher(NacosProperties props) {
        this.props = props;
    }

    @Override
    public String id() {
        return "nacos";
    }

    @Override
    public boolean available() {
        return props.getConsoleBaseUrl() != null && !props.getConsoleBaseUrl().isBlank();
    }

    @Override
    public String unavailableReason() {
        return available() ? null
                : "未配置 Nacos 地址，服务清单无法发布，请设置环境变量 NACOS_SERVER_ADDR";
    }

    /** 读取当前清单（不存在返回空集）。 */
    @Override
    public Set<String> currentServiceNames() {
        Set<String> names = new LinkedHashSet<>();
        currentAssignments().values().forEach(names::addAll);
        return names;
    }

    /**
     * 读取分组视图：优先解析 servers，缺失时把 serviceNames 视为 default 组（兼容旧网关写入的清单）。
     */
    @Override
    public Map<String, Set<String>> currentAssignments() {
        Map<String, Set<String>> assignments = new LinkedHashMap<>();
        try {
            String content = configService().getConfig(
                    props.getServiceList().getDataId(), props.getServiceList().getGroup(), GET_CONFIG_TIMEOUT_MS);
            if (content == null || content.isBlank()) {
                return assignments;
            }
            JsonNode node = objectMapper.readTree(content);
            JsonNode servers = node.get("servers");
            if (servers != null && servers.isArray()) {
                for (JsonNode server : servers) {
                    String group = server.path("name").asText(DEFAULT_GROUP);
                    if (!isValidGroup(group)) {
                        log.warn("忽略非法分组名: {}", group);
                        continue;
                    }
                    assignments.computeIfAbsent(group, key -> new LinkedHashSet<>())
                            .addAll(readNames(server.get("serviceNames")));
                }
                return assignments;
            }
            Set<String> names = readNames(node.get("serviceNames"));
            if (!names.isEmpty()) {
                assignments.put(DEFAULT_GROUP, names);
            }
            return assignments;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR, "读取服务清单配置失败: " + e.getMessage());
        }
    }

    /** 全量发布清单（单组，保持旧签名）。 */
    @Override
    public void publish(Set<String> serviceNames) {
        Map<String, Set<String>> assignments = new LinkedHashMap<>();
        assignments.put(DEFAULT_GROUP, new LinkedHashSet<>(serviceNames));
        publishAssignments(assignments);
    }

    /** 全量发布分组清单。 */
    @Override
    public void publishAssignments(Map<String, Set<String>> assignments) {
        synchronized (publishLock) {
            publishInternal(normalizeAssignments(assignments));
        }
    }

    /** 原子化「上线一个服务」到默认分组（保持旧签名）。 */
    @Override
    public Set<String> online(String serviceName) {
        return online(serviceName, DEFAULT_GROUP);
    }

    /**
     * 原子化「上线一个服务到指定分组」：读现值 → 从其他分组移出 → 加入目标分组 → 发布（锁内执行避免并发覆盖）。
     */
    @Override
    public Set<String> online(String serviceName, String group) {
        String target = normalizeGroup(group);
        synchronized (publishLock) {
            Map<String, Set<String>> assignments = currentAssignments();
            assignments.values().forEach(names -> names.remove(serviceName));
            assignments.computeIfAbsent(target, key -> new LinkedHashSet<>()).add(serviceName);
            publishInternal(normalizeAssignments(assignments));
            return union(assignments);
        }
    }

    /** 原子化「下线一个服务」：从所有分组移除。 */
    @Override
    public Set<String> offline(String serviceName) {
        synchronized (publishLock) {
            Map<String, Set<String>> assignments = currentAssignments();
            assignments.values().forEach(names -> names.remove(serviceName));
            publishInternal(normalizeAssignments(assignments));
            return union(assignments);
        }
    }

    /** 分组对应的 MCP 端点：default = /mcp，其余 = /mcp/{group}。 */
    public static String endpointOf(String group) {
        return DEFAULT_GROUP.equals(normalizeGroup(group)) ? "/mcp" : "/mcp/" + normalizeGroup(group);
    }

    /** 分组对应的 serverInfo.name。 */
    public static String serverNameOf(String group) {
        String normalized = normalizeGroup(group);
        return DEFAULT_GROUP.equals(normalized) ? DEFAULT_SERVER_NAME : "xingshu-mcp-" + normalized;
    }

    /** 规范化分组名：空值回落 default，非法字符直接拒绝。 */
    public static String normalizeGroup(String group) {
        if (group == null || group.isBlank()) {
            return DEFAULT_GROUP;
        }
        String normalized = group.trim();
        if (!isValidGroup(normalized)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "分组名只能包含字母、数字、下划线和短横线，且不超过 64 个字符");
        }
        return normalized;
    }

    private static boolean isValidGroup(String group) {
        return group != null && GROUP_PATTERN.matcher(group).matches();
    }

    private Map<String, Set<String>> normalizeAssignments(Map<String, Set<String>> assignments) {
        Map<String, Set<String>> normalized = new LinkedHashMap<>();
        // default 组恒定下发：即使没有服务上线，网关也保留 /mcp 端点（与旧单 Server 行为一致）
        normalized.put(DEFAULT_GROUP, new LinkedHashSet<>());
        if (assignments != null) {
            assignments.forEach((group, names) -> {
                String key = normalizeGroup(group);
                Set<String> target = normalized.computeIfAbsent(key, ignored -> new LinkedHashSet<>());
                if (names != null) {
                    names.stream().filter(name -> name != null && !name.isBlank()).map(String::trim).forEach(target::add);
                }
            });
        }
        // 空分组不下发：服务全部下线/换组后，网关应回收该端点，而不是保留空 Server
        normalized.entrySet().removeIf(entry -> !DEFAULT_GROUP.equals(entry.getKey()) && entry.getValue().isEmpty());
        return normalized;
    }

    private void publishInternal(Map<String, Set<String>> assignments) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            Set<String> allNames = union(assignments);
            ArrayNode unionNode = root.putArray("serviceNames");
            allNames.forEach(unionNode::add);

            ArrayNode servers = root.putArray("servers");
            assignments.forEach((group, names) -> {
                ObjectNode server = servers.addObject();
                server.put("name", group);
                server.put("endpoint", endpointOf(group));
                server.put("serverName", serverNameOf(group));
                server.put("serverVersion", DEFAULT_SERVER_VERSION);
                ArrayNode serviceNode = server.putArray("serviceNames");
                names.forEach(serviceNode::add);
            });

            String content = objectMapper.writeValueAsString(root);
            boolean ok = configService().publishConfig(
                    props.getServiceList().getDataId(), props.getServiceList().getGroup(), content, "json");
            if (!ok) {
                throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR, "Nacos publishConfig 返回 false");
            }
            List<String> groups = new ArrayList<>(assignments.keySet());
            log.info("服务清单已发布: 分组={}, 服务数={}", groups, allNames.size());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR, "服务清单发布失败: " + e.getMessage());
        }
    }

    private static Set<String> readNames(JsonNode node) {
        Set<String> names = new LinkedHashSet<>();
        if (node != null && node.isArray()) {
            node.forEach(item -> {
                if (item.isTextual() && !item.asText().isBlank()) {
                    names.add(item.asText().trim());
                }
            });
        }
        return names;
    }

    private static Set<String> union(Map<String, Set<String>> assignments) {
        Set<String> names = new LinkedHashSet<>();
        assignments.values().forEach(names::addAll);
        return names;
    }

    private ConfigService configService() {
        if (!available()) {
            throw new BizException(ErrorCode.MCP_REGISTRY_UNAVAILABLE, unavailableReason());
        }
        if (configService == null) {
            synchronized (this) {
                if (configService == null) {
                    try {
                        Properties properties = new Properties();
                        properties.put(com.alibaba.nacos.api.PropertyKeyConst.SERVER_ADDR, props.serverAddr());
                        properties.put(com.alibaba.nacos.api.PropertyKeyConst.NAMESPACE, props.getNamespace());
                        if (props.getUsername() != null && !props.getUsername().isBlank()) {
                            properties.put(com.alibaba.nacos.api.PropertyKeyConst.USERNAME, props.getUsername());
                            properties.put(com.alibaba.nacos.api.PropertyKeyConst.PASSWORD, props.getPassword());
                        }
                        configService = NacosFactory.createConfigService(properties);
                    } catch (NacosException e) {
                        throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR,
                                "初始化 Nacos ConfigService 失败: " + e.getMessage());
                    }
                }
            }
        }
        return configService;
    }
}
