package com.xingshu.mcp.admin.system.controller;

import com.xingshu.mcp.admin.ai.AiAssistService;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.spi.AiAssist;
import com.xingshu.mcp.admin.spi.McpRegistry;
import com.xingshu.mcp.admin.spi.ServiceListStore;
import com.xingshu.mcp.admin.apidoc.ApiDocSourceRegistry;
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
 * 注册中心、服务清单存储、API 文档源、AI 辅助。未配置时 {@code available=false} 并给出可读原因。</p>
 *
 * <p>AI 额外返回 {@code scenes}：配置齐全时全部能力一起开启，前端据此逐按钮显隐
 * （保留该字段是为了让前端不依赖硬编码的场景名）。</p>
 *
 * <p>API 文档源（YApi / OpenAPI）自本版起改为界面化配置，只要对应实现存在即可用，
 * 具体地址与凭证由用户在导入向导里维护，因此恒返回 {@code available=true}
 * 并附上支持的来源类型。</p>
 */
@RestController
@RequestMapping("/api/v1/capabilities")
@RequiredArgsConstructor
public class CapabilityController {

    private final McpRegistry mcpRegistry;
    private final ServiceListStore serviceListStore;
    private final ApiDocSourceRegistry apiDocSources;
    private final AiAssist aiAssist;
    private final AiAssistService aiAssistService;

    @GetMapping
    public Result<Map<String, Object>> capabilities() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("registry", describe(mcpRegistry.id(), mcpRegistry.available(), mcpRegistry.unavailableReason()));
        body.put("serviceList",
                describe(serviceListStore.id(), serviceListStore.available(), serviceListStore.unavailableReason()));

        Map<String, Object> apiDoc = new LinkedHashMap<>();
        apiDoc.put("id", "multi-source");
        apiDoc.put("available", true);
        apiDoc.put("types", apiDocSources.supportedTypes());
        body.put("apiDoc", apiDoc);

        // AI 能力：未配置时 available=false + reason，前端据此隐藏所有 AI 入口
        Map<String, Object> ai = describe(aiAssist.id(), aiAssist.available(), aiAssist.unavailableReason());
        ai.put("scenes", aiAssistService.scenes());
        body.put("ai", ai);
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
