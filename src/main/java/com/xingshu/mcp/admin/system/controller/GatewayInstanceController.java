package com.xingshu.mcp.admin.system.controller;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.monitor.GatewayInternalClient;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import com.xingshu.mcp.admin.system.service.InstanceTokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网关实例管理：列表全部角色可读（调试/监控下拉依赖），写操作仅 admin。
 *
 * <p>内部令牌随实例维护：网关侧仍在各自配置文件里定义，管理端只登记对应值，
 * 因此不同网关可以使用不同令牌。令牌写入后不回显，仅返回末 4 位指纹。</p>
 */
@RestController
@RequestMapping("/api/v1/gateway-instances")
@RequiredArgsConstructor
public class GatewayInstanceController {

    private final GatewayInstanceService instanceService;
    private final InstanceTokenService tokenService;
    private final GatewayInternalClient internalClient;

    @GetMapping
    public Result<List<GatewayInstance>> list() {
        return Result.ok(instanceService.listAll());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Result<GatewayInstance> create(@Valid @RequestBody InstanceRequest request) {
        GatewayInstance instance = new GatewayInstance();
        BeanUtils.copyProperties(request, instance);
        return Result.ok(instanceService.create(instance, request.getInternalToken()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<GatewayInstance> update(@PathVariable Long id, @Valid @RequestBody InstanceRequest request) {
        GatewayInstance instance = new GatewayInstance();
        BeanUtils.copyProperties(request, instance);
        return Result.ok(instanceService.update(id, instance, request.getInternalToken()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> delete(@PathVariable Long id) {
        instanceService.delete(id);
        return Result.ok();
    }

    /**
     * 保存前验证：用页面上的令牌（或已存令牌）请求一次网关指标端点。
     *
     * <p>失败也返回 {@code ok=false} 而非 4xx，让前端把「令牌不匹配」和「请求本身出错」区分开。</p>
     */
    @PostMapping("/test-connection")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Map<String, Object>> testConnection(@Valid @RequestBody ProbeRequest request) {
        if (!StringUtils.hasText(request.getInternalToken()) && request.getId() == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "请填写内部令牌，或指定已登记实例以使用其令牌");
        }
        String token = StringUtils.hasText(request.getInternalToken())
                ? tokenService.requirePlain(request.getInternalToken())
                : tokenService.tokenOf(instanceService.require(request.getId()));
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            long latency = internalClient.probe(request.getBaseUrl(), token);
            result.put("ok", true);
            result.put("latencyMs", latency);
            result.put("message", "连接成功，令牌可用");
        } catch (BizException e) {
            result.put("ok", false);
            result.put("latencyMs", -1);
            result.put("message", e.getMessage());
        }
        return Result.ok(result);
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
        /** 内部令牌明文：新增必填；编辑时留空表示沿用原值 */
        private String internalToken;
    }

    @Data
    public static class ProbeRequest {
        @NotBlank(message = "baseUrl 不能为空")
        private String baseUrl;
        /** 页面上新填的令牌；为空时取实例已存令牌 */
        private String internalToken;
        /** 已登记实例 ID：编辑时未重填令牌则用它取库里的值 */
        private Long id;
    }
}
