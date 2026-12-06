-- =============================================================
-- 升级脚本：接口导入来源从「部署方配置 YApi」改为「界面化多来源」
-- 适用：已按旧版 schema.sql 建库的环境；新库直接用 schema.sql 即可
-- 变更：yapi_projects 增加 source_type / spec_url / auth_header，
--       project_id 允许为空（OpenAPI 无项目 ID）
-- =============================================================

ALTER TABLE `yapi_projects`
    ADD COLUMN `source_type` VARCHAR(32) NOT NULL DEFAULT 'YAPI'
        COMMENT '来源类型：YAPI / OPENAPI' AFTER `name`,
    ADD COLUMN `spec_url` VARCHAR(512) NOT NULL DEFAULT ''
        COMMENT 'OpenAPI 文档地址（source_type=OPENAPI）' AFTER `base_url`,
    ADD COLUMN `auth_header` VARCHAR(128) NOT NULL DEFAULT ''
        COMMENT '鉴权头名称，如 Authorization / X-API-Key（可空）' AFTER `spec_url`,
    MODIFY COLUMN `project_id` BIGINT NULL COMMENT 'YApi 项目 ID（YApi 专用）',
    MODIFY COLUMN `base_url` VARCHAR(256) NOT NULL DEFAULT '' COMMENT '服务地址，如 https://yapi.example.com',
    MODIFY COLUMN `token_cipher` VARCHAR(512) NOT NULL DEFAULT '' COMMENT '凭证密文（YApi token / OpenAPI 鉴权值）',
    DROP INDEX `idx_yapi_project`,
    ADD INDEX `idx_yapi_project` (`source_type`, `base_url`, `project_id`);

-- 存量数据均为 YApi 来源，显式回填（新增列默认值已覆盖，此处仅保证语义清晰）
UPDATE `yapi_projects` SET `source_type` = 'YAPI' WHERE `source_type` = '' OR `source_type` IS NULL;
