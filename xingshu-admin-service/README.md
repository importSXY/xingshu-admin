# mcp-gateway-admin-service

MCP 网关管理平台后端服务。封装 **Nacos 3 MCP Registry**、**接口导入（YApi / OpenAPI）**、**在线调试**与**实时监控**四大能力，
通过统一 REST 契约向 `mcp-gateway-admin-web` 前端提供数据。

> 设计依据：`docs/tech/03-管理后端设计.md`、`docs/tech/01-总体架构设计.md`

---

## 1. 技术栈

| 组件 | 版本 / 说明 |
| --- | --- |
| JDK | 17（`maven.compiler.parameters=true`，依赖参数名做 SpEL 求值） |
| Spring Boot | 3.4.1（Web / Security / Validation / AOP） |
| MyBatis-Plus | 3.5.9 + MySQL 8 |
| JWT | jjwt 0.12.6（HS256，会话 8h） |
| Nacos Client | 2.4.3（ConfigService 发布服务清单） |
| MCP Java SDK | 0.14.0（在线调试 SSE 客户端） |
| 服务端口 | `8081` |

---

## 2. 目录结构

```
src/main/java/com/xingshu/mcp/admin/
├── common/       统一响应 Result、错误码 ErrorCode、异常、AES 加解密、CORS、分页、脱敏
├── auth/         认证 SPI（local/sso/none）、JWT 签发/校验/黑名单、Spring Security RBAC
├── spi/          外部依赖扩展点：McpRegistry / ServiceListStore / ApiDocSource
├── audit/        @Audited 注解 + AOP 切面 + 审计查询服务
├── nacos/        Nacos 3 控制台 API 封装（McpRegistry 实现）、服务清单发布（ServiceListStore 实现）
├── yapi/         接口导入管线：来源配置（YApi / OpenAPI）、映射转换、草稿导入/发布
├── service/      MCP 服务/工具管理、模版子集校验
├── debug/        在线调试代理（MCP SSE 长连）
├── monitor/      网关实例指标聚合（10s 轮询 + 环形快照）
└── system/       用户/角色、网关实例、审计日志实体与控制器
src/main/resources/  application.yml、application-test.yml
```

---

## 3. 认证模式

由 `AUTH_MODE` 切换，三种模式共用同一套 JWT 会话与 RBAC，业务代码无需改动：

| 模式 | 说明 | 适用场景 |
| --- | --- | --- |
| `local`（默认） | 平台账号密码登录，BCrypt 存储 | 开箱即用、私有化部署、无统一认证 |
| `sso` | 外部 OAuth2.0 授权码模式，首次登录按邮箱建档 | 已有统一认证的企业 |
| `none` | 关闭认证，全部请求以匿名管理员执行 | 仅本地体验 / 内网演示 |

- 新增认证方式：实现 `AuthProvider` 接口并注册为 Bean 即可（`AuthService` 按 `mode()` 路由）。
- `local` 模式首次启动会按 `BOOTSTRAP_ADMIN_*` 创建引导管理员（默认 `admin` / `admin123456`），
  使用默认密码会在日志中打印告警；登录后可在顶栏「修改密码」更换。
- 其余账号由管理员在「用户管理 → 新建用户」创建，支持重置密码。
- `none` 模式启动时会打印告警，**禁止用于生产**。

---

## 4. 扩展点（SPI）与能力探测

三个外部依赖都抽成了接口，默认实现开箱可用；更换实现时业务层无需改动：

| 扩展点 | 接口 | 默认实现 | 配置项 |
| --- | --- | --- | --- |
| MCP 注册中心 | `spi/McpRegistry` | `nacos/NacosMcpAdminClient` | `NACOS_SERVER_ADDR` |
| 网关服务清单 | `spi/ServiceListStore` | `nacos/ServiceListPublisher` | `NACOS_SERVER_ADDR` + `service-list.*` |
| API 文档源 | `spi/ApiDocSource` | `yapi/YapiClient`、`yapi/OpenApiDocClient` | 界面配置（「接口导入」页） |

- 业务层（`McpServiceService`、`YapiImportService`、`YapiBrowseService` 等）只依赖接口，
  不再直接引用 Nacos / YApi 实现类。
