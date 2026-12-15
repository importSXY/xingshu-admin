-- =============================================================
-- mcp-gateway-admin-service 平台私有数据建库建表 DDL
-- MySQL 8.x / utf8mb4 / InnoDB
-- 依据：docs/tech/03-管理后端设计.md §3
-- 说明：MCP 服务/工具实体以 Nacos 为事实源，不落库；
--       本库仅保存平台私有数据（用户/角色/审计/接口来源凭证/网关实例/业务元数据/导入草稿/消费端统计）。
-- =============================================================

-- 显式声明连接字符集：官方 mysql 镜像的客户端在 locale 为 C 时会把
-- character_set_client 解析成 latin1，本文件是 UTF-8 字节，会被按 latin1
-- 解成“ç³»ç»Ÿ”这类乱码再以 utf8mb4 存库（双重编码）。
SET NAMES 'utf8mb4' COLLATE 'utf8mb4_general_ci';

CREATE DATABASE IF NOT EXISTS `xingshu`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE `xingshu`;

-- -------------------------------------------------------------
-- 用户表：由引导管理员或管理员创建，密码 BCrypt 存储
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `users` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `email`         VARCHAR(128) NOT NULL COMMENT '邮箱',
    `username`      VARCHAR(64)  DEFAULT NULL COMMENT '登录名',
    `password_hash` VARCHAR(100) DEFAULT NULL COMMENT '密码哈希（BCrypt）',
    `name`          VARCHAR(64)  DEFAULT NULL COMMENT '姓名',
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
-- 接口来源配置：支持 YApi / OpenAPI(Swagger)，凭证 AES-256 加密存储
-- 表名与语义：一行 = 一个「接口文档来源」，YApi 只是其中一种来源类型
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `api_doc_sources` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name`         VARCHAR(128) NOT NULL COMMENT '来源显示名',
    `source_type`  VARCHAR(32)  NOT NULL DEFAULT 'YAPI' COMMENT '来源类型：YAPI / OPENAPI',
    `base_url`     VARCHAR(256) NOT NULL DEFAULT '' COMMENT '服务地址；YApi 为站点地址，OpenAPI 可为空',
    `spec_url`     VARCHAR(512) NOT NULL DEFAULT '' COMMENT 'OpenAPI 文档地址（source_type=OPENAPI）',
    `auth_header`  VARCHAR(128) NOT NULL DEFAULT '' COMMENT '鉴权头名称，如 Authorization / X-API-Key（可空）',
    `project_id`   BIGINT       NULL COMMENT '来源侧项目 ID（YApi 专用，OpenAPI 为 NULL）',
    `token_cipher` VARCHAR(512) NOT NULL DEFAULT '' COMMENT '凭证密文（YApi token / OpenAPI 鉴权值）',
    `created_by`   VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人 email',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_api_doc_source` (`source_type`, `base_url`, `project_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='接口文档来源配置';

-- -------------------------------------------------------------
-- 网关实例：监控轮询与在线调试目标
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_instances` (
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name`       VARCHAR(128) NOT NULL COMMENT '实例名称',
    `base_url`   VARCHAR(256) NOT NULL COMMENT '实例地址，如 http://10.x.x.x:8080',
    `env_tag`    VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '环境标签：test/prod',
    `status`     VARCHAR(16)  NOT NULL DEFAULT 'ENABLED' COMMENT '手动标记：ENABLED/DISABLED',
    `internal_token_cipher` VARCHAR(512) NOT NULL DEFAULT '' COMMENT '内部令牌密文（AES-256-GCM，Base64）',
    `internal_token_hint`   VARCHAR(8)   NOT NULL DEFAULT '' COMMENT '令牌指纹（明文末 4 位）',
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
-- 接口导入草稿：DRAFT → PUBLISHED
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `import_drafts` (
    `id`                  BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `source_id`           BIGINT       NOT NULL COMMENT '接口文档来源 ID（api_doc_sources.id）',
    `target_mcp_service`  VARCHAR(128) NOT NULL DEFAULT '' COMMENT '目标 MCP 服务名（发布时回填）',
    `draft_json`          JSON         NOT NULL COMMENT '草稿内容（工具列表 + _unmapped 区域）',
    `status`              VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT '状态：DRAFT/PUBLISHED',
    `created_by`          VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人 email',
    `created_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_draft_source` (`source_id`),
    KEY `idx_draft_status` (`status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='接口导入草稿';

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

-- -------------------------------------------------------------
-- 网关租户：仅归属与启停（PRD FR-TENANT）
-- 停用后其下所有密钥立即失效（下发快照时标记 tenantDisabled）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_tenants` (
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `name`       VARCHAR(128) NOT NULL COMMENT '租户名',
    `note`       VARCHAR(512) NOT NULL DEFAULT '' COMMENT '备注',
    `status`     VARCHAR(16)  NOT NULL DEFAULT 'ENABLED' COMMENT 'ENABLED/DISABLED',
    `created_by` VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tenant_name` (`name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='调用方租户';

-- -------------------------------------------------------------
-- 密钥：只存哈希与前缀（PRD FR-KEY / SECURITY.md）
-- 轮换时旧行置 ROTATING 并记录 rotated_at，24h 宽限期内仍可用
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_api_keys` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `tenant_id`    BIGINT       NOT NULL COMMENT '所属租户',
    `name`         VARCHAR(128) NOT NULL COMMENT '密钥名称',
    `key_prefix`   VARCHAR(24)  NOT NULL COMMENT '展示前缀（明文前 16 位）',
    `key_hash`     CHAR(64)     NOT NULL COMMENT 'SHA-256(明文) 十六进制',
    `rpm`          INT          NOT NULL DEFAULT 600 COMMENT '本密钥每分钟上限',
    `expires_at`   DATETIME     DEFAULT NULL COMMENT '到期时间，NULL=永久',
    `status`       VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ROTATING/REVOKED',
    `rotated_at`   DATETIME     DEFAULT NULL COMMENT '置为 ROTATING 的时间（宽限期起点）',
    `last_used_at` DATETIME     DEFAULT NULL COMMENT '最近使用时间（明细回写）',
    `note`         VARCHAR(512) NOT NULL DEFAULT '' COMMENT '备注',
    `created_by`   VARCHAR(128) NOT NULL DEFAULT '' COMMENT '创建人',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_key_hash` (`key_hash`),
    KEY `idx_key_tenant` (`tenant_id`),
    KEY `idx_key_prefix` (`key_prefix`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='调用方 API 密钥';

-- -------------------------------------------------------------
-- 密钥 <-> 分组（多对多）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_api_key_groups` (
    `id`         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    `api_key_id` BIGINT      NOT NULL COMMENT '密钥 ID',
    `group_name` VARCHAR(64) NOT NULL COMMENT '虚拟 MCP Server 分组名',
    `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_key_group` (`api_key_id`, `group_name`),
    KEY `idx_key_group_name` (`group_name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='密钥分组授权';

-- -------------------------------------------------------------
-- 分组限流总阀（可选覆盖；无记录则取 Σ 密钥 rpm）
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_group_limits` (
    `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `group_name` VARCHAR(64)  NOT NULL COMMENT '虚拟 MCP Server 分组名',
    `rpm`        INT          NOT NULL COMMENT '分组每分钟总上限',
    `updated_by` VARCHAR(128) NOT NULL DEFAULT '' COMMENT '最后修改人',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_limit` (`group_name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='分组限流总阀';

-- -------------------------------------------------------------
-- 调用明细：只落 tools/call 与被拦截请求；保留 90 天
-- request_id 不唯一：同一请求可能因重试上报多条，查询按 id 排序
-- -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gateway_call_logs` (
    `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `request_id`     VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '网关生成或客户端透传的 X-Request-Id',
    `called_at`      DATETIME(3)  NOT NULL COMMENT '请求进入网关时间',
    `instance_id`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '网关实例标识',
    `method`         VARCHAR(32)  NOT NULL DEFAULT '' COMMENT 'initialize/tools/list/tools/call/ping 等',
    `tool_name`      VARCHAR(191) NOT NULL DEFAULT '' COMMENT 'tools/call 的工具名',
    `service`        VARCHAR(128) NOT NULL DEFAULT '' COMMENT '上游服务名（若能解析）',
    `server_group`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '命中的虚拟 Server 分组',
    `tenant_id`      BIGINT       DEFAULT NULL COMMENT '租户 ID',
    `tenant_name`    VARCHAR(128) NOT NULL DEFAULT '' COMMENT '租户名称快照',
    `api_key_id`     BIGINT       DEFAULT NULL COMMENT '密钥 ID',
    `key_prefix`     VARCHAR(24)  NOT NULL DEFAULT '' COMMENT '密钥展示前缀',
    `client_name`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT 'X-MCP-Client / UA 产品名',
    `remote_addr`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '调用方地址',
    `user_agent`     VARCHAR(256) NOT NULL DEFAULT '' COMMENT 'User-Agent',
    `result_code`    VARCHAR(16)  NOT NULL DEFAULT '' COMMENT '200/401/403/429/500 等',
    `is_error`       TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '1 = 失败',
    `reject_reason`  VARCHAR(32)  NOT NULL DEFAULT '' COMMENT 'NO_KEY/INVALID_KEY/EXPIRED/REVOKED/TENANT_DISABLED/NO_GROUP_PERM/RATE_LIMIT_KEY/RATE_LIMIT_GROUP',
    `latency_ms`     INT          NOT NULL DEFAULT 0 COMMENT '耗时（毫秒）',
    `response_bytes` INT          NOT NULL DEFAULT 0 COMMENT '响应体字节数',
    PRIMARY KEY (`id`),
    KEY `idx_call_time` (`called_at`),
    KEY `idx_call_group_time` (`server_group`, `called_at`),
    KEY `idx_call_key_time` (`key_prefix`, `called_at`),
    KEY `idx_call_tool_time` (`tool_name`, `called_at`),
    KEY `idx_call_result_time` (`result_code`, `called_at`),
    KEY `idx_call_request` (`request_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='MCP 调用明细';

-- -------------------------------------------------------------
-- 工具结构化描述：保存工具时拼装成 tools[].description 写回 Nacos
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

-- -------------------------------------------------------------
-- AI 建议留存（upgrade-10）：一次调用一行，前端采纳/忽略时回写状态，
-- input_digest 命中已采纳记录时直接复用，不重复调用模型。平台私有表。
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
