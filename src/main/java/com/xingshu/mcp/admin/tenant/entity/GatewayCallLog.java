package com.xingshu.mcp.admin.tenant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 网关调用明细：仅落 tools/call 与被拦截请求，按天清理（保留 90 天）。
 */
@Data
@TableName("gateway_call_logs")
public class GatewayCallLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 网关生成或客户端透传的 X-Request-Id */
    private String requestId;

    private LocalDateTime calledAt;

    private String instanceId;

    /** initialize / tools/list / tools/call / ping 等 */
    private String method;

    private String toolName;

    /** 上游服务名（若能解析） */
    private String service;

    private String serverGroup;

    private Long tenantId;

    private String tenantName;

    private Long apiKeyId;

    private String keyPrefix;

    private String clientName;

    private String remoteAddr;

    private String userAgent;

    /** 200 / 401 / 403 / 429 / 500 等 */
    private String resultCode;

    /** 1 = 失败 */
    private Integer isError;

    /** NO_KEY/INVALID_KEY/EXPIRED/REVOKED/TENANT_DISABLED/NO_GROUP_PERM/RATE_LIMIT_KEY/RATE_LIMIT_GROUP */
    private String rejectReason;

    private Integer latencyMs;

    private Integer responseBytes;
}
