-- =============================================================
-- mcp-gateway-admin-service 平台私有数据建库建表 DDL
-- MySQL 8.x / utf8mb4 / InnoDB
-- 依据：docs/tech/03-管理后端设计.md §3
-- 说明：MCP 服务/工具实体以 Nacos 为事实源，不落库；
--       本库仅保存平台私有数据（用户/角色/审计/YApi token/网关实例/业务元数据/导入草稿/消费端统计）。
-- =============================================================

CREATE DATABASE IF NOT EXISTS `xingshu`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE `xingshu`;

-- -------------------------------------------------------------
-- 用户表：SSO 首次登录按 email 自动建档；local 模式由引导管理员/管理员创建
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `users` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `email`         VARCHAR(128) NOT NULL COMMENT '邮箱（唯一标识，SSO 建档键）',
    `username`      VARCHAR(64)  DEFAULT NULL COMMENT '本地登录名（local 模式），SSO 用户为空',
    `password_hash` VARCHAR(100) DEFAULT NULL COMMENT '本地密码（BCrypt），SSO 用户为空',
    `empl_id`       VARCHAR(64)  DEFAULT NULL COMMENT '员工 ID',
    `name`          VARCHAR(64)  DEFAULT NULL COMMENT '姓名',
    `department`    VARCHAR(128) DEFAULT NULL COMMENT '部门',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/DISABLED',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '建档时间',
    `last_login_at` DATETIME     DEFAULT NULL COMMENT '最近登录时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_users_email` (`email`),
    UNIQUE KEY `uk_users_username` (`username`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='平台用户';

-- -------------------------------------------------------------
-- 角色表：admin / developer / viewer（由 data.sql 初始化三行）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `roles` (
    `id`   BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `code` VARCHAR(32) NOT NULL COMMENT '角色编码：admin/developer/viewer',
    `name` VARCHAR(64) NOT NULL COMMENT '角色名称',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_roles_code` (`code`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='角色';

-- -------------------------------------------------------------
-- 用户-角色关联：多对多（预留），一期一人一角
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_roles` (
    `id`      BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '用户 ID',
    `role_id` BIGINT NOT NULL COMMENT '角色 ID',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_role` (`user_id`, `role_id`),
    KEY `idx_user_roles_user` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='用户角色关联';

-- -------------------------------------------------------------
-- 操作审计表：@Audited 切面写入
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_logs` (
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `operator_email` VARCHAR(128) NOT NULL DEFAULT '' COMMENT '操作人邮箱',
    `action`         VARCHAR(64)  NOT NULL COMMENT '动作，如 service.create',
    `target_type`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '目标类型：service/tool/draft/user/instance...',
    `target_id`      VARCHAR(128) NOT NULL DEFAULT '' COMMENT '目标标识（服务名/工具名/版本等）',
    `detail`         JSON         DEFAULT NULL COMMENT '请求摘要（参数已脱敏）',
    `result`         VARCHAR(16)  NOT NULL DEFAULT 'SUCCESS' COMMENT '结果：SUCCESS/FAIL',
    `cost_ms`        BIGINT       NOT NULL DEFAULT 0 COMMENT '耗时毫秒',
    `ip`             VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '来源 IP',
    `created_at`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
    PRIMARY KEY (`id`),
    KEY `idx_audit_operator` (`operator_email`),
    KEY `idx_audit_target` (`target_type`, `target_id`),
    KEY `idx_audit_created_at` (`created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='操作审计';

-- -------------------------------------------------------------
-- 接口来源配置（原 YApi 项目）：支持 YApi / OpenAPI(Swagger)，凭证 AES-256 加密存储
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `yapi_projects` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name`         VARCHAR(128) NOT NULL COMMENT '来源显示名',
    `source_type`  VARCHAR(32)  NOT NULL DEFAULT 'YAPI' COMMENT '来源类型：YAPI / OPENAPI',
    `base_url`     VARCHAR(256) NOT NULL DEFAULT '' COMMENT '服务地址，如 https://yapi.example.com',
    `spec_url`     VARCHAR(512) NOT NULL DEFAULT '' COMMENT 'OpenAPI 文档地址（source_type=OPENAPI）',
    `auth_header`  VARCHAR(128) NOT NULL DEFAULT '' COMMENT '鉴权头名称，如 Authorization / X-API-Key（可空）',
    `project_id`   BIGINT       NULL COMMENT 'YApi 项目 ID（YApi 专用）',
    `token_cipher` VARCHAR(512) NOT NULL DEFAULT '' COMMENT '凭证密文（YApi token / OpenAPI 鉴权值）',
    `created_by`   VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人 email',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_yapi_project` (`source_type`, `base_url`, `project_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='接口来源配置';

-- -------------------------------------------------------------
-- 网关实例：监控轮询与在线调试目标
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_instances` (
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name`       VARCHAR(128) NOT NULL COMMENT '实例名称',
    `base_url`   VARCHAR(256) NOT NULL COMMENT '实例地址，如 http://10.x.x.x:8080',
    `env_tag`    VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '环境标签：test/prod',
    `status`     VARCHAR(16)  NOT NULL DEFAULT 'ENABLED' COMMENT '手动标记：ENABLED/DISABLED',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_gateway_base_url` (`base_url`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='网关实例';

-- -------------------------------------------------------------
-- 服务业务元数据：与 Nacos 按 mcp_service_name 关联
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `service_bindings` (
    `id`                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `mcp_service_name`    VARCHAR(128) NOT NULL COMMENT 'MCP 服务名（Nacos 侧 name）',
    `namespace`           VARCHAR(128) NOT NULL DEFAULT 'public' COMMENT '后端服务命名空间',
    `group_name`          VARCHAR(128) NOT NULL DEFAULT 'DEFAULT_GROUP' COMMENT '后端服务分组',
    `backend_service_ref` VARCHAR(256) NOT NULL DEFAULT '' COMMENT '后端服务名（Nacos 命名服务）',
    `owner`               VARCHAR(128) NOT NULL DEFAULT '' COMMENT '负责人 email',
    `tags`                VARCHAR(512) NOT NULL DEFAULT '' COMMENT '标签（逗号分隔）',
    `biz_desc`            VARCHAR(512) NOT NULL DEFAULT '' COMMENT '业务描述',
    `server_group`        VARCHAR(64)  NOT NULL DEFAULT 'default' COMMENT '网关虚拟 MCP Server 分组（default 端点 /mcp，其余 /mcp/{group}）',
    `created_by`          VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人 email',
    `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_binding_service` (`mcp_service_name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='服务业务元数据';

-- -------------------------------------------------------------
-- YApi 导入草稿：DRAFT → PUBLISHED
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `import_drafts` (
    `id`                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `yapi_project_id`     BIGINT       NOT NULL COMMENT '来源 YApi 项目配置 ID',
    `target_mcp_service`  VARCHAR(128) NOT NULL DEFAULT '' COMMENT '目标 MCP 服务名（发布时回填）',
    `draft_json`          JSON         NOT NULL COMMENT '草稿内容（工具列表 + _unmapped 区域）',
    `status`              VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT/PUBLISHED',
    `created_by`          VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人 email',
    `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_draft_project` (`yapi_project_id`),
    KEY `idx_draft_status` (`status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='YApi 导入草稿';

-- -------------------------------------------------------------
-- 消费端累计统计：requests/failures 为跨网关重启的历史累计，
-- reported_* 为上次轮询读取的进程内计数（算增量用，管理端重启也不会重复累加）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_consumer_stats` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `instance_id`       BIGINT       NOT NULL COMMENT '网关实例 ID',
    `consumer_name`     VARCHAR(191) NOT NULL COMMENT '客户端标识：X-MCP-Client → User-Agent 产品名+IP → IP',
    `requests`          BIGINT       NOT NULL DEFAULT 0 COMMENT '历史累计请求数（MCP 端点请求，不是工具调用数）',
    `failures`          BIGINT       NOT NULL DEFAULT 0 COMMENT '历史累计失败数（4xx/5xx）',
    `reported_requests` BIGINT       NOT NULL DEFAULT 0 COMMENT '上次轮询读到的进程内请求数（增量基线）',
    `reported_failures` BIGINT       NOT NULL DEFAULT 0 COMMENT '上次轮询读到的进程内失败数（增量基线）',
    `first_seen`        DATETIME     DEFAULT NULL COMMENT '首次出现时间',
    `last_seen`         DATETIME     DEFAULT NULL COMMENT '最近调用时间',
    `user_agent`        VARCHAR(256) NOT NULL DEFAULT '' COMMENT '最近一次 User-Agent',
    `addresses`         VARCHAR(512) NOT NULL DEFAULT '' COMMENT '来源地址，多个用 / 分隔',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_consumer_instance` (`instance_id`, `consumer_name`),
    KEY `idx_consumer_last_seen` (`last_seen`),
    KEY `idx_consumer_updated_at` (`updated_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='消费端累计调用统计';

-- -------------------------------------------------------------
-- 消费端按天趋势：每个自然日的增量，保留 90 天
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_consumer_daily` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `stat_date`     DATE         NOT NULL COMMENT '统计日期（自然日）',
    `instance_id`   BIGINT       NOT NULL COMMENT '网关实例 ID',
    `consumer_name` VARCHAR(191) NOT NULL COMMENT '客户端标识',
    `requests`      BIGINT       NOT NULL DEFAULT 0 COMMENT '当日请求数',
    `failures`      BIGINT       NOT NULL DEFAULT 0 COMMENT '当日失败数',
    `first_seen`    DATETIME     DEFAULT NULL COMMENT '当日首次调用时间',
    `last_seen`     DATETIME     DEFAULT NULL COMMENT '当日最近调用时间',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_consumer_daily` (`stat_date`, `instance_id`, `consumer_name`),
    KEY `idx_consumer_daily_date` (`stat_date`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='消费端按天调用趋势';
