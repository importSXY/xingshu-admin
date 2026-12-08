package com.xingshu.mcp.admin.tenant.controller;

import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.service.CallLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 调用明细查询（PRD FR-LOG）：分页 / 详情 / 慢调用 / 指标。
 */
@RestController
@RequestMapping("/api/v1/call-logs")
@RequiredArgsConstructor
public class CallLogController {

    private final CallLogService callLogService;

    @GetMapping
    public Result<PageResult<TenantModels.CallLogView>> page(
            @RequestParam(required = false) Long tenantId,
            @RequestParam(required = false) String tenantName,
            @RequestParam(required = false) String serverGroup,
            @RequestParam(required = false) String toolName,
            @RequestParam(required = false) String keyPrefix,
            @RequestParam(required = false) String requestId,
            @RequestParam(required = false) String clientName,
            @RequestParam(required = false) String result,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        return Result.ok(callLogService.page(tenantId, tenantName, serverGroup, toolName, keyPrefix, requestId,
                clientName, result, from, to, pageNo, pageSize));
    }

    /** PRD §8.1 写作 `/call-logs/slow`，保留 `/slow-calls` 作为语义更明确的别名。 */
    @GetMapping({"/slow-calls", "/slow"})
    public Result<List<TenantModels.SlowCallView>> slowCalls(
            @RequestParam(defaultValue = "24") int hours,
            @RequestParam(defaultValue = "5") int limit) {
        return Result.ok(callLogService.slowCalls(hours, limit));
    }

    /** 指标卡：窗口内总量 / 被拦截 / 429。 */
    @GetMapping("/stats")
    public Result<TenantModels.CallStatsView> stats(@RequestParam(defaultValue = "24") int hours) {
        return Result.ok(callLogService.stats(hours));
    }

    /**
     * 单条详情：主键或 request_id 均可用。
     *
     * <p>PRD §8.1 以 request_id 定位；但 request_id 不唯一（重试可能重复上报），
     * 因此数字入参按主键命中，其余取该 request_id 最新一条。</p>
     */
    @GetMapping("/{key}")
    public Result<TenantModels.CallLogDetailView> detail(@PathVariable String key) {
        return Result.ok(callLogService.detail(key));
    }
}
