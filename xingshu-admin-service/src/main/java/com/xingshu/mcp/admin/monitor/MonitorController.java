package com.xingshu.mcp.admin.monitor;

import com.xingshu.mcp.admin.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 监控聚合查询（03 篇 §7）：所有登录角色可读。
 */
@RestController
@RequestMapping("/api/v1/monitor")
@RequiredArgsConstructor
public class MonitorController {

    private final MonitorService monitorService;

    /** 集群概览。 */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        return Result.ok(monitorService.overview());
    }

    /** 单服务维度。 */
    @GetMapping("/services/{name}")
    public Result<Map<String, Object>> serviceDetail(@PathVariable String name) {
        return Result.ok(monitorService.serviceDetail(name));
    }

    /** 实例维度（含清单生效状态）。 */
    @GetMapping("/instances")
    public Result<List<Map<String, Object>>> instances() {
        return Result.ok(monitorService.instances());
    }

    /** 消费端（MCP 客户端）活跃度：谁在调、请求量、最近活跃时间（多实例合并）。 */
    @GetMapping("/consumers")
    public Result<Map<String, Object>> consumers() {
        return Result.ok(monitorService.consumers());
    }
}
