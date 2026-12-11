package com.xingshu.mcp.admin.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 建议留存：一次调用一行，记录最终建议与采纳状态。
 *
 * <p>只有建议与状态，不含模型原始输出与提示词；平台私有表，不参与任何下发链路。</p>
 */
@Data
@TableName("ai_suggestions")
public class AiSuggestion {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 场景：toolName / paramDesc / templateRepair */
    private String scene;

    /** 目标类型：import-draft / tool */
    private String targetType;

    /** 目标标识（草稿 id / 工具名） */
    private String targetId;

    private String serviceName;

    private String toolName;

    /** 规范化输入的 SHA-256，用于复用与去重计费 */
    private String inputDigest;

    /** 建议结果 JSON（最终态） */
    private String suggestionJson;

    private String provider;

    private String model;

    /** pending / applied / dismissed */
    private String status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime appliedAt;
}
