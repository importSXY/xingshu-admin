package com.xingshu.mcp.admin.nacos;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ServiceListStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

/**
 * 网关服务清单发布（03 篇 §4.5）：
 * 服务「上线/下线」= 全量发布 Nacos 配置 mcp-gateway-service-list.json（group mcp-gateway）。
 * 冲突保护：本地锁串行化（一期单实例部署），发布前先读现值由调用方做合并。
 */
@Slf4j
@Component
public class ServiceListPublisher implements ServiceListStore {

    private static final long GET_CONFIG_TIMEOUT_MS = 5000L;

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
    public Set<String> currentServiceNames() {
        try {
            String content = configService().getConfig(
                    props.getServiceList().getDataId(), props.getServiceList().getGroup(), GET_CONFIG_TIMEOUT_MS);
            if (content == null || content.isBlank()) {
                return new LinkedHashSet<>();
            }
            JsonNode node = objectMapper.readTree(content);
            Set<String> names = new LinkedHashSet<>();
            if (node.has("serviceNames") && node.get("serviceNames").isArray()) {
                node.get("serviceNames").forEach(n -> names.add(n.asText()));
            }
            return names;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR, "读取服务清单配置失败: " + e.getMessage());
        }
    }

    /** 全量发布清单 {"serviceNames":[...]}。 */
    public void publish(Set<String> serviceNames) {
        synchronized (publishLock) {
            publishInternal(serviceNames);
        }
    }

    /** 原子化「上线一个服务」：读现值 → 增加 → 发布（锁内执行避免并发覆盖）。 */
    public Set<String> online(String serviceName) {
        synchronized (publishLock) {
            Set<String> names = currentServiceNames();
            names.add(serviceName);
            publishInternal(names);
            return names;
        }
    }

    /** 原子化「下线一个服务」。 */
    public Set<String> offline(String serviceName) {
        synchronized (publishLock) {
            Set<String> names = currentServiceNames();
            names.remove(serviceName);
            publishInternal(names);
            return names;
        }
    }

    private void publishInternal(Set<String> names) {
        try {
            String content = objectMapper.writeValueAsString(
                    objectMapper.createObjectNode().putPOJO("serviceNames", names));
            boolean ok = configService().publishConfig(
                    props.getServiceList().getDataId(), props.getServiceList().getGroup(), content, "json");
            if (!ok) {
                throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR, "Nacos publishConfig 返回 false");
            }
            log.info("服务清单已发布: {}", names);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVICE_LIST_PUBLISH_ERROR, "服务清单发布失败: " + e.getMessage());
        }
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
