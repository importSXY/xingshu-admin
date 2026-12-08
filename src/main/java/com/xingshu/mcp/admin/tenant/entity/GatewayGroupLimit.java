package com.xingshu.mcp.admin.tenant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分组限流总阀的显式覆盖；无记录时取该分组已授权密钥 rpm 之和。
 */
@Data
@TableName("gateway_group_limits")
public class GatewayGroupLimit {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String groupName;

    private Integer rpm;

    private String updatedBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
