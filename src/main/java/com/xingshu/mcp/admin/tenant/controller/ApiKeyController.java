package com.xingshu.mcp.admin.tenant.controller;

import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.service.ApiKeyService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * API Key 生命周期（PRD FR-KEY）。
 *
 * <p>明文只在签发与轮换的响应里出现一次，列表永远只返回前缀。</p>
 */
@RestController
@RequestMapping("/api/v1/api-keys")
@RequiredArgsConstructor
public class ApiKeyController {

    private final ApiKeyService apiKeyService;

    @GetMapping
    public Result<List<TenantModels.ApiKeyView>> list(@RequestParam(required = false) Long tenantId) {
        return Result.ok(apiKeyService.list(tenantId));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "api-key.issue", targetType = "api-key", targetId = "#request.name")
    public Result<TenantModels.IssuedKeyView> issue(@Valid @RequestBody TenantModels.KeyIssueRequest request) {
        return Result.ok(apiKeyService.issue(request, SecurityUtils.currentEmailOrUnknown()));
    }

    /** 覆盖式授权（PRD G-1）；空数组表示全拒，用于临时冻结。 */
    @PutMapping("/{id}/groups")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "api-key.grant", targetType = "api-key", targetId = "#id")
    public Result<TenantModels.ApiKeyView> updateGroups(@PathVariable Long id,
                                                        @RequestBody TenantModels.KeyGroupsRequest request) {
        return Result.ok(apiKeyService.updateGroups(id, request == null ? null : request.getGroups()));
    }

    /** 轮换（PRD K-7）：返回新明文，旧密钥进入 24h 宽限期。 */
    @PostMapping("/{id}/rotate")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "api-key.rotate", targetType = "api-key", targetId = "#id")
    public Result<TenantModels.IssuedKeyView> rotate(@PathVariable Long id) {
        return Result.ok(apiKeyService.rotate(id, SecurityUtils.currentEmailOrUnknown()));
    }

    /** 吊销（PRD K-6）：不可恢复，≤30s 全实例生效。 */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Audited(action = "api-key.revoke", targetType = "api-key", targetId = "#id")
    public Result<Void> revoke(@PathVariable Long id) {
        apiKeyService.revoke(id);
        return Result.ok();
    }
}
