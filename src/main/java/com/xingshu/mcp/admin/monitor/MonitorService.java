package com.xingshu.mcp.admin.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.common.ToolNameValidator;
import com.xingshu.mcp.admin.monitor.InstanceSnapshotHolder.InstanceState;
import com.xingshu.mcp.admin.monitor.InstanceSnapshotHolder.TimestampedMetrics;
import com.xingshu.mcp.admin.monitor.entity.GatewayConsumerDaily;
import com.xingshu.mcp.admin.monitor.entity.GatewayConsumerStat;
import com.xingshu.mcp.admin.monitor.model.MetricsRow;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import com.xingshu.mcp.admin.tenant.dto.CallBucketRow;
import com.xingshu.mcp.admin.tenant.dto.CallStatsRow;
import com.xingshu.mcp.admin.tenant.mapper.GatewayCallLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 监控聚合查询：内存快照 → 概览/服务维度/实例维度视图。
 * QPS 与成功率序列由相邻 10s 快照的累计值差分，按 5 分钟桶聚合（最近 1h）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonitorService {

    private static final long BUCKET_MS = 5 * 60_000L;
    private static final int BUCKET_COUNT = 12;
    /** 消费端活跃窗口：与网关侧保持一致（5 分钟内有请求即视为活跃）。 */
    private static final Duration ACTIVE_WINDOW = Duration.ofMinutes(5);
    /** 消费端列表最多返回条数（拓扑只展示前几个，其余靠总数体现）。 */
    private static final int MAX_CONSUMER_ROWS = 50;
    /** 消费端趋势回传天数（含今天）。 */
    private static final int TREND_DAYS = 7;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.systemDefault());

    private final GatewayInstanceService instanceService;
    private final InstanceSnapshotHolder holder;
    private final ConsumerStatService consumerStatService;
    /** 调用明细：仪表盘的调用量与曲线以落库明细为准，与「调用日志」页同源。 */
    private final GatewayCallLogMapper callLogMapper;
    /** 调用明细统计失败告警节流（表未建时不希望每 10s 刷一条 WARN）。 */
    private final AtomicLong lastCallLogWarnAt = new AtomicLong(0);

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
        /*
         * 1h 调用量/失败数取「调用明细」口径：与调用日志页的 stats(1) 是同一张表、同一个窗口，
         * 两页数字从此一致，且网关/管理端重启都不会丢历史。
         * 明细为空（call-log 上报未开启或窗口内确实没有调用）时回退到内存快照差分，避免仪表盘整块空掉。
         */
        CallStatsRow hour = hourStats();
        long hourCalls = hour == null || hour.getTotal() == null ? 0 : hour.getTotal();
        result.put("hourCallCount", hourCalls > 0 ? hourCalls : hourCallCount(instances));
        result.put("hourFailCount", hour == null || hour.getBlocked() == null ? 0 : hour.getBlocked());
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
            /*
             * 实例级工具视图：拓扑需要区分「同一服务名由哪个实例暴露了哪些工具」。
             * 以运行时注册清单为准（{service}_tools_{tool}），serviceList 仅作兜底；
             * 调用量/成功率取该实例自己的累计指标，不与其他实例合并。
             */
            List<Map<String, Object>> services = instanceServices(state);
            view.put("toolCount", services.stream().mapToInt(s -> (Integer) s.get("toolCount")).sum());
            view.put("services", services);
            result.add(view);
        }
        return result;
    }

    /** 单实例按服务聚合：已注册工具名 + 该实例自身的累计调用指标。 */
    private List<Map<String, Object>> instanceServices(InstanceState state) {
        Map<String, List<String>> toolsByService = new LinkedHashMap<>();
        for (String name : state.getLastRegisteredTools()) {
            String service = serviceOf(name);
            if (service == null) {
                continue;
            }
            String tool = name.substring(service.length() + ToolNameValidator.TOOLS_SEPARATOR.length());
            toolsByService.computeIfAbsent(service, k -> new ArrayList<>()).add(tool);
        }
        Map<String, long[]> callByService = new LinkedHashMap<>();
        for (MetricsRow row : state.getLastMetrics()) {
            String service = row.getService();
            if (service == null) {
                continue;
            }
            long[] agg = callByService.computeIfAbsent(service, k -> new long[2]);
            agg[0] += row.getTotal();
            agg[1] += row.getSuccess();
        }
        /*
         * /tools 拉取失败时（注册清单为空）退回配置清单：工具数未知，calls 仍按指标给出，
         * 前端据此展示「服务已知、工具未回读」，而不是把实例画成没有服务。
         */
        if (toolsByService.isEmpty()) {
            JsonNode names = extractServiceNames(state.getLastServiceList());
            if (names != null) {
                for (JsonNode name : names) {
                    String service = name.asText(null);
                    if (service != null && !service.isBlank()) {
                        toolsByService.putIfAbsent(service, List.of());
                    }
                }
            }
        }
        List<Map<String, Object>> services = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : toolsByService.entrySet()) {
            String service = entry.getKey();
            List<String> tools = entry.getValue();
            long[] agg = callByService.getOrDefault(service, new long[2]);
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("service", service);
            view.put("toolCount", tools.size());
            view.put("tools", tools);
            view.put("calls", agg[0]);
            view.put("successRate", agg[0] == 0 ? 100.0 : round2(agg[1] * 100.0 / agg[0]));
            services.add(view);
        }
        services.sort(Comparator.comparingLong((Map<String, Object> s) -> (Long) s.get("calls")).reversed());
        return services;
    }

    /**
     * 消费端（MCP 客户端）活跃度：读取落库的累计统计，按客户端名跨实例合并，并附最近 7 天趋势。
     * <p>数据来自 {@link ConsumerStatService}（网关读数增量累加），网关重启不清零；
     * 库为空时（首次上线或网关未上报）回退到本轮内存快照，避免页面突然空掉。</p>
     * <p>网关不鉴权，只能给出「客户端自报头 / User-Agent 产品名 + 来源地址」级别的身份，
     * 因此这里的调用量是 MCP 端点请求数，不等于工具调用数；仅供拓扑展示与排查。</p>
     */
    public Map<String, Object> consumers() {
        List<GatewayInstance> instances = instanceService.listEnabled();
        Map<Long, String> instanceNames = new LinkedHashMap<>();
        for (GatewayInstance instance : instances) {
            instanceNames.put(instance.getId(), instance.getName());
        }
        Map<String, ConsumerAgg> aggs = new LinkedHashMap<>();
        Set<Long> contributing = new LinkedHashSet<>();
        try {
            for (GatewayConsumerStat stat : consumerStatService.listByInstances(instanceNames.keySet())) {
                ConsumerAgg agg = aggs.computeIfAbsent(stat.getConsumerName(), ConsumerAgg::new);
                agg.requests += stat.getRequests() == null ? 0 : stat.getRequests();
                agg.failures += stat.getFailures() == null ? 0 : stat.getFailures();
                agg.lastSeen = later(agg.lastSeen, toInstant(stat.getLastSeen()));
                agg.firstSeen = earlier(agg.firstSeen, toInstant(stat.getFirstSeen()));
                agg.userAgent = firstNonBlank(agg.userAgent, stat.getUserAgent());
                for (String address : splitAddresses(stat.getAddresses())) {
                    if (agg.addresses.size() < 4) {
                        agg.addresses.add(address);
                    }
                }
                String instanceName = instanceNames.get(stat.getInstanceId());
                if (instanceName != null) {
                    agg.instances.add(instanceName);
                    contributing.add(stat.getInstanceId());
                }
            }
        } catch (Exception e) {
            // 未执行升级脚本 / 数据库暂时不可用时降级到内存快照，监控页不整体报错
            log.debug("消费端统计查询失败，回退内存快照: {}", e.getMessage());
            aggs.clear();
            contributing.clear();
        }
        if (aggs.isEmpty()) {
            collectSnapshotConsumers(instances, aggs, contributing);
        }
        Instant now = Instant.now();
        Instant activeSince = now.minus(ACTIVE_WINDOW);
        List<ConsumerAgg> top = aggs.values().stream()
                .sorted(Comparator.comparing((ConsumerAgg a) -> a.lastSeen,
                        Comparator.nullsFirst(Comparator.naturalOrder())).reversed()
                        .thenComparing(Comparator.comparingLong((ConsumerAgg a) -> a.requests).reversed()))
                .limit(MAX_CONSUMER_ROWS)
                .toList();
        Map<String, Map<LocalDate, Long>> trend = trendByConsumer(top.stream().map(a -> a.name).toList());
        List<Map<String, Object>> items = top.stream()
                .map(agg -> agg.toView(activeSince, trendOf(trend, agg.name)))
                .toList();
        long active = items.stream().filter(item -> Boolean.TRUE.equals(item.get("active"))).count();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", items.size());
        result.put("active", active);
        result.put("instances", contributing.size());
        result.put("items", items);
        result.put("updatedAt", now.toString());
        return result;
    }

    /** 库为空时的兜底：直接用本轮内存快照（与落库前的行为一致）。 */
    private void collectSnapshotConsumers(List<GatewayInstance> instances,
                                          Map<String, ConsumerAgg> aggs, Set<Long> contributing) {
        for (GatewayInstance instance : instances) {
            InstanceState state = holder.state(instance.getId());
            JsonNode rows = state.getLastConsumers();
            if (rows == null || !rows.isArray()) {
                continue;
            }
            contributing.add(instance.getId());
            for (JsonNode row : rows) {
                String name = row.path("name").asText(null);
                if (name == null || name.isBlank()) {
                    continue;
                }
                ConsumerAgg agg = aggs.computeIfAbsent(name, ConsumerAgg::new);
                agg.requests += row.path("requests").asLong(0);
                agg.failures += row.path("failures").asLong(0);
                agg.lastSeen = later(agg.lastSeen, parseInstant(row.path("lastSeen").asText(null)));
                agg.firstSeen = earlier(agg.firstSeen, parseInstant(row.path("firstSeen").asText(null)));
                agg.userAgent = firstNonBlank(agg.userAgent, row.path("userAgent").asText(null));
                String address = row.path("address").asText(null);
                if (address != null && !address.isBlank() && agg.addresses.size() < 4) {
                    agg.addresses.add(address);
                }
                agg.instances.add(instance.getName());
                JsonNode endpoints = row.path("endpoints");
                if (endpoints.isArray()) {
                    for (JsonNode endpoint : endpoints) {
                        String path = endpoint.asText(null);
                        if (path != null && !path.isBlank() && agg.endpoints.size() < 8) {
                            agg.endpoints.add(path);
                        }
                    }
                }
            }
        }
    }

    /** 最近 7 天趋势：客户端名 → (日期 → 请求数)。 */
    private Map<String, Map<LocalDate, Long>> trendByConsumer(List<String> names) {
        Map<String, Map<LocalDate, Long>> result = new HashMap<>();
        List<GatewayConsumerDaily> rows = consumerStatService.recentDaily(names,
                LocalDate.now().minusDays(TREND_DAYS - 1L));
        for (GatewayConsumerDaily row : rows) {
            result.computeIfAbsent(row.getConsumerName(), k -> new HashMap<>())
                    .merge(row.getStatDate(), row.getRequests() == null ? 0 : row.getRequests(), Long::sum);
        }
        return result;
    }

    /** 补齐 7 个自然日（无调用的日期补 0），前端直接画柱状/折线。 */
    private List<Map<String, Object>> trendOf(Map<String, Map<LocalDate, Long>> trend, String name) {
        Map<LocalDate, Long> byDate = trend.getOrDefault(name, Map.of());
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> series = new ArrayList<>(TREND_DAYS);
        for (int i = TREND_DAYS - 1; i >= 0; i--) {
            LocalDate date = today.minusDays(i);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", date.toString());
            point.put("requests", byDate.getOrDefault(date, 0L));
            series.add(point);
        }
        return series;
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

    /**
     * 近 1h 调用明细统计（总量 / 被拦截 / 429）。
     *
     * <p>与「调用日志」页 {@code stats(1)} 走同一 SQL、同一时间窗口（{@code called_at >= now-1h}），
     * 因此两个页面的数字天然一致。查询失败（例如未执行建表脚本）返回 {@code null}，由调用方回退。</p>
     */
    private CallStatsRow hourStats() {
        try {
            return this.callLogMapper.selectStats(LocalDateTime.now().minusHours(1));
        }
        catch (Exception e) {
            warnCallLogUnavailable(e);
            return null;
        }
    }

    /**
     * 兜底口径：各实例首末快照差分求和（仅当调用明细不可用时使用）。
     *
     * <p>快照在内存里，管理端或网关一重启就丢历史，因此只能作为 call-log 未开启时的降级方案。</p>
     */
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
     *
     * <p>数据优先取调用明细（与「调用日志」页同源）：重启不丢、口径含被拦截请求；
     * 明细为空时才回退到相邻 10s 快照差分。</p>
     *
     * <p>calls 是本桶的原始调用次数：qps = calls / 300 并四舍五入到两位小数，
     * 低流量下（1 次调用 = 0.0033）会被抹成 0，前端据此判断"有没有流量"会误判。</p>
     */
    private List<Map<String, Object>> qpsSeries(List<GatewayInstance> instances, String serviceName) {
        long now = System.currentTimeMillis();
        long alignedEnd = (now / BUCKET_MS) * BUCKET_MS;
        long firstBucket = alignedEnd - (BUCKET_COUNT - 1) * BUCKET_MS;
        // 用 HH:mm 作键并按时间升序预置，跨午夜时也不会被字符串排序打乱
        Map<String, long[]> buckets = new LinkedHashMap<>(); // HH:mm → [calls, success]
        for (int i = 0; i < BUCKET_COUNT; i++) {
            buckets.put(HH_MM.format(Instant.ofEpochMilli(firstBucket + i * BUCKET_MS)), new long[2]);
        }
        LocalDateTime windowStart = LocalDateTime.ofInstant(Instant.ofEpochMilli(firstBucket), ZoneId.systemDefault());
        LocalDateTime windowEnd = windowStart.plusMinutes(BUCKET_COUNT * 5L);
        List<CallBucketRow> rows = selectBuckets(windowStart, windowEnd, serviceName);
        if (!rows.isEmpty()) {
            for (CallBucketRow row : rows) {
                long[] bucket = buckets.get(row.getBucket());
                if (bucket == null) {
                    continue;
                }
                long calls = row.getCalls() == null ? 0 : row.getCalls();
                long fails = row.getFails() == null ? 0 : row.getFails();
                bucket[0] += calls;
                bucket[1] += Math.max(0L, calls - fails);
            }
        }
        else {
            for (GatewayInstance instance : instances) {
                List<TimestampedMetrics> samples = holder.recentSamples(instance.getId());
                for (int i = 1; i < samples.size(); i++) {
                    long[] bucket = buckets.get(HH_MM.format(samples.get(i).at()));
                    if (bucket == null) {
                        continue;
                    }
                    bucket[0] += delta(samples.get(i - 1).metrics(), samples.get(i).metrics(), false, serviceName);
                    bucket[1] += delta(samples.get(i - 1).metrics(), samples.get(i).metrics(), true, serviceName);
                }
            }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        buckets.forEach((time, v) -> {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("time", time);
            point.put("calls", v[0]);
            point.put("qps", round2(v[0] / (BUCKET_MS / 1000.0)));
            point.put("successRate", v[0] == 0 ? 100.0 : round2(v[1] * 100.0 / v[0]));
            series.add(point);
        });
        return series;
    }

    /** 明细查询失败时的降级：返回空列表，由调用方回退到快照差分。 */
    private List<CallBucketRow> selectBuckets(LocalDateTime from, LocalDateTime to, String serviceName) {
        try {
            return this.callLogMapper.selectBuckets(from, to, serviceName);
        }
        catch (Exception e) {
            warnCallLogUnavailable(e);
            return List.of();
        }
    }

    private void warnCallLogUnavailable(Exception e) {
        long now = System.currentTimeMillis();
        if (now - this.lastCallLogWarnAt.getAndSet(now) > 300_000L) {
            log.warn("调用明细统计失败（确认已执行建表脚本 sql/upgrade-*.sql 创建 gateway_call_logs），"
                    + "仪表盘已回退到内存快照口径: {}", e.getMessage());
        }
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
    private static JsonNode extractServiceNames(JsonNode serviceList) {
        if (serviceList == null || serviceList.isNull()) {
            return null;
        }
        if (serviceList.isArray()) {
            return serviceList;
        }
        JsonNode names = serviceList.path("serviceNames");
        return names.isArray() ? names : null;
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception e) {
            return null;
        }
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }

    /** 地址列（"a / b"）拆回数组；空值返回空列表。 */
    private static List<String> splitAddresses(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split("\\s*/\\s*"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static Instant later(Instant current, Instant candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isAfter(current) ? candidate : current;
    }

    private static Instant earlier(Instant current, Instant candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isBefore(current) ? candidate : current;
    }

    private static String firstNonBlank(String current, String candidate) {
        if (current != null && !current.isBlank()) {
            return current;
        }
        return candidate == null || candidate.isBlank() ? current : candidate;
    }

    /** 消费端合并累加器：同名客户端跨实例求和，最近活跃时间取最新。 */
    private static class ConsumerAgg {

        private final String name;

        private long requests;

        private long failures;

        private Instant firstSeen;

        private Instant lastSeen;

        private String userAgent;

        private final Set<String> addresses = new LinkedHashSet<>();

        private final Set<String> endpoints = new LinkedHashSet<>();

        private final Set<String> instances = new LinkedHashSet<>();

        private ConsumerAgg(String name) {
            this.name = name;
        }

        private Map<String, Object> toView(Instant activeSince, List<Map<String, Object>> trend) {
            Map<String, Object> view = new LinkedHashMap<String, Object>();
            view.put("name", this.name);
            // 落库后的 requests 是历史累计值（跨网关重启），不是本次进程计数
            view.put("requests", this.requests);
            view.put("failures", this.failures);
            view.put("active", this.lastSeen != null && !this.lastSeen.isBefore(activeSince));
            view.put("firstSeen", this.firstSeen == null ? null : this.firstSeen.toString());
            view.put("lastSeen", this.lastSeen == null ? null : this.lastSeen.toString());
            view.put("userAgent", this.userAgent);
            // 同名客户端可能来自多台机器，地址合并展示，避免只显示第一台的误导
            view.put("address", this.addresses.isEmpty() ? null : String.join(" / ", this.addresses));
            view.put("endpoints", new ArrayList<>(this.endpoints));
            view.put("instances", new ArrayList<>(this.instances));
            view.put("trend", trend);
            return view;
        }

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
