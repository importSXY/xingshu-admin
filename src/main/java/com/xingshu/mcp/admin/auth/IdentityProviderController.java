package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.dto.IdentityProviderRequest;
import com.xingshu.mcp.admin.auth.dto.IdentityProviderView;
import com.xingshu.mcp.admin.common.Result;
import jakarta.validation.Valid;
import lombok.Data;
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

/**
 * 身份源配置管理（仅管理员）：LDAP / OIDC / OAuth2 的新增、编辑、启停与删除。
 */
@RestController
@RequestMapping("/api/v1/system/identity-providers")
@RequiredArgsConstructor
public class IdentityProviderController {

    private final IdentityProviderService service;

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Result<List<IdentityProviderView>> list() {
        return Result.ok(service.list());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Result<IdentityProviderView> create(@Valid @RequestBody IdentityProviderRequest request) {
        return Result.ok(service.create(request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<IdentityProviderView> update(@PathVariable Long id,
                                               @Valid @RequestBody IdentityProviderRequest request) {
        return Result.ok(service.update(id, request));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.ok();
    }

    @PostMapping("/{id}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<IdentityProviderView> toggle(@PathVariable Long id,
                                               @RequestBody(required = false) EnableRequest request) {
        boolean enabled = request == null || request.getEnabled() == null || request.getEnabled();
        return Result.ok(service.toggle(id, enabled));
    }

    @Data
    public static class EnableRequest {
        private Boolean enabled;
    }
}
