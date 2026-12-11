-- -------------------------------------------------------------
-- upgrade-10：AI 建议留存
-- 每次 AI 建议落一行，前端采纳/忽略时回写状态，用于采纳率统计与回溯；
-- input_digest 为规范化输入的 SHA-256，命中已采纳记录时直接复用，不重复调用模型。
-- 平台私有表，不参与任何下发链路。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ai_suggestions` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `scene`           VARCHAR(32)  NOT NULL COMMENT '场景：toolName/paramDesc/templateRepair',
    `target_type`     VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '目标类型：import-draft/tool',
    `target_id`       VARCHAR(191) NOT NULL DEFAULT '' COMMENT '目标标识（草稿 id / 工具名）',
    `service_name`    VARCHAR(128) NOT NULL DEFAULT '' COMMENT 'MCP 服务名',
    `tool_name`       VARCHAR(128) NOT NULL DEFAULT '' COMMENT '工具名',
    `input_digest`    CHAR(64)     NOT NULL COMMENT '规范化输入的 SHA-256',
    `suggestion_json` MEDIUMTEXT   NULL COMMENT '建议结果（最终态，不含模型原始输出）',
    `provider`        VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '实现标识',
    `model`           VARCHAR(128) NOT NULL DEFAULT '' COMMENT '模型名',
    `status`          VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending/applied/dismissed',
    `created_by`      VARCHAR(128) NOT NULL DEFAULT '' COMMENT '发起人',
    `created_at`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `applied_at`      DATETIME     NULL COMMENT '采纳时间',
    PRIMARY KEY (`id`),
    KEY `idx_ai_digest` (`scene`, `input_digest`, `status`),
    KEY `idx_ai_scene_time` (`scene`, `created_at`),
    KEY `idx_ai_service` (`service_name`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='AI 建议留存';
