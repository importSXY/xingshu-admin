-- =============================================================
-- 升级脚本 05：移除 SSO 遗留列，认证体系收敛为 local / none
-- 破坏性变更：执行后 empl_id、department 数据不可恢复，执行前请备份：
--   mysqldump -u<user> -p <db> users > users_backup.sql
-- 适用于早期版本建库的环境；全新部署直接用 schema.sql 即可。
-- 幂等性说明：MySQL 不支持 DROP COLUMN IF EXISTS，重复执行会报 1091，
--             属预期行为，确认列已删除可忽略。
-- =============================================================

ALTER TABLE `users`
    DROP COLUMN `empl_id`,
    DROP COLUMN `department`;
