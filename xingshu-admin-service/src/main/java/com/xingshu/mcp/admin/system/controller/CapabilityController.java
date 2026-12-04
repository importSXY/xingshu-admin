package com.xingshu.mcp.admin.system.controller;

import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.spi.McpRegistry;
import com.xingshu.mcp.admin.spi.ServiceListStore;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 外部依赖能力探测：前端据此隐藏/置灰入口，运维据此确认配置是否生效。
 *
 * <p>每一项对应一个 SPI 实现（见 {@link com.xingshu.mcp.admin.spi}）：
 * 注册中心、服务清单存储、API 文档源。未配置时 {@code available=false} 并给出可读原因。</p>
 */
@RestController
@RequestMapping("/api/v1/capabilities")
@RequiredArgsConstructor
public class CapabilityController {

    private final McpRegistry mcpRegistry;
    private final ServiceListStore serviceListStore;
    private final ApiDocSource apiDocSource;

    @GetMapping
    public Result<Map<String, Object>> capabilities() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("registry", describe(mcpRegistry.id(), mcpRegistry.available(), mcpRegistry.unavailableReason()));
        body.put("serviceList",
                describe(serviceListStore.id(), serviceListStore.available(), serviceListStore.unavailableReason()));
        body.put("apiDoc", describe(apiDocSource.id(), apiDocSource.available(), apiDocSource.unavailableReason()));
        return Result.ok(body);
    }

    private Map<String, Object> describe(String id, boolean available, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("available", available);
        if (!available && reason != null) {
            item.put("reason", reason);
        }
        return item;
    }
}
