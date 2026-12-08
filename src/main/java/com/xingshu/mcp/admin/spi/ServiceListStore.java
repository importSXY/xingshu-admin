package com.xingshu.mcp.admin.spi;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 网关服务清单存储扩展点（SPI）：维护「哪些 MCP 服务当前对网关可见」，以及每个服务归属的虚拟 MCP Server 分组。
 *
 * <p>默认实现为 {@link com.xingshu.mcp.admin.nacos.ServiceListPublisher}
 * （Nacos 配置 mcp-gateway-service-list.json）。接入其他配置中心或数据库时，
 * 实现本接口并注册为 Bean 即可，网关侧只需保持同一份清单契约。</p>
 *
 * <p>分组语义：网关为每个分组暴露独立端点（{@code default} → {@code /mcp}，其余 → {@code /mcp/{group}}），
 * 服务只会出现在其所属分组的工具列表中。实现可选择只支持单组（default），新接口均提供默认实现兜底。</p>
 */
public interface ServiceListStore {

    /** 默认分组：兼容历史单 Server 的端点 /mcp。 */
    String DEFAULT_GROUP = "default";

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

    // ------------------------------------------------------------------
    // 分组能力（可选实现）：默认退化为单组，保证旧实现无需改动即可编译/运行
    // ------------------------------------------------------------------

    /** 当前分组视图：分组名 → 服务集合。默认把全量清单归入 default。 */
    default Map<String, Set<String>> currentAssignments() {
        Map<String, Set<String>> assignments = new LinkedHashMap<>();
        assignments.put(DEFAULT_GROUP, new LinkedHashSet<>(currentServiceNames()));
        return assignments;
    }

    /** 全量发布分组清单。默认忽略分组，发布并集。 */
    default void publishAssignments(Map<String, Set<String>> assignments) {
        Set<String> union = new LinkedHashSet<>();
        assignments.values().forEach(union::addAll);
        publish(union);
    }

    /** 原子化把服务放入指定分组（从其他分组移出），返回发布后的全量清单。默认退化为不分组的 online。 */
    default Set<String> online(String serviceName, String group) {
        return online(serviceName);
    }

}
