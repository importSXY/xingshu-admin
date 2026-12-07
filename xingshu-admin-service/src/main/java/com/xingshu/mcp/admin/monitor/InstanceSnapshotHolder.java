package com.xingshu.mcp.admin.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.monitor.model.MetricsRow;
import lombok.Data;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 实例监控快照持有（内存，不落库）：
 * - 每实例最近 1h 的 10s 原始快照（环形，容量 360），5 分钟粒度聚合在查询时计算；
 * - 连续 3 次轮询失败 → OFFLINE，保留最后已知数据。
 */
@Component
public class InstanceSnapshotHolder {

    /** 连续失败阈值 */
    public static final int OFFLINE_FAILURE_THRESHOLD = 3;
    /** 保留时长 */
    private static final long RETENTION_MS = 3600_000L;
    /** 环形容量（1h / 10s） */
    private static final int RING_CAPACITY = 360;

    private final Map<Long, InstanceState> states = new ConcurrentHashMap<>();

    public InstanceState state(Long instanceId) {
        return states.computeIfAbsent(instanceId, id -> new InstanceState());
    }

    public Map<Long, InstanceState> allStates() {
        return states;
    }

    /** 轮询成功：刷新指标快照与清单状态，失败计数清零。 */
    public void recordSuccess(Long instanceId, List<MetricsRow> metrics, JsonNode serviceList) {
        InstanceState state = state(instanceId);
        state.setOnline(true);
        state.failures.set(0);
        state.setLastSuccessTime(Instant.now());
        state.setLastError(null);
        state.setLastMetrics(metrics);
        if (serviceList != null) {
            state.setLastServiceList(serviceList);
        }
        synchronized (state.ring) {
            state.ring.addLast(new TimestampedMetrics(Instant.now(), metrics));
            while (state.ring.size() > RING_CAPACITY) {
                state.ring.removeFirst();
            }
        }
    }

    /** 记录实例当前已注册工具名（对账用辅助信息，拉取失败时保留上次值，不影响在线判定）。 */
    public void recordTools(Long instanceId, List<String> toolNames) {
        state(instanceId).setLastRegisteredTools(toolNames);
    }

    /** 记录实例上报的消费端活跃度快照（拓扑用辅助信息，拉取失败时保留上次值）。 */
    public void recordConsumers(Long instanceId, JsonNode consumers) {
        if (consumers != null && consumers.isArray()) {
            state(instanceId).setLastConsumers(consumers);
        }
    }

    /** 轮询失败：连续 3 次后标记 OFFLINE（保留最后已知数据）。 */
    public void recordFailure(Long instanceId, String error) {
        InstanceState state = state(instanceId);
        int failures = state.failures.incrementAndGet();
        state.setLastError(error);
        if (failures >= OFFLINE_FAILURE_THRESHOLD) {
            state.setOnline(false);
        }
    }

    /** 某实例最近 1h 快照（时间升序）。 */
    public List<TimestampedMetrics> recentSamples(Long instanceId) {
        InstanceState state = state(instanceId);
        long cutoff = System.currentTimeMillis() - RETENTION_MS;
        List<TimestampedMetrics> result = new ArrayList<>();
        synchronized (state.ring) {
            for (TimestampedMetrics sample : state.ring) {
                if (sample.at.toEpochMilli() >= cutoff) {
                    result.add(sample);
                }
            }
        }
        return result;
    }

    public record TimestampedMetrics(Instant at, List<MetricsRow> metrics) {
    }

    /**
     * 单实例状态。
     */
    @Data
    public static class InstanceState {
        private volatile boolean online;
        private final AtomicInteger failures = new AtomicInteger();
        private volatile Instant lastSuccessTime;
        private volatile String lastError;
        private volatile List<MetricsRow> lastMetrics = List.of();
        private volatile JsonNode lastServiceList;
        /** 实例运行时已注册工具名（{service}_tools_{tool}），来自 /internal/gateway/tools。 */
        private volatile List<String> lastRegisteredTools = List.of();
        /** 实例上报的消费端活跃度快照，来自 /internal/gateway/consumers。 */
        private volatile JsonNode lastConsumers;
        private final Deque<TimestampedMetrics> ring = new ArrayDeque<>();
    }
}
