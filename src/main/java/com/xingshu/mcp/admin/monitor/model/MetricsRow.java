package com.xingshu.mcp.admin.monitor.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * 网关 /internal/gateway/metrics 单行聚合（02 篇 §6）。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class MetricsRow {

    /** 网关运行时注册名 = {service}_tools_{tool} */
    private String toolName;
    private String service;
    private long total;
    private long success;
    private long fail;
    private long avgLatencyMs;
    private long maxLatencyMs;
    private String lastCallTime;
    private String lastError;

    public long getFail() {
        return fail;
    }

    public double successRate() {
        return total == 0 ? 100.0 : (success * 100.0 / total);
    }
}
