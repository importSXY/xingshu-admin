package com.xingshu.mcp.admin.service.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 服务业务元数据：与 Nacos 按 mcpServiceName 关联（平台私有数据）。
 */
@Data
@TableName("service_bindings")
public class ServiceBinding {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** MCP 服务名（Nacos 侧 name） */
    private String mcpServiceName;

    private String namespace;

    private String groupName;

    /** 后端服务名（Nacos 命名服务） */
    private String backendServiceRef;

    /** 负责人 email */
    private String owner;

    /** 网关虚拟 MCP Server 分组，空等价 default（端点 /mcp） */
    private String serverGroup;

    /** 标签，逗号分隔 */
    private String tags;

    private String bizDesc;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
