package com.xingshu.mcp.admin.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.common.ToolNameValidator;
import com.xingshu.mcp.admin.monitor.InstanceSnapshotHolder.InstanceState;
import com.xingshu.mcp.admin.monitor.InstanceSnapshotHolder.TimestampedMetrics;
import com.xingshu.mcp.admin.monitor.model.MetricsRow;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 监控聚合查询：内存快照 → 概览/服务维度/实例维度视图。
 * QPS 与成功率序列由相邻 10s 快照的累计值差分，按 5 分钟桶聚合（最近 1h）。
 */
@Service
@RequiredArgsConstructor
public class MonitorService {

    private static final long BUCKET_MS = 5 * 60_000L;
    private static final int BUCKET_COUNT = 12;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.systemDefault());

    private final GatewayInstanceService instanceService;
    private final InstanceSnapshotHolder holder;

    /**
     * 集群概览（监控大盘顶部指标 + 图表 + 排行）。
     */
    public Map<String, Object> overview() {
        List<GatewayInstance> instances = instanceService.listAll();
        int online = 0, offline = 0, disabled = 0;
        Map<String, ToolAgg> toolAggs = new HashMap<>();
        Set<String> registeredTools = new HashSet<>();
        for (GatewayInstance instance : instances) {
            if ("DISABLED".equalsIgnoreCase(instance.getStatus())) {
                disabled++;
                continue;
            }
            InstanceState state = holder.state(instance.getId());
            if (state.isOnline()) {
                online++;
                mergeRows(toolAggs, state.getLastMetrics());
                registeredTools.addAll(state.getLastRegisteredTools());
            } else {
                offline++;
            }
        }
        /*
         * 工具总数以运行时已注册清单（/internal/gateway/tools 并集）为准：
         * 指标行仅覆盖「启动以来被调用过」的工具，直接用作总数会与工具目录对不上。
         * max 兜底：/tools 拉取持续失败时退化为旧口径（注册集 ⊇ 被调用集，正常时取前者）。
         */
        Set<String> registeredServices = new HashSet<>();
        for (String name : registeredTools) {
            String service = serviceOf(name);
            if (service != null) {
                registeredServices.add(service);
            }
        }

        long totalCalls = toolAggs.values().stream().mapToLong(t -> t.total).sum();
        long totalSuccess = toolAggs.values().stream().mapToLong(t -> t.success).sum();
        long totalFail = toolAggs.values().stream().mapToLong(t -> t.fail).sum();
        double successRate = totalCalls == 0 ? 100.0 : round2(totalSuccess * 100.0 / totalCalls);
        double avgLatency = totalCalls == 0 ? 0 :
                round2(toolAggs.values().stream().mapToDouble(t -> t.latencyWeightSum).sum() / totalCalls);
        long maxLatency = toolAggs.values().stream().mapToLong(t -> t.maxLatency).max().orElse(0);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("instances", Map.of("total", instances.size(), "online", online,
                "offline", offline, "disabled", disabled));
        result.put("totalTools", Math.max(registeredTools.size(), toolAggs.size()));
        result.put("serviceCount", Math.max(registeredServices.size(),
                toolAggs.values().stream().map(t -> t.service).filter(s -> s != null).distinct().count()));
        result.put("totalCalls", totalCalls);
        result.put("successRate", successRate);
        result.put("avgLatencyMs", avgLatency);
        result.put("maxLatencyMs", maxLatency);
        result.put("hourCallCount", hourCallCount(instances));
        result.put("qpsSeries", qpsSeries(instances, null));
        result.put("services", serviceRows(toolAggs));
        result.put("topTools", topTools(toolAggs));
        result.put("topErrors", topErrors(toolAggs));
        result.put("servicesHealth", servicesHealth(toolAggs));
        result.put("updatedAt", Instant.now().toString());
        return result;
    }

    /**
     * 单服务维度聚合（服务健康度评估）。
     */
    public Map<String, Object> serviceDetail(String serviceName) {
        Map<String, ToolAgg> toolAggs = new HashMap<>();
        List<Map<String, Object>> instanceViews = new ArrayList<>();
        Set<String> registeredTools = new HashSet<>();
        List<GatewayInstance> instances = instanceService.listEnabled();
        for (GatewayInstance instance : instances) {
            InstanceState state = holder.state(instance.getId());
            if (state.isOnline()) {
                registeredTools.addAll(state.getLastRegisteredTools());
            }
            List<MetricsRow> rows = state.getLastMetrics().stream()
                    .filter(r -> serviceName.equals(r.getService()))
                    .toList();
            mergeRows(toolAggs, rows);
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", instance.getId());
            view.put("baseUrl", instance.getBaseUrl());
            view.put("online", state.isOnline());
            view.put("toolRows", rows.size());
            instanceViews.add(view);
        }
        long total = toolAggs.values().stream().mapToLong(t -> t.total).sum();
        long success = toolAggs.values().stream().mapToLong(t -> t.success).sum();
        long fail = toolAggs.values().stream().mapToLong(t -> t.fail).sum();

        List<Map<String, Object>> tools = toolAggs.values().stream()
                .sorted(Comparator.comparingLong((ToolAgg t) -> t.total).reversed())
                .map(this::toToolView).toList();

        /*
         * 与 overview() 同口径：工具数以运行时已注册清单（{service}_tools_{tool}）为准，
         * 指标行仅覆盖「启动以来被调用过」的工具，直接用作总数会与工具目录对不上；
         * max 兜底：/tools 拉取持续失败时退化为旧口径（注册集 ⊇ 被调用集，正常时取前者）。
         */
        long registeredCount = 0;
        for (String name : registeredTools) {
            if (serviceName.equals(serviceOf(name))) {
                registeredCount++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("service", serviceName);
        result.put("toolCount", Math.max(registeredCount, toolAggs.size()));
        result.put("total", total);
        result.put("success", success);
        result.put("fail", fail);
        result.put("successRate", total == 0 ? 100.0 : round2(success * 100.0 / total));
        result.put("avgLatencyMs", total == 0 ? 0
                : round2(toolAggs.values().stream().mapToDouble(t -> t.latencyWeightSum).sum() / total));
        result.put("maxLatencyMs", toolAggs.values().stream().mapToLong(t -> t.maxLatency).max().orElse(0));
        result.put("tools", tools);
        result.put("instances", instanceViews);
        result.put("qpsSeries", qpsSeries(instances, serviceName));
        return result;
    }

    /**
     * 实例状态列表（含清单生效状态）。
     */
    public List<Map<String, Object>> instances() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (GatewayInstance instance : instanceService.listAll()) {
            InstanceState state = holder.state(instance.getId());
            String status = "DISABLED".equalsIgnoreCase(instance.getStatus())
                    ? "DISABLED" : (state.isOnline() ? "ONLINE" : "OFFLINE");
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", instance.getId());
            view.put("name", instance.getName());
            view.put("baseUrl", instance.getBaseUrl());
            view.put("envTag", instance.getEnvTag());
            view.put("status", status);
            view.put("consecutiveFailures", state.getFailures().get());
            view.put("lastSuccessTime", state.getLastSuccessTime() == null ? null : state.getLastSuccessTime().toString());
            view.put("lastError", state.getLastError());
            view.put("serviceList", extractServiceNames(state.getLastServiceList()));
            result.add(view);
        }
        return result;
    }

    // ------------------------------------------------------------------
    // 聚合内部实现
    // ------------------------------------------------------------------

    /** 注册工具名 {service}_tools_{tool} → 服务名；格式不匹配返回 null。 */
    private static String serviceOf(String registeredName) {
        int idx = registeredName.indexOf(ToolNameValidator.TOOLS_SEPARATOR);
        return idx > 0 ? registeredName.substring(0, idx) : null;
    }

    /** 按运行时工具名合并多实例指标行。 */
    private void mergeRows(Map<String, ToolAgg> aggs, List<MetricsRow> rows) {
        for (MetricsRow row : rows) {
            ToolAgg agg = aggs.computeIfAbsent(row.getToolName(), k -> new ToolAgg());
            agg.toolName = row.getToolName();
            agg.service = row.getService();
            agg.total += row.getTotal();
            agg.success += row.getSuccess();
            agg.fail += row.getFail();
            agg.latencyWeightSum += row.getAvgLatencyMs() * row.getTotal();
            agg.maxLatency = Math.max(agg.maxLatency, row.getMaxLatencyMs());
            if (row.getLastError() != null) {
                agg.lastError = row.getLastError();
            }
        }
    }

    /** 最近 1h 调用量：各实例首末快照差分求和。 */
    private long hourCallCount(List<GatewayInstance> instances) {
        long sum = 0;
        for (GatewayInstance instance : instances) {
            List<TimestampedMetrics> samples = holder.recentSamples(instance.getId());
            if (samples.size() < 2) {
                continue;
            }
            sum += deltaCalls(samples.get(0).metrics(), samples.get(samples.size() - 1).metrics());
        }
        return sum;
    }

    /**
     * 5 分钟粒度调用次数 / QPS / 成功率序列（12 桶，升序）；serviceName 非 null 时仅统计该服务。
     * <p>calls 是本桶的原始调用次数：qps = calls / 300 并四舍五入到两位小数，
     * 低流量下（1 次调用 = 0.0033）会被抹成 0，前端据此判断"有没有流量"会误判。
     */
    private List<Map<String, Object>> qpsSeries(List<GatewayInstance> instances, String serviceName) {
        long now = System.currentTimeMillis();
        long alignedEnd = (now / BUCKET_MS) * BUCKET_MS;
        Map<Long, long[]> buckets = new TreeMap<>(); // bucketStart → [calls, success]
        for (int i = BUCKET_COUNT - 1; i >= 0; i--) {
            buckets.put(alignedEnd - i * BUCKET_MS, new long[2]);
        }
        for (GatewayInstance instance : instances) {
            List<TimestampedMetrics> samples = holder.recentSamples(instance.getId());
            for (int i = 1; i < samples.size(); i++) {
                long bucketStart = (samples.get(i).at().toEpochMilli() / BUCKET_MS) * BUCKET_MS;
                long[] bucket = buckets.get(bucketStart);
                if (bucket == null) {
                    continue;
                }
                bucket[0] += delta(samples.get(i - 1).metrics(), samples.get(i).metrics(), false, serviceName);
                bucket[1] += delta(samples.get(i - 1).metrics(), samples.get(i).metrics(), true, serviceName);
            }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        buckets.forEach((start, v) -> {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("time", HH_MM.format(Instant.ofEpochMilli(start)));
            point.put("calls", v[0]);
            point.put("qps", round2(v[0] / (BUCKET_MS / 1000.0)));
            point.put("successRate", v[0] == 0 ? 100.0 : round2(v[1] * 100.0 / v[0]));
            series.add(point);
        });
        return series;
    }

    /** 服务实时明细：toolAggs 按 service 二次聚合（大盘「服务实时明细」表）。 */
    private List<Map<String, Object>> serviceRows(Map<String, ToolAgg> toolAggs) {
        Map<String, ToolAgg> byService = new HashMap<>();
        toolAggs.values().forEach(t -> {
            ToolAgg agg = byService.computeIfAbsent(t.service, k -> {
                ToolAgg a = new ToolAgg();
                a.service = t.service;
                return a;
            });
            agg.total += t.total;
            agg.success += t.success;
            agg.fail += t.fail;
            agg.latencyWeightSum += t.latencyWeightSum;
            agg.maxLatency = Math.max(agg.maxLatency, t.maxLatency);
        });
        return byService.values().stream()
                .sorted(Comparator.comparingLong((ToolAgg t) -> t.total).reversed())
                .map(t -> {
                    Map<String, Object> view = new LinkedHashMap<String, Object>();
                    view.put("service", t.service);
                    view.put("calls", t.total);
                    view.put("success", t.success);
                    view.put("fail", t.fail);
                    view.put("successRate", t.total == 0 ? 100.0 : round2(t.success * 100.0 / t.total));
                    view.put("avgLatencyMs", t.total == 0 ? 0 : round2(t.latencyWeightSum / t.total));
                    view.put("maxLatencyMs", t.maxLatency);
                    return view;
                }).toList();
    }

    private List<Map<String, Object>> topTools(Map<String, ToolAgg> toolAggs) {
        return toolAggs.values().stream()
                .sorted(Comparator.comparingLong((ToolAgg t) -> t.total).reversed())
                .limit(10)
                .map(this::toToolView).toList();
    }

    /** 失败 TOP5：按服务聚合。 */
    private List<Map<String, Object>> topErrors(Map<String, ToolAgg> toolAggs) {
        Map<String, long[]> byService = new HashMap<>();
        Map<String, String> lastError = new HashMap<>();
        toolAggs.values().forEach(t -> {
            if (t.fail > 0) {
                byService.computeIfAbsent(t.service, k -> new long[1])[0] += t.fail;
                lastError.put(t.service, t.lastError);
            }
        });
        return byService.entrySet().stream()
                .sorted(Map.Entry.<String, long[]>comparingByValue(Comparator.comparingLong(v -> v[0])).reversed())
                .limit(5)
                .map(e -> {
                    Map<String, Object> view = new LinkedHashMap<String, Object>();
                    view.put("service", e.getKey());
                    view.put("failCount", e.getValue()[0]);
                    view.put("lastError", lastError.get(e.getKey()));
                    return view;
                }).toList();
    }

    /** 服务健康度计数：>=99.5 healthy / >=95 warning / <95 unhealthy。 */
    private Map<String, Long> servicesHealth(Map<String, ToolAgg> toolAggs) {
        Map<String, long[]> byService = new HashMap<>();
        toolAggs.values().forEach(t -> {
            long[] v = byService.computeIfAbsent(t.service, k -> new long[2]);
            v[0] += t.total;
            v[1] += t.success;
        });
        long healthy = 0, warning = 0, unhealthy = 0;
        for (long[] v : byService.values()) {
            double rate = v[0] == 0 ? 100.0 : v[1] * 100.0 / v[0];
            if (rate >= 99.5) {
                healthy++;
            } else if (rate >= 95) {
                warning++;
            } else {
                unhealthy++;
            }
        }
        return Map.of("healthy", healthy, "warning", warning, "unhealthy", unhealthy);
    }

    private Map<String, Object> toToolView(ToolAgg t) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("toolName", t.toolName);
        view.put("service", t.service);
        view.put("total", t.total);
        view.put("fail", t.fail);
        view.put("successRate", t.total == 0 ? 100.0 : round2(t.success * 100.0 / t.total));
        view.put("avgLatencyMs", t.total == 0 ? 0 : round2(t.latencyWeightSum / t.total));
        view.put("maxLatencyMs", t.maxLatency);
        view.put("lastError", t.lastError);
        return view;
    }

    private long deltaCalls(List<MetricsRow> before, List<MetricsRow> after) {
        return delta(before, after, false, null);
    }

    /** 相邻快照同工具累计值差分（实例重启导致回落时取 0）；serviceName 非 null 时仅统计该服务。 */
    private long delta(List<MetricsRow> before, List<MetricsRow> after, boolean successField, String serviceName) {
        Map<String, Long> beforeMap = new HashMap<>();
        before.stream()
                .filter(r -> serviceName == null || serviceName.equals(r.getService()))
                .forEach(r -> beforeMap.put(r.getToolName(), successField ? r.getSuccess() : r.getTotal()));
        long sum = 0;
        for (MetricsRow row : after) {
            if (serviceName != null && !serviceName.equals(row.getService())) {
                continue;
            }
            long current = successField ? row.getSuccess() : row.getTotal();
            long previous = beforeMap.getOrDefault(row.getToolName(), 0L);
            if (current > previous) {
                sum += current - previous;
            }
        }
        return sum;
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    /** 网关 /internal/gateway/service-list 返回 {serviceNames, source, ...}，前端只需服务名数组。 */
    private static Object extractServiceNames(JsonNode serviceList) {
        if (serviceList == null || serviceList.isNull()) {
            return null;
        }
        if (serviceList.isArray()) {
            return serviceList;
        }
        JsonNode names = serviceList.path("serviceNames");
        return names.isArray() ? names : null;
    }

    /** 工具聚合累加器。 */
    private static class ToolAgg {
        String toolName;
        String service;
        long total;
        long success;
        long fail;
        double latencyWeightSum;
        long maxLatency;
        String lastError;
    }
}
