package com.xingshu.mcp.admin.service.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工具结构化描述：与 Nacos 工具定义按 (serviceName, toolName) 关联（平台私有数据）。
 *
 * <p>Nacos 侧 {@code tools[].description} 仍是唯一下发字段，本表只在保存工具时参与拼装，
 * 用于编辑态回显与后续 AI 优化，不改变 MCP 协议结构。</p>
 */
@Data
@TableName("tool_descriptions")
public class ToolDescription {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** MCP 服务名（Nacos 侧 name） */
    private String serviceName;

    /** 工具名（Nacos tools[].name） */
    private String toolName;

    /** 做什么（必填，短句） */
    private String audience;

    /** 何时用 */
    private String whenToUse;

    /** 返回什么 */
    private String returns;

    /** 前置条件 / 注意事项 */
    private String cautions;

    /** 来源：manual / apidoc / ai */
    private String source;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
