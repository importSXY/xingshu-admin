package com.xingshu.mcp.admin.tenant.controller;

import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.tenant.dto.TenantModels;
import com.xingshu.mcp.admin.tenant.service.CallLogService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 网关内部上报入口：调用明细批量投递。
 *
 * <p>鉴权由 {@link InternalTokenFilter} 完成（{@code X-Internal-Token}），此处不再套 JWT。</p>
 */
@Slf4j
@RestController
@RequestMapping("/internal/gateway")
@RequiredArgsConstructor
public class GatewayIngestController {

    private final CallLogService callLogService;

    @PostMapping("/call-logs")
    public Result<Map<String, Object>> ingest(@Valid @RequestBody TenantModels.CallLogIngestRequest request) {
        int accepted = callLogService.ingest(request);
        return Result.ok(Map.of("accepted", accepted));
    }
}
