# 后端架构（仓库根）

管理平台后端服务。封装 **Nacos 3 MCP Registry**、**接口导入（YApi / OpenAPI）**、**在线调试** 与 **实时监控** 四大能力，通过统一 REST 契约向 `ui/` 前端提供数据。

<p>
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring%20Boot-3.4-6DB33F?logo=springboot&logoColor=white">
  <img alt="MyBatis-Plus" src="https://img.shields.io/badge/MyBatis--Plus-3.5.9-red">
  <img alt="JWT" src="https://img.shields.io/badge/JWT-HS256-orange">
  <img alt="Port" src="https://img.shields.io/badge/Port-8081-informational">
</p>

---

## 目录

- [技术栈](#技术栈)
- [模块结构](#模块结构)
- [请求处理链路](#请求处理链路)
- [认证与授权](#认证与授权)
- [SPI 扩展点](#spi-扩展点)
- [接口导入管线](#接口导入管线)
- [在线调试](#在线调试)
- [监控聚合](#监控聚合)
- [环境变量](#环境变量)
- [数据库](#数据库)
- [本地启动](#本地启动)
- [统一响应与错误码](#统一响应与错误码)
- [接口一览](#接口一览)
- [已知降级与假设](#已知降级与假设)

---

## 技术栈

| 组件 | 版本 | 用途 |
|---|---|---|
| JDK | 17 | `maven.compiler.parameters=true`，依赖参数名做 SpEL 求值 |
| Spring Boot | 3.4.1 | Web / Security / Validation / AOP |
| MyBatis-Plus | 3.5.9 | 数据访问（含 `mybatis-plus-jsqlparser` 分页） |
| MySQL | 8.x | 平台私有数据 |
| JWT | jjwt 0.12.6 | HS256，会话 8h |
| Nacos Client | 3.3.1 | MCP 注册发现 + `ConfigService` 发布服务清单 |
| MCP Java SDK | 2.2.0 | 在线调试客户端（统一走 Jackson 2 序列化栈） |
| 服务端口 | `8081` | |

> MCP SDK 2.x 默认带 Jackson 3 实现，但 Boot 3.4 的 `jackson-bom` 会把它压回 2.18，导致运行时 `NoClassDefFoundError: JsonSerializeAs`。因此显式排除 `mcp-json-jackson3`、改用 `mcp-json-jackson2`。

---

## 模块结构

```mermaid
flowchart TB
    subgraph api["Web 层"]
        C1["AuthController"]
        C2["McpServiceController / ToolController"]
        C3["ApiDocController"]
        C4["DebugController"]
        C5["MonitorController"]
        C6["User / Audit / Instance / Capability"]
    end

    subgraph core["业务层"]
        S1["AuthService<br/>+ AuthProvider 路由"]
        S2["McpServiceService<br/>+ TemplateValidator"]
        S3["ApiDocImportService<br/>+ ApiDocBrowseService"]
        S4["DebugService<br/>+ McpClientManager"]
        S5["MonitorService<br/>+ MetricsPoller"]
    end

    subgraph spi["SPI 抽象"]
        P1["McpRegistry"]
        P2["ServiceListStore"]
        P3["ApiDocSource"]
    end

    subgraph impl["默认实现"]
        I1["NacosMcpAdminClient"]
        I2["ServiceListPublisher"]
        I3["YapiClient / OpenApiDocClient"]
    end

    subgraph infra["基础设施"]
        F1["GlobalExceptionHandler<br/>Result / ErrorCode"]
        F2["SecurityConfig<br/>JwtAuthenticationFilter"]
        F3["AuditAspect<br/>@Audited"]
        F4["CommonConfig<br/>CORS / CryptoUtils / Masker"]
    end

    C1 & C2 & C3 & C4 & C5 & C6 --> S1 & S2 & S3 & S4 & S5
    S1 & S2 & S3 --> P1 & P2 & P3
    P1 --> I1
    P2 --> I2
    P3 --> I3
    infra -.-> api & core
```

```
src/main/java/com/xingshu/mcp/admin/
├── common/       统一响应 Result、错误码 ErrorCode、异常、AES 加解密、CORS、分页、脱敏
├── auth/         认证 SPI（local/none）、JWT 签发/校验/黑名单、Spring Security RBAC
├── spi/          外部依赖扩展点：McpRegistry / ServiceListStore / ApiDocSource / AiAssist
├── audit/        @Audited 注解 + AOP 切面 + 审计查询服务
├── ai/           AI 辅助：兼容 OpenAI 协议实现、场景开关、输出校验、建议留存与采纳率
├── nacos/        Nacos 3 控制台 API 封装（McpRegistry 实现）、服务清单发布（ServiceListStore 实现）
├── apidoc/       接口导入管线：来源配置、映射转换、草稿导入/发布
├── service/      MCP 服务/工具管理、模版子集校验
├── debug/        在线调试代理（MCP 长连）
├── monitor/      网关实例指标聚合（10s 轮询 + 环形快照）
└── system/       用户/角色、网关实例、审计日志实体与控制器
src/main/resources/  application.yml、application-test.yml
```

---

## 请求处理链路

每一个 `/api/v1/**` 请求都经过固定的四道处理：

```mermaid
sequenceDiagram
    autonumber
    participant W as 浏览器
    participant F as JwtAuthenticationFilter
    participant S as SecurityConfig
    participant C as Controller
    participant A as AuditAspect
    participant R as Result

    W->>F: Authorization: Bearer <token>
    F->>F: 解析 HS256 + 查黑名单
    alt token 无效 / 过期 / 已登出
        F-->>W: 401
    else 有效
        F->>S: 注入 Authentication(roles)
        S->>S: 路径 + 方法 授权判定
        alt 权限不足
            S-->>W: 403
        else 通过
            S->>C: 进入业务方法
            C->>A: @Audited 环绕
            A->>A: 记录入参（脱敏）、耗时、结果
            C-->>R: 返回值
            R-->>W: { code, message, data }
        end
    end
```

异常统一由 `GlobalExceptionHandler` 收敛为 `Result`，业务异常抛 `BizException(ErrorCode)`，前端拿到的永远是可展示的文案，不会裸露堆栈。

---

## 认证与授权

由 `AUTH_MODE` 切换，两种模式共用同一套 JWT 会话与 RBAC，业务代码无需改动：

| 模式 | 说明 | 适用场景 |
|---|---|---|
| `local`（默认） | 平台账号密码登录，BCrypt 存储 | 开箱即用、私有化部署 |
| `none` | 关闭认证，全部请求以匿名管理员执行 | 仅本地体验 / 内网演示 |

```mermaid
flowchart LR
    A["POST /auth/login"] --> B{"AUTH_MODE"}
    B -->|local| C["LocalAuthProvider<br/>BCrypt 校验"]
    B -->|none| E["NoneAuthProvider<br/>匿名管理员"]
    C & E --> F["JwtTokenProvider 签发"]
    F --> G["后续请求携带 Bearer token"]
```

- 新增认证方式：实现 `AuthProvider` 接口并注册为 Bean（`AuthService` 按 `mode()` 路由）。
- `local` 模式首次启动按 `BOOTSTRAP_ADMIN_*` 创建引导管理员（默认 `admin` / `admin123456`），使用默认密码会打印告警。
- `none` 模式启动时打印告警，**禁止用于生产**。
- 登出仅把 token 加入**内存黑名单**，重启即清空；会话有效性最终以 JWT 过期为准。

---

## SPI 扩展点

三个外部依赖都抽成接口，默认实现开箱可用；更换实现时业务层无需改动。

| 扩展点 | 接口 | 默认实现 | 配置项 |
|---|---|---|---|
| MCP 注册中心 | `spi/McpRegistry` | `nacos/NacosMcpAdminClient` | `NACOS_SERVER_ADDR` |
| 网关服务清单 | `spi/ServiceListStore` | `nacos/ServiceListPublisher` | `NACOS_SERVER_ADDR` + `service-list.*` |
| API 文档源 | `spi/ApiDocSource` | `apidoc/YapiClient`、`apidoc/OpenApiDocClient` | 界面配置 |
| AI 辅助 | `spi/AiAssist` | `ai/OpenAiCompatibleAiAssist`；未启用时 `ai/NoopAiAssist` | `xingshu.ai.*`（`AI_ENABLED` / `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL`，配置齐全即全场景开启） |

```mermaid
flowchart TB
    BIZ["McpServiceService<br/>ApiDocImportService<br/>ApiDocBrowseService"] --> I["spi 接口"]
    I --> N["Nacos 实现"]
    I --> Y["YApi 实现"]
    I --> O["OpenAPI 实现"]
    I --> X["自定义实现<br/>@Component"]
```

- 业务层只依赖接口，不再直接引用 Nacos / YApi 实现类。
- 未配置时返回**可读错误**（`2020` 注册中心未配置 / `3010` 文档源未配置），而非底层连接异常。
- **接口来源改由界面维护**：YApi 站点 / OpenAPI 文档地址 / 鉴权值随每条来源配置走，由 `ApiDocSourceRegistry` 按 `sourceType` 分发。
- `GET /api/v1/capabilities` 返回各实现的 `{id, available, reason}`；`apiDoc` 恒可用并附带 `types`（`YAPI` / `OPENAPI`）。
- 新增来源：实现 `ApiDocSource` 并标注 `@Component`，声明 `sourceType()` 即可（如 Apifox、Postman 集合），浏览与导入逻辑无需改动。

---

## 接口导入管线

从一份接口文档到一批可用的 MCP 工具，中间有明确的状态流转：

```mermaid
stateDiagram-v2
    [*] --> 来源配置
    来源配置 --> 浏览接口: 连通性测试通过
    浏览接口 --> 勾选接口
    勾选接口 --> 草稿: 自动映射 Tool 名 / 描述 / Schema
    草稿 --> 草稿: 人工编辑 + 预检
    草稿 --> 已发布: 写入 Nacos（DRAFT → PUBLISHED）
    已发布 --> [*]

    note right of 草稿
        未映射字段汇总到 _unmapped 区域，
        便于识别需要手工补全的参数
    end note
```

**映射规则要点**

| 环节 | 处理 |
|---|---|
| 工具名 | 由路径 + 方法推导，经 `ToolNameValidator` 校验合法性 |
| 描述 | 取接口标题 / 备注摘要 |
| 入参 Schema | Path / Query / Header / Body 参数 → JSON Schema |
| 协议转化 | 生成嵌套式 `requestTemplate` / `argsPosition` / `responseTemplate` |
| 结构校验 | `TemplateShape` 保证落库结构与网关要求一致 |
| 前端预检 | `template-lint.ts` 在提交前做语法检查 |

---

## 在线调试

调试是**服务端代理**，不是浏览器直连——避免把网关地址与令牌暴露到前端。

```mermaid
sequenceDiagram
    autonumber
    participant FE as 调试控制台
    participant DB as McpClientManager
    participant GW as 网关
    participant BS as 业务服务

    FE->>DB: GET /debug/{instanceId}/tools
    DB->>GW: MCP initialize + tools/list
    GW-->>DB: 工具清单 + inputSchema
    DB-->>FE: 渲染表单（按 Schema 生成）
    FE->>DB: POST /debug/{instanceId}/call {tool, args}
    DB->>GW: tools/call
    GW->>BS: HTTP 调用
    BS-->>GW: 业务响应
    GW-->>DB: CallToolResult
    DB-->>FE: { content, isError, latencyMs }
```

- 会话按需重建 + 5s 去抖 + 失败重试一次，非后台保活心跳。
- 超时上限 35s（大于网关 30s 硬编码上限）。
- 返回 `content`（MCP 原始内容数组）、`isError`、`latencyMs`。

---

## 监控聚合

管理端不做指标存储，只做**聚合与差分**；历史数据的取舍由使用方决定。

```mermaid
flowchart LR
    P["MetricsPoller<br/>每 10s"] -->|"X-Internal-Token"| G["网关<br/>/internal/gateway/metrics"]
    G --> H["InstanceSnapshotHolder<br/>环形快照"]
    H --> S["MonitorService"]
    S -->|"相邻快照差分"| Q["qpsSeries"]
    S -->|"工具前缀聚合"| T["服务维度"]
    S --> API["/monitor/overview<br/>/monitor/services/{name}"]
```

- 指标命名 `{service}_tools_{tool}`，服务维度由前缀规则推导。
- `qpsSeries` 由相邻快照差分得到，服务首次上线需 **≥2 个采样周期（约 20s）** 后才产出序列。
- 实例不可达时标记 DOWN，不影响其他实例。

---

## 环境变量

所有密钥以 `${ENV_VAR}` 占位注入，**禁止入库明文**。

| 变量 | 必填 | 说明 | 本地默认 |
|---|---|---|---|
| `MYSQL_HOST` / `MYSQL_PORT` | 否 | MySQL 地址 | `localhost` / `3306` |
| `MYSQL_DATABASE` | 否 | 数据库名 | `xingshu` |
| `MYSQL_USER` / `MYSQL_PASSWORD` | 否 | MySQL 账号 | `root` / `root` |
| `AUTH_MODE` | 否 | `local` / `none` | `local` |
| `BOOTSTRAP_ADMIN_USERNAME` / `_PASSWORD` | 否 | 引导管理员（仅 `local`） | `admin` / `admin123456` |
| `CORS_ALLOWED_ORIGINS` | 否 | 允许的前端来源 | `http://localhost:5173` |
| `DB_TYPE` | 否 | MyBatis-Plus `DbType` 枚举名 | `MYSQL` |
| `JWT_SECRET` | 是（生产） | HS256 密钥，**≥32 字节强随机** | dev 占位值 |
| `NACOS_SERVER_ADDR` | 否 | 控制台地址；留空即视为未配置 | `http://localhost:8848` |
| `NACOS_USERNAME` / `NACOS_PASSWORD` | 是 | Nacos 控制台账号 | `nacos` / `nacos` |
| 网关内部令牌 | 是 | 不再走环境变量：在「系统 → 网关实例」按实例登记，各网关可用不同值 | — |
| `YAPI_AES_KEY` | 是 | 来源凭证的 AES-256 加密口令 | dev 占位值 |

---

## 数据库

```bash
mysql -u root -p < ../sql/schema.sql   # 建库 + 16 张表（utf8mb4）
mysql -u root -p < ../sql/data.sql     # 初始化角色 admin/developer/viewer
```

16 张表：`users`、`roles`、`user_roles`、`audit_logs`、`api_doc_sources`、`gateway_instances`、`service_bindings`、`tool_descriptions`、`import_drafts`、`gateway_consumer_stats`、`gateway_consumer_daily`、`gateway_tenants`、`gateway_api_keys`、`gateway_api_key_groups`、`gateway_group_limits`、`gateway_call_logs`。

`tool_descriptions` 存工具的结构化描述四段（做什么 / 何时用 / 返回什么 / 注意事项），由 `ToolDescriptionService` 拼装后覆盖写入 Nacos 的 `tools[].description`；四段全空时回退为原始 `description`。

详细字段与关系见 [管理平台 README 的数据模型](../README.md#数据模型)。

> 库名默认 **`xingshu`**，`application.yml` 与 `application-test.yml` 统一读取 `MYSQL_DATABASE`（默认值 `xingshu`），两个 profile 不再有差异。

---

## 本地启动

```bash
# 依赖编译
mvn -q clean compile -DskipTests

# 运行（覆盖密钥）
export JWT_SECRET=please-change-me-to-32bytes-min-secret
export NACOS_USERNAME=nacos
export NACOS_PASSWORD=nacos
export YAPI_AES_KEY=xxx
mvn spring-boot:run -Dspring-boot.run.profiles=test
```

Windows PowerShell 用 `$env:NAME="value"` 语法代替 `export`。

健康检查（白名单，无需登录）：

```
GET http://localhost:8081/api/v1/health
```

---

## 统一响应与错误码

所有接口返回 `Result`：

```json
{ "code": 0, "message": "success", "data": { } }
```

| 段 | 含义 |
|---|---|
| `1001~1008` | 认证 / 权限（未登录、无权限、账号禁用、密码错误、模式不支持、原密码错误等） |
| `2000~2020` | Nacos 交互（鉴权、未找到、超时、清单发布失败、注册中心未配置） |
| `3000~3010` | 接口文档来源（交互失败、凭证失效、来源未配置、文档源未配置） |
| `4000~4003` | 校验（参数、模版、工具名、草稿状态） |
| `5000~5010` | 网关实例（不存在、不可达、调试会话失败） |
| `9999` | 系统兜底 |

---

## 接口一览

| 模块 | 方法与路径 | 权限 |
|---|---|---|
| 认证 | `GET /api/v1/health`、`GET /api/v1/auth/config`、`POST /api/v1/auth/login` | 白名单 |
| 认证 | `GET /api/v1/auth/me`、`POST /api/v1/auth/logout`、`POST /api/v1/auth/password` | 登录 |
| 能力探测 | `GET /api/v1/capabilities` | 登录 |
| MCP 服务 | `GET/POST /api/v1/mcp-services`、`GET/PUT/DELETE /api/v1/mcp-services/{name}` | 读:登录 / 写:developer+ |
| 发布 | `POST /api/v1/mcp-services/{name}/publish`、`/online`、`/offline` | developer+ |
| 工具 | `GET /api/v1/mcp-services/{name}/tools`、`POST/PUT/DELETE .../tools/{tool}`、`POST .../toggle` | 读:登录 / 写:developer+ |
| 模版校验 | `POST /api/v1/templates/validate` | developer+ |
| 接口导入 | `GET/POST/PUT/DELETE /api/v1/api-docs/sources`、`POST /api/v1/api-docs/sources/test`、`GET /api/v1/api-docs/source-types` | 读:登录 / 写:admin 或创建人 |
| 接口导入 | `GET /api/v1/api-docs/sources/{id}/cats`、`/interfaces`、`/import/drafts` 系列 | developer+ |
| 调试 | `GET /api/v1/debug/{instanceId}/tools`、`POST /api/v1/debug/{instanceId}/call` | developer+ |
| 监控 | `GET /api/v1/monitor/overview`、`/services/{name}`、`/instances` | 登录 |
| 用户 | `GET /api/v1/users`、`POST /api/v1/users`、`POST /api/v1/users/{id}/password`、`PUT /api/v1/users/{id}/roles` | admin |
| 审计 | `GET /api/v1/audit-logs` | admin |
| 实例 | `GET /api/v1/gateway-instances`（读全员）/ `POST/PUT/DELETE`（写 admin） | 见左 |
| AI 辅助 | `POST /api/v1/ai/tool-names`、`/param-descriptions`、`/tool-description`、`/template-repair`、`POST /ai/suggestions/{id}/status`、`GET /ai/suggestions/stats` | developer+ |

### 联调注意点

1. **统一响应包**：所有接口均包在 `Result` 内，前端需解 `data`。
2. **CORS**：由 `SecurityConfig` 消费 `CommonConfig` 提供的 `CorsConfigurationSource`，允许携带凭证。
3. **登出语义**：`POST /api/v1/auth/logout` 仅将 token 加入内存黑名单；重启后端后黑名单清空。
4. **实例列表权限放宽**：`GET /api/v1/gateway-instances` 对全体登录用户可读（供调试/监控下拉），写操作限 `admin`。
5. **监控指标**：`qpsSeries` 由相邻快照差分得到，服务首次上线需 ≥2 个采样周期（约 20s）后才产出序列。

---

## 已知降级与假设

- **Nacos 控制台请求体格式**：`create`/`update` 采用 `form-urlencoded`（携带 JSON 字符串规格，贴近 Nacos console 行为），`import`/`execute` 采用 JSON body。若目标 Nacos 版本行为不同，只需调整 `NacosMcpAdminClient` 的请求构造。
- **调试长连重连策略**：按需重建 + 5s 去抖 + 失败重试一次，非后台保活心跳。
- **Nacos 客户端版本**：使用 `nacos-client 3.3.1` 对接 Nacos 3 服务端；若服务端强制更高版本鉴权需替换对应 SDK。
- **依赖未配置时的行为**：注册中心或文档源未配置时，相关接口返回可读错误（`2020` / `3010`）而非启动失败；MCP 服务管理、工具管理、发布等功能本身依赖注册中心，未配置时不可用属预期行为。

---

## 许可证

[Apache License 2.0](../LICENSE)
