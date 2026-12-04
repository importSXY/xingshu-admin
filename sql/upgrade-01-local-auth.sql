-- =============================================================
-- 升级脚本 01：启用本地账号密码认证（AUTH_MODE=local）
-- 适用于已按旧版 schema.sql 建库的环境；全新部署直接用 schema.sql 即可。
-- 幂等性说明：MySQL 不支持 ADD COLUMN IF NOT EXISTS，重复执行会报 1060，
--             属预期行为，确认列已存在可忽略。
-- =============================================================

ALTER TABLE `users`
    ADD COLUMN `username` VARCHAR(64) DEFAULT NULL COMMENT '本地登录名（local 模式），SSO 用户为空' AFTER `email`,
    ADD COLUMN `password_hash` VARCHAR(100) DEFAULT NULL COMMENT '本地密码（BCrypt），SSO 用户为空' AFTER `username`;

ALTER TABLE `users`
    ADD UNIQUE KEY `uk_users_username` (`username`);

-- 引导管理员由服务启动时自动创建（xingshu.auth.bootstrap.*），无需手工插入。
-- 如需为既有用户开启本地登录，可为其设置登录名并重置密码：
--   UPDATE `users` SET `username` = 'admin' WHERE `email` = 'admin@local';
--   随后由管理员登录「用户管理」页重置密码，或用 BCrypt 值直接更新 `password_hash`。
