-- =============================================================
-- 升级脚本 07：表名对齐实际语义
-- 背景：`yapi_projects` 已演进为「接口文档来源配置」，支持 YApi / OpenAPI 等多种来源，
--       原表名会让人误以为只存 YApi 项目；草稿表的外键列同理（yapi_project_id）。
-- 变更：yapi_projects → api_doc_sources；import_drafts.yapi_project_id → source_id；
--       相关索引同步改名（纯元数据变更，不重建数据）。
-- 影响：本脚本执行后必须部署配套版本（实体 @TableName / 草稿字段已同步调整），
--       旧版本代码将找不到原表名。
-- =============================================================

USE `xingshu`;

-- 1. 来源配置表改名
RENAME TABLE `yapi_projects` TO `api_doc_sources`;

ALTER TABLE `api_doc_sources`
    RENAME INDEX `idx_yapi_project` TO `idx_api_doc_source`;

ALTER TABLE `api_doc_sources`
    MODIFY COLUMN `project_id` BIGINT NULL COMMENT '来源侧项目 ID（YApi 专用，OpenAPI 为 NULL）',
    MODIFY COLUMN `base_url` VARCHAR(256) NOT NULL DEFAULT '' COMMENT '服务地址；YApi 为站点地址，OpenAPI 可为空',
    COMMENT = '接口文档来源配置';

-- 2. 草稿表外键列改名
ALTER TABLE `import_drafts`
    CHANGE COLUMN `yapi_project_id` `source_id` BIGINT NOT NULL COMMENT '接口文档来源 ID（api_doc_sources.id）';

ALTER TABLE `import_drafts`
    RENAME INDEX `idx_draft_project` TO `idx_draft_source`;

ALTER TABLE `import_drafts`
    COMMENT = '接口导入草稿';
