-- -------------------------------------------------------------
-- 升级 03：网关多虚拟 MCP Server 分组
--
-- 背景：网关从单 Server 改为「一个分组一个独立 MCP Server + 独立端点」，
--       default 组沿用 /mcp（存量客户端无感），其余分组为 /mcp/{group}。
-- 影响：service_bindings 增加 server_group，上线时按该字段归组发布清单。
-- 兼容：线上网关若尚未升级，清单里仍会保留平铺的 serviceNames 字段，旧网关可继续消费（视为单组）。
-- -------------------------------------------------------------

ALTER TABLE `service_bindings`
    ADD COLUMN `server_group` VARCHAR(64) NOT NULL DEFAULT 'default'
        COMMENT '网关虚拟 MCP Server 分组（default 端点 /mcp，其余 /mcp/{group}）'
        AFTER `biz_desc`;
