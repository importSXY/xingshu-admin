-- -------------------------------------------------------------
-- upgrade-08：工具结构化描述
-- 描述拆成「做什么 / 何时用 / 返回什么 / 注意事项」，保存工具时拼装成
-- tools[].description 写回 Nacos，网关与客户端无感知。
-- 平台私有表，与 Nacos 工具定义按 (service_name, tool_name) 关联。
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `tool_descriptions` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `service_name` VARCHAR(128) NOT NULL COMMENT 'MCP 服务名（Nacos 侧 name）',
    `tool_name`    VARCHAR(128) NOT NULL COMMENT '工具名（Nacos tools[].name）',
    `audience`     VARCHAR(200) NOT NULL DEFAULT '' COMMENT '做什么（必填，短句）',
    `when_to_use`  VARCHAR(500) NOT NULL DEFAULT '' COMMENT '何时用',
    `returns`      VARCHAR(500) NOT NULL DEFAULT '' COMMENT '返回什么',
    `cautions`     VARCHAR(500) NOT NULL DEFAULT '' COMMENT '前置条件 / 注意事项',
    `source`       VARCHAR(16)  NOT NULL DEFAULT 'manual' COMMENT '来源：manual/apidoc/ai',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tool_desc` (`service_name`, `tool_name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='工具结构化描述';
