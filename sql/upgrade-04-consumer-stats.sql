-- -------------------------------------------------------------
-- 升级 04：消费端（MCP 客户端）调用统计落库
--
-- 背景：网关的消费端计数在进程内累计，重启归零；管理端把每轮轮询读到的
--       绝对计数按「增量」累加进库，网关重启或管理端重启都不会丢历史。
-- 表：
--   gateway_consumer_stats  每个 (实例, 客户端) 一行：历史累计 + 上次读数（增量基线）+ 身份信息
--   gateway_consumer_daily  每个 (日期, 实例, 客户端) 一行：按天趋势（保留 90 天）
-- 保留：管理端每日 03:30 清理，日表按 stat_date、累计表按 updated_at 保留 90 天。
-- 兼容：不改变任何既有表；旧版网关没有 /internal/gateway/consumers 时只是不写数据。
-- -------------------------------------------------------------

-- -------------------------------------------------------------
-- 消费端累计统计：requests/failures 为跨网关重启的历史累计，
-- reported_* 为上次轮询读取的进程内计数（用于算增量，管理端重启也不会重复累加）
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
-- 消费端按天趋势：记录每个自然日的增量，供最近 7 天 / 历史趋势查询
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
