package com.xingshu.mcp.admin.spi;

import java.util.Set;

/**
 * 网关服务清单存储扩展点（SPI）：维护「哪些 MCP 服务当前对网关可见」。
 *
 * <p>默认实现为 {@link com.xingshu.mcp.admin.nacos.ServiceListPublisher}
 * （Nacos 配置 mcp-gateway-service-list.json）。接入其他配置中心或数据库时，
 * 实现本接口并注册为 Bean 即可，网关侧只需保持同一份清单契约。</p>
 */
public interface ServiceListStore {

    /** 实现标识，如 nacos。 */
    String id();

    /** 是否已完成配置、可读写清单。 */
    boolean available();

    /** 不可用原因（available() 为 true 时返回 null）。 */
    String unavailableReason();

    /** 读取当前清单（不存在返回空集）。 */
    Set<String> currentServiceNames();

    /** 全量发布清单。 */
    void publish(Set<String> serviceNames);

    /** 原子化上线一个服务，返回发布后的全量清单。 */
    Set<String> online(String serviceName);

    /** 原子化下线一个服务，返回发布后的全量清单。 */
    Set<String> offline(String serviceName);
}
