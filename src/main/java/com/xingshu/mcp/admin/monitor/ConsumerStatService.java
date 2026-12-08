package com.xingshu.mcp.admin.monitor;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.monitor.entity.GatewayConsumerDaily;
import com.xingshu.mcp.admin.monitor.entity.GatewayConsumerStat;
import com.xingshu.mcp.admin.monitor.mapper.GatewayConsumerDailyMapper;
import com.xingshu.mcp.admin.monitor.mapper.GatewayConsumerStatMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 消费端统计落库：把网关进程内的累计读数按「增量」累加进库，网关重启归零不丢历史。
 *
 * <p>网关侧计数随进程重启清零，因此库里的 {@code reported_*} 保存上次轮询读到的读数：
 * 本次读数变小说明网关重启过，按「归零」处理（增量 = 本次读数），历史累计不回退。
 * 基线放在库里而不是内存里，管理端重启也不会重复累加同一批计数。</p>
 *
 * <p>每次增量同时写入当天趋势行，趋势表天然实时，无需额外的日终汇总任务；
 * 两张表都由 {@link #cleanupExpired()} 每天清理超过 {@link #RETENTION_DAYS} 天的数据。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConsumerStatService {

    /** 数据保留天数（累计表按 updated_at、日表按 stat_date 计算）。 */
    public static final int RETENTION_DAYS = 90;

    private static final int NAME_MAX = 191;
    private static final int UA_MAX = 200;
    private static final int ADDRESS_MAX = 100;
    private static final int ADDRESS_KEEP = 6;

    private final GatewayConsumerStatMapper statMapper;
    private final GatewayConsumerDailyMapper dailyMapper;

    /**
     * 记录一轮消费端快照（增量累加 + 当天趋势）。
     * <p>同一实例只由一个轮询线程处理，行按 instance_id 隔离，不存在并发写同一行。</p>
     */
    @Transactional
    public void record(Long instanceId, JsonNode rows) {
        if (instanceId == null || rows == null || !rows.isArray() || rows.isEmpty()) {
            return;
        }
        Map<String, GatewayConsumerStat> existing = new HashMap<>();
        for (GatewayConsumerStat stat : statMapper.selectList(Wrappers.<GatewayConsumerStat>lambdaQuery()
                .eq(GatewayConsumerStat::getInstanceId, instanceId))) {
            existing.put(stat.getConsumerName(), stat);
        }
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();
        for (JsonNode row : rows) {
            String name = truncate(row.path("name").asText(null), NAME_MAX);
            if (name == null) {
                continue;
            }
            long curRequests = Math.max(0L, row.path("requests").asLong(0));
            long curFailures = Math.max(0L, row.path("failures").asLong(0));
            LocalDateTime firstSeen = toLocalDateTime(row.path("firstSeen").asText(null));
            LocalDateTime lastSeen = toLocalDateTime(row.path("lastSeen").asText(null));
            String userAgent = truncate(row.path("userAgent").asText(null), UA_MAX);
            String address = truncate(row.path("address").asText(null), ADDRESS_MAX);

            GatewayConsumerStat stat = existing.get(name);
            long deltaRequests;
            long deltaFailures;
            if (stat == null) {
                stat = new GatewayConsumerStat();
                stat.setInstanceId(instanceId);
                stat.setConsumerName(name);
                stat.setRequests(curRequests);
                stat.setFailures(curFailures);
                stat.setReportedRequests(curRequests);
                stat.setReportedFailures(curFailures);
                stat.setFirstSeen(firstSeen);
                stat.setLastSeen(lastSeen);
                stat.setUserAgent(userAgent == null ? "" : userAgent);
                stat.setAddresses(address == null ? "" : address);
                statMapper.insert(stat);
                existing.put(name, stat);
                deltaRequests = curRequests;
                deltaFailures = curFailures;
            } else {
                // 读数回落 = 网关重启过，增量按当前读数计，历史累计不回退
                deltaRequests = curRequests >= stat.getReportedRequests()
                        ? curRequests - stat.getReportedRequests() : curRequests;
                deltaFailures = curFailures >= stat.getReportedFailures()
                        ? curFailures - stat.getReportedFailures() : curFailures;
                // 读数本身变化也要落库（重启后读数归零、还没有新请求时同样要更新基线）
                boolean dirty = deltaRequests > 0 || deltaFailures > 0
                        || stat.getReportedRequests() == null || stat.getReportedRequests() != curRequests
                        || stat.getReportedFailures() == null || stat.getReportedFailures() != curFailures;
                stat.setRequests(stat.getRequests() + deltaRequests);
                stat.setFailures(stat.getFailures() + deltaFailures);
                stat.setReportedRequests(curRequests);
                stat.setReportedFailures(curFailures);
                if (firstSeen != null && (stat.getFirstSeen() == null || firstSeen.isBefore(stat.getFirstSeen()))) {
                    stat.setFirstSeen(firstSeen);
                    dirty = true;
                }
                if (lastSeen != null && (stat.getLastSeen() == null || lastSeen.isAfter(stat.getLastSeen()))) {
                    stat.setLastSeen(lastSeen);
                    dirty = true;
                }
                if (userAgent != null && !userAgent.equals(stat.getUserAgent())) {
                    stat.setUserAgent(userAgent);
                    dirty = true;
                }
                String knownAddresses = stat.getAddresses() == null ? "" : stat.getAddresses();
                if (address != null && !knownAddresses.contains(address)) {
                    stat.setAddresses(mergeAddresses(knownAddresses, address));
                    dirty = true;
                }
                if (dirty) {
                    statMapper.updateById(stat);
                }
            }
            if (deltaRequests > 0 || deltaFailures > 0) {
                accumulateDaily(today, instanceId, name, deltaRequests, deltaFailures, now);
            }
        }
    }

    /** 指定实例的累计统计行（空集合直接返回空，避免拼出非法 IN 条件）。 */
    public List<GatewayConsumerStat> listByInstances(Collection<Long> instanceIds) {
        if (instanceIds == null || instanceIds.isEmpty()) {
            return List.of();
        }
        return statMapper.selectList(Wrappers.<GatewayConsumerStat>lambdaQuery()
                .in(GatewayConsumerStat::getInstanceId, instanceIds)
                .orderByDesc(GatewayConsumerStat::getLastSeen));
    }

    /** 指定客户端的按天趋势（含 from 当天及以后）。 */
    public List<GatewayConsumerDaily> recentDaily(Collection<String> consumerNames, LocalDate from) {
        if (consumerNames == null || consumerNames.isEmpty()) {
            return List.of();
        }
        return dailyMapper.selectList(Wrappers.<GatewayConsumerDaily>lambdaQuery()
                .ge(GatewayConsumerDaily::getStatDate, from)
                .in(GatewayConsumerDaily::getConsumerName, consumerNames));
    }

    /** 每天 03:30 清理超过保留期的消费端统计，避免无界增长。 */
    @Scheduled(cron = "0 30 3 * * ?")
    public void cleanupExpired() {
        LocalDate dateCutoff = LocalDate.now().minusDays(RETENTION_DAYS);
        LocalDateTime timeCutoff = LocalDateTime.now().minusDays(RETENTION_DAYS);
        try {
            int daily = dailyMapper.delete(Wrappers.<GatewayConsumerDaily>lambdaQuery()
                    .lt(GatewayConsumerDaily::getStatDate, dateCutoff));
            int stats = statMapper.delete(Wrappers.<GatewayConsumerStat>lambdaQuery()
                    .lt(GatewayConsumerStat::getUpdatedAt, timeCutoff));
            if (daily > 0 || stats > 0) {
                log.info("消费端统计清理完成：趋势表 {} 行、累计表 {} 行（保留 {} 天）",
                        daily, stats, RETENTION_DAYS);
            }
        } catch (Exception e) {
            // 清理失败不影响采集与展示，下一天继续
            log.warn("消费端统计清理失败: {}", e.getMessage());
        }
    }

    private void accumulateDaily(LocalDate date, Long instanceId, String name,
                                 long deltaRequests, long deltaFailures, LocalDateTime now) {
        GatewayConsumerDaily daily = dailyMapper.selectOne(Wrappers.<GatewayConsumerDaily>lambdaQuery()
                .eq(GatewayConsumerDaily::getStatDate, date)
                .eq(GatewayConsumerDaily::getInstanceId, instanceId)
                .eq(GatewayConsumerDaily::getConsumerName, name));
        if (daily == null) {
            daily = new GatewayConsumerDaily();
            daily.setStatDate(date);
            daily.setInstanceId(instanceId);
            daily.setConsumerName(name);
            daily.setRequests(deltaRequests);
            daily.setFailures(deltaFailures);
            daily.setFirstSeen(now);
            daily.setLastSeen(now);
            dailyMapper.insert(daily);
            return;
        }
        daily.setRequests(daily.getRequests() + deltaRequests);
        daily.setFailures(daily.getFailures() + deltaFailures);
        if (daily.getLastSeen() == null || now.isAfter(daily.getLastSeen())) {
            daily.setLastSeen(now);
        }
        dailyMapper.updateById(daily);
    }

    /** 地址列按 " / " 合并，超过上限后不再追加（避免异常流量把单行撑爆）。 */
    private static String mergeAddresses(String current, String address) {
        String value = current == null ? "" : current;
        if (value.isEmpty()) {
            return address;
        }
        List<String> parts = new ArrayList<>(List.of(value.split("\\s*/\\s*")));
        if (!parts.contains(address) && parts.size() < ADDRESS_KEEP) {
            parts.add(address);
        }
        return String.join(" / ", parts);
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }

    private static LocalDateTime toLocalDateTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.ofInstant(Instant.parse(value), ZoneId.systemDefault());
        } catch (Exception e) {
            return null;
        }
    }
}