- 未配置时返回可读错误（`2020` 注册中心未配置 / `3010` 文档源未配置），而不是底层连接异常。
- **接口来源改由界面维护**：`YapiProjectService` 不再读部署方全局地址，
  YApi 站点 / OpenAPI 文档地址 / 鉴权值都随每条来源配置走，由 `ApiDocSourceRegistry`
  按 `sourceType` 分发到 `YapiClient` 或 `OpenApiDocClient`。
- `GET /api/v1/capabilities` 返回各实现的 `{id, available, reason}`；
  `apiDoc` 恒为可用并附带 `types`（`YAPI` / `OPENAPI`）。
- 新增来源：实现 `ApiDocSource` 并标注 `@Component`，声明 `sourceType()` 即可
  （如接入 Apifox 私有 API、Postman 集合），浏览与导入逻辑无需改动。

---

## 5. 环境变量

所有密钥均以 `${ENV_VAR}` 占位注入，**禁止入库明文**。

| 变量 | 必填 | 说明 | 本地默认 |
| --- | --- | --- | --- |
| `MYSQL_HOST` / `MYSQL_PORT` | 否 | MySQL 地址 | `localhost` / `3306` |
| `MYSQL_USER` / `MYSQL_PASSWORD` | 否 | MySQL 账号 | `root` / `root` |
| `AUTH_MODE` | 否 | `local` / `sso` / `none` | `local` |
| `BOOTSTRAP_ADMIN_USERNAME` / `BOOTSTRAP_ADMIN_PASSWORD` | 否 | 引导管理员账号（仅 `local`，首次启动创建） | `admin` / `admin123456` |
| `CORS_ALLOWED_ORIGINS` | 否 | 允许的前端来源，逗号分隔 | `http://localhost:5173` |
| `DB_TYPE` | 否 | MyBatis-Plus `DbType` 枚举名 | `MYSQL` |
| `SSO_APP_ID` | 仅 `sso` 模式 | SSO 应用 appid | 空 |
| `SSO_CLIENT_SECRET` | 仅 `sso` 模式 | SSO 客户端密钥 | 空 |
| `JWT_SECRET` | 是（生产） | HS256 密钥，**≥32 字节强随机** | dev 占位值 |
| `NACOS_SERVER_ADDR` | 否 | Nacos 控制台地址（`xingshu.nacos.console-base-url`），留空即视为未配置 | `http://localhost:8848` |
| `NACOS_USER` / `NACOS_PASSWORD` | 是 | Nacos 控制台账号 | `nacos` / `nacos` |
| `GATEWAY_INTERNAL_TOKEN` | 是 | 访问网关 `/internal/**` 的令牌 | `dev-internal-token` |
| `YAPI_AES_KEY` | 是 | 接口来源凭证（YApi token / OpenAPI 鉴权值）的 AES-256 加密口令 | dev 占位值 |

Nacos contextPath、namespace 及服务清单 dataId/group 在 `application.yml` 中配置，可按环境覆盖。

---

## 6. 数据库初始化

```
mysql -u root -p < ../sql/schema.sql     # 建库 + 8 张表（utf8mb4）
mysql -u root -p < ../sql/data.sql       # 初始化角色 admin/developer/viewer
```

8 张表：`users`、`roles`、`user_roles`、`gateway_instances`、`audit_logs`、`service_bindings`、`yapi_projects`、`import_drafts`。

已按旧版建库的环境，执行一次 `sql/upgrade-01-local-auth.sql` 补充 `users.username` / `users.password_hash` 列后即可启用 `local` 模式。

---

## 7. 本地启动

```bash
# 依赖编译
mvn -q clean compile -DskipTests

# 运行（覆盖密钥）
set SSO_APP_ID=xxx
set SSO_CLIENT_SECRET=xxx
set JWT_SECRET=please-change-me-to-32bytes-min-secret
set NACOS_USER=nacos
set NACOS_PASSWORD=nacos
set GATEWAY_INTERNAL_TOKEN=xxx
set YAPI_AES_KEY=xxx
mvn spring-boot:run
```

健康检查（白名单，无需登录）：

```
GET http://localhost:8081/api/v1/health
```

---

## 8. 统一响应与错误码

所有接口返回 `Result`：

```json
{ "code": 0, "message": "success", "data": { } }
```

`code != 0` 即失败，`message` 为可展示文案。错误码分段：

