package com.xingshu.mcp.admin.audit.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 操作审计记录。
 */
@Data
@TableName("audit_logs")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 操作人邮箱 */
    private String operatorEmail;

    /** 动作，如 service.create / tool.update / draft.publish */
    private String action;

    /** 目标类型：service/tool/draft/user/instance/api-doc-source */
    private String targetType;

    /** 目标标识（服务名/工具名/版本等） */
    private String targetId;

    /** 请求摘要 JSON（参数已脱敏） */
    private String detail;

    /** SUCCESS / FAIL */
    private String result;

    private Long costMs;

    private String ip;

    private LocalDateTime createdAt;

    /** 目标显示名：查询时按 targetType+targetId 批量解析（用户/实例/YApi 项目/草稿的数字 ID → 名称），不入库 */
    @TableField(exist = false)
    private String targetName;
}
