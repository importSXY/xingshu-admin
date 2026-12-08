package com.xingshu.mcp.admin.system.controller;

import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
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
 * 网关实例管理：列表全部角色可读（调试/监控下拉依赖），写操作仅 admin。
 */
@RestController
@RequestMapping("/api/v1/gateway-instances")
@RequiredArgsConstructor
public class GatewayInstanceController {

    private final GatewayInstanceService instanceService;

    @GetMapping
    public Result<List<GatewayInstance>> list() {
        return Result.ok(instanceService.listAll());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Result<GatewayInstance> create(@Valid @RequestBody InstanceRequest request) {
        GatewayInstance instance = new GatewayInstance();
        BeanUtils.copyProperties(request, instance);
        return Result.ok(instanceService.create(instance));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<GatewayInstance> update(@PathVariable Long id, @Valid @RequestBody InstanceRequest request) {
        GatewayInstance instance = new GatewayInstance();
        BeanUtils.copyProperties(request, instance);
        return Result.ok(instanceService.update(id, instance));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> delete(@PathVariable Long id) {
        instanceService.delete(id);
        return Result.ok();
    }

    @Data
    public static class InstanceRequest {
        @NotBlank(message = "name 不能为空")
        private String name;
        @NotBlank(message = "baseUrl 不能为空")
        private String baseUrl;
        private String envTag;
        /** ENABLED / DISABLED */
        private String status = "ENABLED";
    }
}
