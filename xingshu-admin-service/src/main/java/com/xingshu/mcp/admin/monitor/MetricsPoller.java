package com.xingshu.mcp.admin.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.monitor.model.MetricsRow;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 实例指标轮询器（03 篇 §7）：
 * 固定 10s 周期并发轮询所有 ENABLED 实例的
 * /internal/gateway/metrics 与 /internal/gateway/service-list（X-Internal-Token 头），
 * 随后拉取 /internal/gateway/tools 已注册清单用于工具总数对账（失败不影响在线判定）。
 * 连续 3 次失败标记 OFFLINE，展示最后已知数据。
 */
@Slf4j
@Component
public class MetricsPoller {

    private final GatewayInstanceService instanceService;
    private final GatewayInternalClient internalClient;
    private final InstanceSnapshotHolder holder;
    private final ExecutorService executor;

    public MetricsPoller(GatewayInstanceService instanceService,
                         GatewayInternalClient internalClient,
                         InstanceSnapshotHolder holder) {
        this.instanceService = instanceService;
        this.internalClient = internalClient;
        this.holder = holder;
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "gateway-metrics-poller");
            t.setDaemon(true);
            return t;
        });
    }

    @Scheduled(fixedDelay = 10_000)
    public void pollAll() {
        List<GatewayInstance> instances = instanceService.listEnabled();
        if (instances.isEmpty()) {
            return;
        }
        List<CompletableFuture<Void>> futures = instances.stream()
                .map(instance -> CompletableFuture.runAsync(() -> pollOne(instance), executor))
                .toList();
        // 等待本轮全部完成再进入下一周期，避免任务堆积
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .exceptionally(e -> {
                    log.warn("本轮监控轮询存在失败: {}", e.getMessage());
                    return null;
                })
                .join();
    }

    private void pollOne(GatewayInstance instance) {
        try {
            List<MetricsRow> metrics = internalClient.fetchMetrics(instance);
            JsonNode serviceList = internalClient.fetchServiceList(instance);
            holder.recordSuccess(instance.getId(), metrics, serviceList);
        } catch (Exception e) {
            holder.recordFailure(instance.getId(), e.getMessage());
            log.debug("实例 [{}] 轮询失败: {}", instance.getBaseUrl(), e.getMessage());
            return;
        }
        // 已注册工具清单为对账辅助信息：拉取失败仅保留上次值，不参与在线判定
        try {
            holder.recordTools(instance.getId(), extractToolNames(internalClient.fetchTools(instance)));
        } catch (Exception e) {
            log.debug("实例 [{}] 工具清单拉取失败: {}", instance.getBaseUrl(), e.getMessage());
        }
    }

    /** /internal/gateway/tools 返回 [{name, toolName, service, ...}]，聚合只需注册名。 */
    private static List<String> extractToolNames(JsonNode tools) {
        List<String> names = new ArrayList<>();
        if (tools != null && tools.isArray()) {
            for (JsonNode row : tools) {
                String name = row.path("name").asText(null);
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
        }
        return names;
    }
}
