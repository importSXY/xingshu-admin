-- =============================================================
-- 升级 06：租户 / API Key / 分组授权 / 分组限流 / 调用明细
-- -------------------------------------------------------------
-- 适用范围：已按 upgrade-01 ~ upgrade-05 升级过的既有库
-- 变更性质：纯新增（5 张新表），不改动、不删除既有表与数据
-- 依赖：MySQL 8.0+
-- 回滚：DROP TABLE gateway_call_logs, gateway_api_key_groups,
--       gateway_group_limits, gateway_api_keys, gateway_tenants;
-- 执行建议：业务低峰期执行；执行前备份（mysqldump 即可）
-- =============================================================

-- -------------------------------------------------------------
-- 网关租户：仅归属与启停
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
-- 密钥：只存 SHA-256 指纹与前缀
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
    `rotated_at`   DATETIME     DEFAULT NULL COMMENT '置为 ROTATING 的时间（24h 宽限期起点）',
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
