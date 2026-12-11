-- -------------------------------------------------------------
-- 09 网关内部令牌改为按实例维护
--
-- 背景：管理端原先只有一个全局 GATEWAY_INTERNAL_TOKEN，所有网关必须配成同一个值。
-- 改为在「网关实例」里登记各自令牌后，一套后台即可管理使用不同令牌的多个网关；
-- 网关侧仍是自己的配置文件（xingshu.mcp.gateway.internal-token），无需改动。
--
-- 升级注意：历史实例在升级后 internal_token_cipher 为空，平台不会回落到任何全局令牌，
-- 需登录「系统 → 网关实例」为每个实例重新填一次令牌，否则监控轮询与在线调试会报
-- 「实例未登记内部令牌」。
-- -------------------------------------------------------------
ALTER TABLE `gateway_instances`
    ADD COLUMN `internal_token_cipher` VARCHAR(512) NOT NULL DEFAULT ''
        COMMENT '内部令牌密文（AES-256-GCM，Base64）' AFTER `status`,
    ADD COLUMN `internal_token_hint` VARCHAR(8) NOT NULL DEFAULT ''
        COMMENT '令牌指纹（明文末 4 位）' AFTER `internal_token_cipher`;
