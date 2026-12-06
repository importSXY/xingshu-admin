# 安全策略（xingshu-admin）

## 上报漏洞

请**不要**通过公开 Issue 上报安全问题。请使用仓库的 GitHub Security Advisory（或维护者私邮）提交，并在报告中包含：

- 受影响的版本（`xingshu-admin-service` / `xingshu-admin-web`）
- 复现步骤或 PoC
- 影响评估（信息泄露 / 越权 / RCE / DoS）

修复发布前请勿公开细节。

## 安全默认值（重要）

本项目采用 **dev 便捷、prod 强校验** 的双 profile 策略：

| 配置项 | dev（默认） | prod |
|---|---|---|
| `JWT_SECRET` | 内置弱值 + 启动告警 | 必填，缺失/等长弱值拒绝启动 |
| `BOOTSTRAP_ADMIN_PASSWORD` | `admin123456` + 告警 | 必填，`admin123456` 拒绝启动 |
| `GATEWAY_INTERNAL_TOKEN` | `dev-internal-token` | 必填，须与网关 `MCP_GATEWAY_INTERNAL_TOKEN` 一致 |
| `YAPI_AES_KEY` | 内置弱值 | 必填 |
| `MYSQL_PASSWORD` | `root` | 必填，`root` 拒绝启动 |
| `NACOS_PASSWORD` | `nacos` | 必填，`nacos` 拒绝启动 |
| `CORS_ALLOWED_ORIGINS` | localhost | 含 `*` 拒绝启动 |
| `AUTH_MODE` | 允许 `none` | `none` 拒绝启动 |

生产部署务必：

```bash
export SPRING_PROFILES_ACTIVE=prod
export JWT_SECRET="$(openssl rand -base64 32)"
export BOOTSTRAP_ADMIN_PASSWORD='<首次登录后立即修改>'
export GATEWAY_INTERNAL_TOKEN='<与网关保持一致>'
export YAPI_AES_KEY="$(openssl rand -base64 32)"
export MYSQL_USER='xingshu'
export MYSQL_PASSWORD='<强口令>'
export NACOS_USER='xingshu'
export NACOS_PASSWORD='<强口令>'
export CORS_ALLOWED_ORIGINS='https://your-domain.example.com'
```

`SecurityStartupGuard` 会在 `prod` 下校验上述项，任一不满足即 **fail fast**，不会带着默认凭据启动。

## 已知取舍（请按需加固）

1. **`AUTH_MODE=none`**：注入匿名 `ROLE_ADMIN`，仅供本地演示；prod 下会被守卫拒绝。
2. **JWT 黑名单为进程内实现**：重启即失效、多实例不共享。多副本部署建议改为 Redis 等共享存储。
3. **鉴权过滤器在数据库异常时回退令牌内角色**：这是为避免 DB 抖动导致全站 401 的有意取舍；若安全优先，可改为 fail-closed。
4. **引导管理员**：首次启动按环境变量创建，创建后应立即修改口令；空口令会被拒绝创建并告警。
5. **审计日志**：记录操作人、动作与目标，敏感字段经脱敏；接入外部日志平台时请再次确认脱敏规则。

## 部署建议

- 管理端与网关均启用 HTTPS，反向代理终结 TLS。
- 数据库账号遵循最小权限，不使用 `root`。
- 定期轮换 `JWT_SECRET`（轮换后旧会话全部失效）与内部令牌。
- `/actuator` 不对外暴露，CORS 仅允许管理端域名。
