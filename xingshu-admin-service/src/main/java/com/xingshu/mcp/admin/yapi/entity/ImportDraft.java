package com.xingshu.mcp.admin.yapi.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * YApi 导入草稿：DRAFT → PUBLISHED。
 */
@Data
@TableName("import_drafts")
public class ImportDraft {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PUBLISHED = "PUBLISHED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 来源 YApi 项目配置 ID */
    private Long yapiProjectId;

    /** 目标 MCP 服务名（发布时回填） */
    private String targetMcpService;

    /** 草稿内容 JSON（工具列表 + _unmapped 区域） */
    private String draftJson;

    /** DRAFT / PUBLISHED */
    private String status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
