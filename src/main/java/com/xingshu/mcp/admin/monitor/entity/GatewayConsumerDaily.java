package com.xingshu.mcp.admin.monitor.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 消费端按天调用趋势（每个「日期 + 网关实例 + 客户端」一行，保留 90 天）。
 */
@Data
@TableName("gateway_consumer_daily")
public class GatewayConsumerDaily {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 统计日期（自然日） */
    private LocalDate statDate;

    private Long instanceId;

    private String consumerName;

    private Long requests;

    private Long failures;

    /** 当日首次调用时间 */
    private LocalDateTime firstSeen;

    /** 当日最近调用时间 */
    private LocalDateTime lastSeen;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