| 段 | 含义 |
| --- | --- |
| `1001~1008` | 认证 / 权限（未登录、SSO 失效、禁用、账号密码错误、模式不支持、原密码错误等） |
| `2000~2020` | Nacos 交互（鉴权、未找到、超时、清单发布失败、注册中心未配置） |
| `3000~3010` | YApi（交互失败、token 失效、项目未配置、文档源未配置） |
| `4000~4003` | 校验（参数、模版、工具名、草稿状态） |
| `5000~5010` | 网关实例（不存在、不可达、调试会话失败） |
| `9999` | 系统兜底 |

---

## 9. 主要接口一览

| 模块 | 方法与路径 | 权限 |
| --- | --- | --- |
| 认证 | `GET /api/v1/health`、`GET /api/v1/auth/config`、`POST /api/v1/auth/login`、`POST /api/v1/auth/sso/callback`、`GET /api/v1/auth/sso-config` | 白名单 |
| 认证 | `GET /api/v1/auth/me`、`POST /api/v1/auth/logout`、`POST /api/v1/auth/password` | 登录 |
| 能力探测 | `GET /api/v1/capabilities`（注册中心 / 服务清单 / 文档源可用性） | 登录 |
| MCP 服务 | `GET/POST /api/v1/mcp-services`、`GET/PUT/DELETE /api/v1/mcp-services/{name}` | 读:登录 / 写:developer+ |
| 发布 | `POST /api/v1/mcp-services/{name}/publish`、`/online`、`/offline` | developer+ |
| 工具 | `GET /api/v1/mcp-services/{name}/tools`、`POST/PUT/DELETE .../tools/{tool}`、`POST .../toggle` | 读:登录 / 写:developer+ |
| 模版校验 | `POST /api/v1/templates/validate` | developer+ |
| 接口导入 | `GET/POST/PUT/DELETE /api/v1/yapi/projects`、`POST /api/v1/yapi/projects/test`、`GET /api/v1/yapi/source-types` | 读:登录 / 写:admin 或创建人 |
| 接口导入 | `GET /api/v1/yapi/cats`、`/interfaces`、`/import`、`/drafts` 系列 | developer+ |
| 调试 | `GET /api/v1/debug/{instanceId}/tools`、`POST /api/v1/debug/{instanceId}/call` | developer+ |
| 监控 | `GET /api/v1/monitor/overview`、`/services/{name}`、`/instances` | 登录 |
| 用户 | `GET /api/v1/users`、`POST /api/v1/users`、`POST /api/v1/users/{id}/password`、`PUT /api/v1/users/{id}/roles` | admin |
| 审计 | `GET /api/v1/audit-logs` | admin |
| 实例 | `GET /api/v1/gateway-instances`（读全员）/ `POST/PUT/DELETE`（写 admin） | 见左 |

---

## 10. 联调说明（前端契约注意点）

1. **统一 response 包**：所有接口均包在 `Result` 内，前端需解 `data`。
2. **CORS**：由 `SecurityConfig` 消费 `CommonConfig` 提供的 `CorsConfigurationSource`，允许携带凭证。
3. **认证**：`POST /api/v1/logout` 仅将 token 加入内存黑名单；重启后端后黑名单清空（会话仍以 JWT 过期为准）。
4. **实例列表权限放宽**：`GET /api/v1/gateway-instances` 对全体登录用户可读（供调试/监控下拉），写操作限 `admin`。
5. **调试接口**：`call` 返回 `content`（MCP 原始内容数组）、`isError`、`latencyMs`；超时上限 35s。
6. **监控指标**：`qpsSeries` 由相邻快照差分得到，服务首次上线需 ≥2 个采样周期（约 20s）后才产出序列。

---

## 11. 已知降级 / 假设

- **Nacos 控制台请求体格式**：`create`/`update` 采用 `form-urlencoded`（携带 JSON 字符串规格，贴近 Nacos console 行为），`import`/`execute` 采用 JSON body。若目标 Nacos 版本行为不同，仅需调整 `NacosMcpAdminClient` 的请求构造。
- **调试长连重连策略**：简化为「按需重建 + 5s 去抖 + 失败重试一次」，非后台保活心跳。
- **Nacos 客户端版本**：使用 `nacos-client 2.4.3` 连接 Nacos 3 服务端的 `ConfigService`（OpenAPI v1 兼容），若服务端强制 v3 鉴权需替换为对应 SDK。
- **依赖未配置时的行为**：注册中心或文档源未配置时，相关接口返回可读错误（`2020` / `3010`）而非启动失败；
  MCP 服务管理、工具管理、发布等功能本身依赖注册中心，未配置时不可用属预期行为。
