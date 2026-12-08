package com.xingshu.mcp.admin.tenant.controller;

import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.service.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 分组限流总阀（PRD FR-RATE / §8.1）。
 *
 * <p>目录由服务清单与密钥授权聚合；rpm 传空表示恢复默认（Σ 密钥 rpm）。</p>
 */
@RestController
@RequestMapping("/api/v1/group-limits")
@RequiredArgsConstructor
public class GroupLimitController {

    private final TenantService tenantService;

    @GetMapping
    public Result<List<TenantModels.GroupView>> list() {
        return Result.ok(tenantService.groups());
    }

    @PutMapping("/{group}")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "group.limit.update", targetType = "server-group", targetId = "#group")
    public Result<Void> update(@PathVariable String group,
                               @RequestBody TenantModels.GroupLimitRequest request) {
        tenantService.updateGroupLimit(group, request == null ? null : request.getRpm(),
                SecurityUtils.currentEmailOrUnknown());
        return Result.ok();
    }
}
