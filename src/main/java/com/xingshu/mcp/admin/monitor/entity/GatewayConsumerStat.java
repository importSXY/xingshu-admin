package com.xingshu.mcp.admin.monitor.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 消费端累计调用统计（每个「网关实例 + 客户端」一行）。
 *
 * <p>requests/failures 是跨网关重启的历史累计；reported_* 是上次轮询读取的进程内计数，
 * 用作增量基线，因此管理端重启也不会把同一批计数重复累加。</p>
 */
@Data
@TableName("gateway_consumer_stats")
public class GatewayConsumerStat {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long instanceId;

    /** 调用方标识：密钥名优先（未命名密钥为展示前缀）；鉴权未启用时退回 X-MCP-Client → User-Agent 产品名+IP → IP */
    private String consumerName;

    /** 历史累计请求数（MCP 端点请求，不等于工具调用数） */
    private Long requests;

    /** 历史累计失败数（4xx/5xx） */
    private Long failures;

    /** 上次轮询读到的进程内请求数（增量基线） */
    private Long reportedRequests;

    /** 上次轮询读到的进程内失败数（增量基线） */
    private Long reportedFailures;

    private LocalDateTime firstSeen;

    private LocalDateTime lastSeen;

    private String userAgent;

    /** 来源地址，多个用 / 分隔 */
    private String addresses;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
