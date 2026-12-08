package com.xingshu.mcp.admin.tenant.controller;

import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.service.TenantService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 租户（PRD FR-TENANT）。
 *
 * <p>读：全部角色；写：仅 admin。</p>
 */
@RestController
@RequestMapping("/api/v1/tenants")
@RequiredArgsConstructor
public class TenantController {

    private final TenantService tenantService;

    @GetMapping
    public Result<List<TenantModels.TenantView>> list() {
        return Result.ok(tenantService.list());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "tenant.create", targetType = "tenant", targetId = "#request.name")
    public Result<TenantModels.TenantView> create(@Valid @RequestBody TenantModels.TenantRequest request) {
        return Result.ok(tenantService.create(request, SecurityUtils.currentEmailOrUnknown()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "tenant.update", targetType = "tenant", targetId = "#id")
    public Result<TenantModels.TenantView> update(@PathVariable Long id,
                                                  @Valid @RequestBody TenantModels.TenantRequest request) {
        return Result.ok(tenantService.update(id, request));
    }

    /** 启用/停用（PRD T-4）：停用后该租户全部密钥立即失效。 */
    @PutMapping("/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "tenant.status", targetType = "tenant", targetId = "#id")
    public Result<TenantModels.TenantView> updateStatus(@PathVariable Long id,
                                                        @Valid @RequestBody TenantModels.TenantStatusRequest request) {
        return Result.ok(tenantService.updateStatus(id, request.getStatus()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "tenant.delete", targetType = "tenant", targetId = "#id")
    public Result<Void> delete(@PathVariable Long id) {
        tenantService.delete(id);
        return Result.ok();
    }

    /** 手动重试推送鉴权快照（Nacos 短暂不可用时使用）。 */
    @PostMapping("/authz/publish")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "tenant.authz.publish", targetType = "server-group")
    public Result<Map<String, Object>> publishAuthz() {
        boolean published = tenantService.publishAuthz();
        return Result.ok(Map.of("published", published));
    }
}
