package com.xingshu.mcp.admin.system.controller;

import com.xingshu.mcp.admin.audit.AuditLogService;
import com.xingshu.mcp.admin.audit.entity.AuditLog;
import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 审计查询（viewer 及以上可读）。
 */
@RestController
@RequestMapping("/api/v1/audit-logs")
@RequiredArgsConstructor
public class AuditQueryController {

    private final AuditLogService auditLogService;

    @GetMapping
    public Result<PageResult<AuditLog>> page(
            @RequestParam(required = false) String operator,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "1") long pageNo,
            @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(PageResult.from(
                auditLogService.page(operator, targetType, targetId, from, to, pageNo, pageSize),
                log -> log));
    }
}
