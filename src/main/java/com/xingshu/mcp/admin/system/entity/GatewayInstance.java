package com.xingshu.mcp.admin.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 网关实例：监控轮询与在线调试目标。
 */
@Data
@TableName("gateway_instances")
public class GatewayInstance {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** 实例地址，如 http://10.0.0.1:8080 */
    private String baseUrl;

    /** 环境标签 test/prod */
    private String envTag;

    /** 手动标记 ENABLED/DISABLED（DISABLED 不参与轮询与调试） */
    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
