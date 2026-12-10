-- =============================================================
-- 初始化数据：角色三行（admin / developer / viewer）
-- 幂等：重复执行不会产生重复数据
-- =============================================================

-- 同 schema.sql：客户端默认字符集可能是 latin1，必须先显式声明
SET NAMES 'utf8mb4' COLLATE 'utf8mb4_general_ci';

USE `xingshu`;

INSERT IGNORE INTO `roles` (`code`, `name`) VALUES
    ('admin',     '管理员：全部权限 + 用户/角色管理 + 网关实例管理 + YApi 配置管理'),
    ('developer', '开发者：服务/工具 CRUD、发布、YApi 导入、在线调试'),
    ('viewer',    '只读：列表/详情/监控/审计查看');
