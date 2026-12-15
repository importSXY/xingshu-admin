-- =============================================================
-- 升级脚本：SSO / LDAP 登录接入与页面配置
-- 适用：已按旧版 schema.sql 建库的环境；新库直接用 schema.sql 即可
-- 变更：
--   1. identity_providers 外部身份源配置（LDAP / OIDC），敏感凭据 AES 密文入库
--   2. user_identities 平台用户与外部身份（OIDC sub / LDAP entryUUID）映射
-- =============================================================

-- -------------------------------------------------------------
-- 外部身份源配置：由管理员在「系统设置 → 登录与认证」页面维护
-- 本地账号（LOCAL）为平台内置，不落本表
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `identity_providers` (
    `id`            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    `code`          VARCHAR(64)   NOT NULL COMMENT '身份源标识（回调 URL 用，小写字母/数字/_/-）',
    `name`          VARCHAR(128)  NOT NULL COMMENT '展示名称（登录页按钮/下拉文案）',
    `type`          VARCHAR(16)   NOT NULL COMMENT '类型：LDAP / OIDC',
    `enabled`       TINYINT(1)    NOT NULL DEFAULT 1 COMMENT '是否启用',
    `sort_order`    INT           NOT NULL DEFAULT 0 COMMENT '登录页排序',
    `config_json`   TEXT          NULL COMMENT '非敏感配置 JSON（端点/过滤器/属性映射/建档策略）',
    `secret_cipher` VARCHAR(1024) NULL COMMENT '敏感凭据密文（clientSecret / bindPassword，AES-256-GCM）',
    `secret_hint`   VARCHAR(16)   NOT NULL DEFAULT '' COMMENT '敏感凭据掩码指纹',
    `created_by`    VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '创建人',
    `created_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_identity_provider_code` (`code`),
    KEY `idx_identity_provider_enabled` (`enabled`, `type`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='外部身份源配置';

-- -------------------------------------------------------------
-- 用户身份映射：外部身份首次登录绑定/建档后记录
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_identities` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`           BIGINT       NOT NULL COMMENT '关联 users.id',
    `provider_id`       BIGINT       NOT NULL COMMENT '关联 identity_providers.id',
    `external_id`       VARCHAR(255) NOT NULL COMMENT '外部身份稳定标识：OIDC sub / LDAP entryUUID（缺省回退 DN）',
    `external_username` VARCHAR(128) NOT NULL DEFAULT '' COMMENT '外部用户名',
    `external_email`    VARCHAR(128) NULL COMMENT '外部邮箱',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '绑定时间',
    `last_login_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近登录时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_identity_provider_external` (`provider_id`, `external_id`),
    KEY `idx_identity_user` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='用户外部身份映射';
