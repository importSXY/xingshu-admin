package com.xingshu.mcp.admin.tenant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 密钥与虚拟 MCP Server 分组的授权关系。
 */
@Data
@TableName("gateway_api_key_groups")
public class GatewayApiKeyGroup {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long apiKeyId;

    /** MCP 分组名，default 对应端点 /mcp */
    private String groupName;

    private LocalDateTime createdAt;
}
