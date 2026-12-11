package com.xingshu.mcp.admin.tenant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.tenant.dto.CallStatsRow;
import com.xingshu.mcp.admin.tenant.dto.SlowCallRow;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.entity.GatewayApiKey;
import com.xingshu.mcp.admin.tenant.entity.GatewayCallLog;
import com.xingshu.mcp.admin.tenant.mapper.GatewayApiKeyMapper;
import com.xingshu.mcp.admin.tenant.mapper.GatewayCallLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 调用明细（PRD FR-LOG）。
 *
 * <p>列表只取展示列，详情按主键回放；超过保留期的数据定时清理。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CallLogService {

    private static final int MAX_PAGE_SIZE = 200;

    private static final int MAX_FIELD = 191;

    private final GatewayCallLogMapper callLogMapper;
    private final GatewayApiKeyMapper apiKeyMapper;

    @Value("${xingshu.call-log.retention-days:90}")
    private int retentionDays;

    @Value("${xingshu.call-log.clean-batch-size:5000}")
    private int cleanBatchSize;

    /**
     * 分页查询（PRD L-6：租户 / 分组 / 工具 / 密钥前缀 / 请求 ID / 客户端 / 结果 / 时间）。
     */
    public PageResult<TenantModels.CallLogView> page(Long tenantId, String tenantName, String serverGroup,
                                                     String toolName, String keyPrefix, String requestId,
                                                     String clientName, String result, String from, String to,
                                                     int pageNo, int pageSize) {
        int current = Math.max(1, pageNo);
        int size = Math.min(MAX_PAGE_SIZE, Math.max(1, pageSize));
        LambdaQueryWrapper<GatewayCallLog> query = Wrappers.<GatewayCallLog>lambdaQuery()
                .eq(tenantId != null, GatewayCallLog::getTenantId, tenantId)
                .like(StringUtils.hasText(tenantName), GatewayCallLog::getTenantName, trim(tenantName))
                .eq(StringUtils.hasText(serverGroup), GatewayCallLog::getServerGroup, trim(serverGroup))
                .eq(StringUtils.hasText(toolName), GatewayCallLog::getToolName, trim(toolName))
                .eq(StringUtils.hasText(keyPrefix), GatewayCallLog::getKeyPrefix, trim(keyPrefix))
                .eq(StringUtils.hasText(requestId), GatewayCallLog::getRequestId, trim(requestId))
                .like(StringUtils.hasText(clientName), GatewayCallLog::getClientName, trim(clientName))
                .ge(StringUtils.hasText(from), GatewayCallLog::getCalledAt, parseTime(from))
                .le(StringUtils.hasText(to), GatewayCallLog::getCalledAt, parseTime(to))
                .orderByDesc(GatewayCallLog::getCalledAt)
                .orderByDesc(GatewayCallLog::getId);
        if ("error".equalsIgnoreCase(result)) {
            query.eq(GatewayCallLog::getIsError, 1);
        } else if ("success".equalsIgnoreCase(result) || "ok".equalsIgnoreCase(result)) {
            query.eq(GatewayCallLog::getIsError, 0);
        } else if ("429".equalsIgnoreCase(result)) {
            query.eq(GatewayCallLog::getResultCode, "429");
        }

        Page<GatewayCallLog> page = callLogMapper.selectPage(Page.of(current, size), query);
        List<TenantModels.CallLogView> items = page.getRecords().stream().map(CallLogService::toView).toList();
        return PageResult.of(page.getTotal(), current, size, items);
    }

    /**
     * 回放单条调用：链路节点 + 拒绝原因（PRD L-7）。
     *
     * @param key 数字按主键命中；否则按 request_id 取最新一条（request_id 不唯一）
     */
    public TenantModels.CallLogDetailView detail(String key) {
        GatewayCallLog log = resolve(key);
        TenantModels.CallLogDetailView view = new TenantModels.CallLogDetailView();
        view.setLog(toView(log));
        boolean failed = isError(log);
        boolean rejected = StringUtils.hasText(log.getRejectReason());

        view.getChain().add(node("edge", clientDetail(log), 0L, false));
        view.getChain().add(node("auth",
                rejected ? "拒绝 · " + log.getRejectReason() : "通过 · " + blankTo(log.getKeyPrefix(), "无密钥"),
                0L, rejected));
        view.getChain().add(node("gateway",
                blankTo(log.getServerGroup(), "-") + " · " + blankTo(log.getMethod(), "-"),
                0L, false));
        view.getChain().add(node("service",
                blankTo(log.getResultCode(), "-") + (failed ? " · 失败" : " · 成功"),
                log.getLatencyMs() == null ? 0L : log.getLatencyMs(), failed));
        return view;
    }

    private GatewayCallLog resolve(String key) {
        String token = trim(key);
        if (!StringUtils.hasText(token)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "缺少调用记录标识");
        }
        if (token.chars().allMatch(Character::isDigit)) {
            GatewayCallLog byId = callLogMapper.selectById(Long.valueOf(token));
            if (byId != null) {
                return byId;
            }
        }
        GatewayCallLog latest = callLogMapper.selectOne(Wrappers.<GatewayCallLog>lambdaQuery()
                .eq(GatewayCallLog::getRequestId, token)
                .orderByDesc(GatewayCallLog::getCalledAt)
                .orderByDesc(GatewayCallLog::getId)
                .last("LIMIT 1"));
        if (latest == null) {
            throw new BizException(ErrorCode.CALL_LOG_NOT_FOUND, "调用记录不存在: " + token);
        }
        return latest;
    }

    /** 慢调用 Top N（PRD L-9：平均 + 最大 + 次数）。窗口按分钟计算，与页面时间范围对齐。 */
    public List<TenantModels.SlowCallView> slowCalls(int minutes, int limit) {
        int window = Math.max(1, Math.min(24 * 60 * 30, minutes));
        int top = Math.max(1, Math.min(50, limit));
        return callLogMapper.selectSlowCalls(LocalDateTime.now().minusMinutes(window), top).stream()
                .map(CallLogService::toSlowView)
                .toList();
    }

    /** 指标卡：窗口内总量 / 被拦截 / 429。窗口按分钟计算，15 分钟等短窗口不再被抬到 1 小时。 */
    public TenantModels.CallStatsView stats(int minutes) {
        int window = Math.max(1, Math.min(24 * 60 * 30, minutes));
        CallStatsRow row = callLogMapper.selectStats(LocalDateTime.now().minusMinutes(window));
        TenantModels.CallStatsView view = new TenantModels.CallStatsView();
        if (row != null) {
            view.setTotal(row.getTotal() == null ? 0 : row.getTotal());
            view.setBlocked(row.getBlocked() == null ? 0 : row.getBlocked());
            view.setThrottled(row.getThrottled() == null ? 0 : row.getThrottled());
        }
        return view;
    }

    /** 网关批量上报（PRD §10.5）：尽力而为，单条异常不影响其余。 */
    public int ingest(TenantModels.CallLogIngestRequest request) {
        if (request == null || request.getLogs() == null || request.getLogs().isEmpty()) {
            return 0;
        }
        List<GatewayCallLog> rows = request.getLogs().stream()
                .filter(item -> item != null)
                .map(item -> toEntity(request.getInstanceId(), item))
                .toList();
        if (rows.isEmpty()) {
            return 0;
        }
        callLogMapper.insertBatch(rows);
        touchKeys(rows);
        return rows.size();
    }

    /** 每天 03:30 清理过期明细（PRD L-8），分批删除避免长事务。 */
    @Scheduled(cron = "0 30 3 * * ?")
    public void cleanExpired() {
        LocalDateTime before = LocalDateTime.now().minusDays(Math.max(1, retentionDays));
        int batch = Math.max(100, cleanBatchSize);
        int total = 0;
        int deleted;
        do {
            deleted = callLogMapper.deleteBefore(before, batch);
            total += deleted;
        } while (deleted >= batch);
        if (total > 0) {
            log.info("调用明细清理完成: 删除 {} 条（保留 {} 天）", total, retentionDays);
        }
    }

    /** 上报里带 apiKeyId 时回写最近使用时间，避免额外查询。 */
    private void touchKeys(List<GatewayCallLog> rows) {
        for (GatewayCallLog row : rows) {
            if (row.getApiKeyId() == null) {
                continue;
            }
            GatewayApiKey key = new GatewayApiKey();
            key.setId(row.getApiKeyId());
            key.setLastUsedAt(row.getCalledAt());
            apiKeyMapper.updateById(key);
        }
    }

    private static GatewayCallLog toEntity(String instanceId, TenantModels.CallLogIngestItem item) {
        GatewayCallLog row = new GatewayCallLog();
        row.setRequestId(cut(item.getRequestId(), 64));
        row.setCalledAt(item.getCalledAt() == null ? LocalDateTime.now() : item.getCalledAt());
        row.setInstanceId(cut(instanceId, 64));
        row.setMethod(cut(item.getMethod(), 32));
        row.setToolName(cut(item.getToolName(), MAX_FIELD));
        row.setService(cut(item.getService(), 128));
        row.setServerGroup(cut(item.getServerGroup(), 64));
        row.setTenantId(item.getTenantId());
        row.setTenantName(cut(item.getTenantName(), 128));
        row.setApiKeyId(item.getApiKeyId());
        row.setKeyPrefix(cut(item.getKeyPrefix(), 24));
        row.setClientName(cut(item.getClientName(), 64));
        row.setRemoteAddr(cut(item.getRemoteAddr(), 64));
        row.setUserAgent(cut(item.getUserAgent(), 256));
        row.setResultCode(cut(item.getResultCode(), 16));
        row.setIsError(item.isError() ? 1 : 0);
        row.setRejectReason(cut(item.getRejectReason(), 32));
        row.setLatencyMs(Math.max(0, item.getLatencyMs()));
        row.setResponseBytes(Math.max(0, item.getResponseBytes()));
        return row;
    }

    private static TenantModels.CallLogView toView(GatewayCallLog log) {
        TenantModels.CallLogView view = new TenantModels.CallLogView();
        view.setId(log.getId());
        view.setRequestId(blankTo(log.getRequestId(), ""));
        view.setCalledAt(log.getCalledAt() == null ? "" : log.getCalledAt().toString());
        view.setInstanceId(blankTo(log.getInstanceId(), ""));
        view.setMethod(blankTo(log.getMethod(), ""));
        view.setToolName(blankTo(log.getToolName(), ""));
        view.setService(blankTo(log.getService(), ""));
        view.setServerGroup(blankTo(log.getServerGroup(), ""));
        view.setTenantId(log.getTenantId());
        view.setTenantName(blankTo(log.getTenantName(), ""));
        view.setApiKeyId(log.getApiKeyId());
        view.setKeyPrefix(blankTo(log.getKeyPrefix(), ""));
        view.setClientName(blankTo(log.getClientName(), ""));
        view.setRemoteAddr(blankTo(log.getRemoteAddr(), ""));
        view.setUserAgent(blankTo(log.getUserAgent(), ""));
        view.setResultCode(blankTo(log.getResultCode(), ""));
        view.setError(isError(log));
        view.setRejectReason(blankTo(log.getRejectReason(), ""));
        view.setLatencyMs(log.getLatencyMs() == null ? 0 : log.getLatencyMs());
        view.setResponseBytes(log.getResponseBytes() == null ? 0 : log.getResponseBytes());
        return view;
    }

    private static TenantModels.SlowCallView toSlowView(SlowCallRow row) {
        TenantModels.SlowCallView view = new TenantModels.SlowCallView();
        view.setToolName(row.getToolName());
        view.setServerGroup(blankTo(row.getServerGroup(), ""));
        view.setCalls(row.getCalls() == null ? 0 : row.getCalls());
        view.setAvgMs(row.getAvgMs() == null ? 0 : row.getAvgMs());
        view.setMaxMs(row.getMaxMs() == null ? 0 : row.getMaxMs());
        return view;
    }

    private static TenantModels.CallChainNode node(String name, String detail, long costMs, boolean failed) {
        TenantModels.CallChainNode node = new TenantModels.CallChainNode();
        node.setName(name);
        node.setDetail(detail);
        node.setCostMs(costMs);
        node.setFailed(failed);
        return node;
    }

    private static String clientDetail(GatewayCallLog log) {
        String client = blankTo(log.getClientName(), "未知客户端");
        String addr = blankTo(log.getRemoteAddr(), "");
        return addr.isEmpty() ? client : client + " · " + addr;
    }

    private static boolean isError(GatewayCallLog log) {
        return log.getIsError() != null && log.getIsError() == 1;
    }

    private static LocalDateTime parseTime(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException ignored) {
            // 前端也可能传 ISO-8601 带时区格式
        }
        try {
            return OffsetDateTime.parse(text).toLocalDateTime();
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "时间格式非法: " + value);
        }
    }

    private static String cut(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String blankTo(String value, String fallback) {
        return StringUtils.hasText(value) ? value : fallback;
    }
}
