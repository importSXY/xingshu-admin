# 星枢 MCP 管理平台 · Xingshu MCP Admin

> [!WARNING]
> **生产部署必读**：未显式指定 profile 时默认以 `dev` 启动，`dev` 内置仅供本地体验的弱密钥/弱口令（JWT、引导管理员 `admin/admin123456`、YApi AES 密钥、Nacos 口令等）。
> 上线前必须设置 `SPRING_PROFILES_ACTIVE=prod` 并通过环境变量注入全部密钥——缺失或仍为 dev 弱值时 `SecurityStartupGuard` 会直接拒绝启动。详见 [快速开始](#快速开始)。

<p align="center">
  <b>把 Nacos 控制台里手工维护的 MCP 配置，变成一套可审计、可调试、可观测的 Web 控制台。</b>
</p>

<p align="center">
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring%20Boot-3.4-6DB33F?logo=springboot&logoColor=white">
  <img alt="Vue" src="https://img.shields.io/badge/Vue-3.4-4FC08D?logo=vuedotjs&logoColor=white">
  <img alt="TypeScript" src="https://img.shields.io/badge/TypeScript-5.6-3178C6?logo=typescript&logoColor=white">
  <img alt="MySQL" src="https://img.shields.io/badge/MySQL-8-4479A1?logo=mysql&logoColor=white">
  <img alt="Nacos" src="https://img.shields.io/badge/Nacos-3.x-2D7FF9">
  <img alt="License" src="https://img.shields.io/badge/License-Apache%202.0-blue">
  <img alt="CI" src="https://github.com/importSXY/xingshu-admin/actions/workflows/ci.yml/badge.svg">
</p>

<p align="center">
  <b>仓库</b>：<a href="https://github.com/importSXY/xingshu-admin">xingshu-admin</a>（本仓库）·
  <a href="https://github.com/importSXY/xingshu-gateway">xingshu-gateway</a>（MCP 网关）
</p>

---

## 目录

- [为什么需要它](#为什么需要它)
- [功能地图](#功能地图)
- [架构](#架构)
- [界面导览](#界面导览)
- [快速开始](#快速开始)
- [配置](#配置)
- [角色与权限](#角色与权限)
- [数据模型](#数据模型)
- [API 概览](#api-概览)
- [仓库结构](#仓库结构)
- [工程约定](#工程约定)

---

## 为什么需要它

MCP 网关把存量 HTTP 接口暴露成 Agent 可调用的工具，但**配置这些工具本身是个苦活**：

| 痛点 | 现状 | 星枢的解法 |
|---|---|---|
| 元数据靠手工 | 服务声明、Tool 定义、参数 Schema、协议转化模版，逐个在 Nacos 控制台点 | 界面化 CRUD，表单校验 + 差异预览 |
| 服务清单写死 | `service-names` 散落在各环境 yml，改一个服务要改配置重启网关 | 清单在界面维护，发布即热更新 |
| 接了不知道对不对 | 只能外部找 MCP Client 试，失败无上下文 | 内置在线调试，按 Schema 生成表单直接调 |
| 线上跑成什么样 | 调用量、成功率、耗时完全不可见 | 实时指标看板，10s 刷新 |
| 谁改的说不清 | 无留痕 | 全量操作审计，参数脱敏入库 |

它不替代 Nacos，也不侵入网关——只是一层**配置面**，把重复劳动收敛掉。

---

## 功能地图

```mermaid
mindmap
  root((星枢 MCP 管理平台))
    仪表盘
      网关实例状态
      调用量 / 成功率 / 耗时
      服务维度下钻
    服务管理
      服务列表
      创建 / 编辑
      版本与发布
      上线 / 下线
    工具管理
      工具列表
      结构化描述（做什么 / 何时用 / 返回什么 / 注意事项）
      参数 Schema 编辑
      协议转化模版
      启用 / 停用
    接口导入
     接口来源配置（YApi / OpenAPI）
     浏览接口并勾选
     草稿 → 发布
    在线调试
      实时 tools/list
      按 Schema 生成表单
      tools/call 回显
    系统管理
      用户与角色
      网关实例
      审计日志
```

**核心流程**

```mermaid
flowchart LR
    A["① 配置接口来源<br/>YApi / OpenAPI"] --> B["② 浏览接口并勾选"]
    B --> C["③ 生成导入草稿<br/>自动映射 Schema"]
    C --> D["④ 编辑与校验"]
    D --> E["⑤ 发布为 MCP 服务"]
    E --> F["⑥ 发布服务清单"]
    F --> G["⑦ 网关热更新<br/>免重启生效"]
    G --> H["⑧ 在线调试验证"]
    H --> I["⑨ 仪表盘观察"]
    I -.->|"指标异常回流"| D

    style A fill:#eff6ff
    style E fill:#f5f3ff
    style G fill:#fef3c7
```

---

## 架构

```mermaid
flowchart TB
    subgraph fe["管理前端 · Vue 3 + Vite"]
        UI["页面 / 组件<br/>Element Plus + ECharts + Monaco"]
        API["api/ · axios 封装<br/>统一 Result 解包"]
        ST["stores/ · Pinia<br/>auth / app"]
        UI --> API --> ST
    end

    subgraph be["管理后端 · Spring Boot 3.4"]
        SEC["SecurityConfig<br/>JWT + RBAC"]
        SVC["业务层<br/>服务 / 工具 / 导入 / 调试 / 监控"]
        SPI["SPI 抽象层"]
        NAC["NacosMcpAdminClient<br/>ServiceListPublisher"]
        YAPI["YapiClient<br/>OpenApiDocClient"]
        SEC --> SVC --> SPI
        SPI --> NAC
        SPI --> YAPI
    end

    DB[("MySQL 8<br/>平台私有数据")]
    N3[("Nacos 3<br/>MCP Registry")]
    GW["星枢 MCP Gateway<br/>/internal/gateway/**"]
    YS["YApi / OpenAPI 文档"]

    UI -->|"/api/v1/**"| SEC
    SVC --> DB
    NAC -->|"控制台 API + 配置发布"| N3
    YAPI -->|"OpenAPI 拉取"| YS
    SVC -->|"指标轮询"| GW

    style be fill:#eff6ff,stroke:#2D7FF9
    style fe fill:#f0fdf4,stroke:#4FC08D
```

**分层原则**

- **事实源分离**：MCP 服务与工具的**实体**以 Nacos 为准，不落库；MySQL 只存平台**私有数据**（用户、角色、审计、来源凭证、实例、导入草稿、工具结构化描述）。
- **SPI 解耦**：`McpRegistry`、`ServiceListStore`、`ApiDocSource` 三个接口隔离外部依赖，换注册中心或换文档源不影响业务层。
- **降级友好**：未配置 Nacos 或文档源时，相关接口返回**可读错误码**（`2020` / `3010`）而非启动失败，前端据此隐藏入口。

---

## 界面导览

| 页面 | 路由 | 能力 |
|---|---|---|
| **仪表盘** | `/monitor` | 网关实例状态、服务调用量 / 成功率 / 平均与最大耗时、服务下钻 |
| **服务指标** | `/monitor/service/:name` | 单服务的工具级指标明细与调用样本 |
| **调用日志** | `/calls` | 全链路调用明细与拒绝原因，按时间 / 状态 / 关键字过滤 |
| **服务管理** | `/service` | 服务列表、状态、协议、工具数 |
| **创建 / 编辑服务** | `/service/create`、`/service/:name/edit` | 服务名、描述、协议、后端绑定、分组 |
| **服务详情** | `/service/:name` | 版本、发布状态、工具清单 |
| **工具列表** | `/tool` | 全量工具检索，按描述完整度（已完整 / 待完善）筛选 |
| **工具编辑器** | `/service/:name/tool/:tool` | 结构化描述四段 + 参数 Schema 表编辑器 + 转化模版（Monaco） |
| **接口导入** | `/apidoc` | 来源配置 → 浏览接口 → 勾选 → 草稿（逐条改工具名、补描述）→ 发布 |
| **在线调试** | `/debug` | 实时工具浏览、按 Schema 生成表单、调用回显 |
| **租户与密钥** | `/system/tenant` | 租户 / 分组限流配置，API Key 签发 / 轮换 / 吊销 |
| **用户管理** | `/system/user` | 用户 CRUD、角色分配、重置密码 |
| **网关实例** | `/system/instance` | 实例登记、实时拓扑、发布生效校验与实例巡检 |
| **审计日志** | `/system/audit` | 按操作人 / 目标 / 时间检索 |

### 页面截图

#### 观测：先看跑得怎么样

![仪表盘](docs/screenshots/dashboard.png)

*仪表盘：实例健康状态，近 1 小时的调用量 / 成功率 / 平均与最大耗时，失败调用 Top、最近错误与服务分布。*

![调用日志](docs/screenshots/call-log.png)

*调用日志：每次调用都留有租户、分组、实例、工具、耗时与**被拦截原因**（限流 / 鉴权 / 分组未授权），可按时间、状态、关键字过滤——线上「这个请求为什么被拒」不必再翻网关日志。*

#### 配置：服务和工具都在这改

![服务管理](docs/screenshots/service-list.png)

*服务管理：按分组归集，实时展示在线 / 草稿 / 下线状态、近 1 分钟调用量与成功率；右侧可直接复制 `mcpServers` 客户端接入片段。*

![服务详情](docs/screenshots/service-detail.png)

*服务详情：指标 + 服务信息 + 工具清单 + 版本历史一屏看完，接入地址与鉴权头由平台生成，不用手拼。*

#### 运维：实例、拓扑与生效校验

![网关实例](docs/screenshots/instances.png)

*网关实例：控制面 → 数据面 → 虚拟 `/mcp` 分组 的实时拓扑，链路按实例着色（在线实线 / 离线虚线）；下方是发布生效的三步校验（登记实例 → 回读 `serviceList` → 逐实例核对生效）与实例巡检——连续 3 次拉取失败才转 `OFFLINE` 并保留最后已知数据，避免一次抖动就误报。*

#### 导入：从 OpenAPI 批量生成工具

![接口导入](docs/screenshots/import-wizard.png)

*接口导入：配置来源（YApi / OpenAPI）→ 按分组勾选接口 → 生成草稿（工具名可逐条改）→ 选择目标服务与冲突策略后发布。*

#### 调试：调用链路当场跑通

![在线调试](docs/screenshots/debug-console.png)

*在线调试：左侧按真实 `inputSchema` 生成表单，以授权客户端身份调用 `tools/call`，右侧回显 JSON-RPC 报文与耗时，底部保留调试记录，全量落审计。*

#### 权限与审计：谁改的、为什么被拒

![租户与密钥](docs/screenshots/tenant-keys.png)

*租户与密钥：租户 / 分组两级速率限制，API Key 签发（明文仅返回一次）、分组授权、吊销即时生效。*

![审计日志](docs/screenshots/audit-log.png)

*审计日志：字段级前后差异、高危操作与失败尝试单独面板，可按操作人 / 目标 / 时间检索。*

> 截图替换：本地起前后端后按上表路由逐页截取，覆盖到 `docs/screenshots/` 同名文件即可。

**交互设计上几个刻意的取舍**

- **草稿与发布分离**：导入生成的是草稿，人工确认后才发布，避免批量导入污染线上。
- **前端预检**：`utils/template-lint.ts` 在提交前做模版语法预检，减少一次往返。
- **差异可视**：发布前用 `DiffViewer` 展示前后变更，防止误改。
- **角色双控**：路由 `meta.roles` + `v-perm` 指令双重校验，后端再做一遍接口鉴权。

---

## 快速开始

### 前置条件

| 组件 | 版本 | 必需 |
|---|---|---|
| JDK | 17+ | ✅ |
| Maven | 3.6+ | ✅ |
| Node.js | 18+（建议 20 LTS） | ✅ |
| pnpm | 9.x | ✅ |
| MySQL | 8.x | ✅ |
| Nacos | 3.x（建议 ≥ 3.1.0） | ✅ |
| YApi / OpenAPI 文档 | 任意 | 可选 |

### 1. 初始化数据库

```bash
cd xingshu-admin

mysql -u root -p < sql/schema.sql   # 建库 xingshu + 16 张表
mysql -u root -p < sql/data.sql     # 初始化角色 admin / developer / viewer
```

> 库名默认 **`xingshu`**，各 profile 已统一；如需换成其他库名，设置 `MYSQL_DATABASE` 环境变量即可（`application.yml` 与 `application-test.yml` 都读取该变量）。

### 2. 启动后端

仓库根即后端工程，直接在根目录执行：

```bash
cd xingshu-admin

export MYSQL_HOST=localhost
export MYSQL_USER=root
export MYSQL_PASSWORD=root
export AUTH_MODE=local
export JWT_SECRET=please-change-me-to-a-32-byte-min-secret
export NACOS_SERVER_ADDR=http://localhost:8848
export NACOS_USERNAME=nacos
export NACOS_PASSWORD=nacos
mvn spring-boot:run -Dspring-boot.run.profiles=test
```

启动后访问 `http://localhost:8081/api/v1/health` 确认。

### 3. 启动前端

```bash
cd xingshu-admin/ui

pnpm install
pnpm dev
```

打开 `http://localhost:5173`，使用引导管理员登录：

```
用户名：admin
密码：  admin123456
```

> **首次登录后请立即修改密码。** 使用默认密码启动时后端会在日志中打印告警。

### 4. 接入网关

在「系统管理 → 网关实例」中登记网关地址（如 `http://localhost:18080`）和该网关的内部令牌，并确保：

- 令牌与网关配置文件里的 `xingshu.mcp.gateway.internal-token`（`MCP_GATEWAY_INTERNAL_TOKEN`）**完全一致**；
- 令牌按实例保存：**不同网关可以配置不同的值**，因此一套管理后台能同时管理多套网关；令牌写入后只显示末 4 位，不会回显明文；
- 保存前可点「测试连接」，用当前令牌请求一次网关指标端点，立即发现地址或令牌错误；
- 网关可被管理端访问到 `/internal/gateway/**`；
- 该令牌同时用于「在线调试」的 MCP 通道（`X-Internal-Token` 直通网关鉴权）：调试不需要单独签发租户 API Key，也不会因分组未授权而 403；两者不一致时调试会提示「网关拒绝调试通道」。

### 5. 生产打包

```bash
# 后端（仓库根）
cd xingshu-admin
mvn clean package -DskipTests

# 前端
cd ui
pnpm build        # 产物在 ui/dist/，交由 Nginx 同源反代
```

### 6. Docker

后端 `Dockerfile` 在仓库根（构建上下文 = 仓库根），前端在 `ui/`（构建上下文 = `ui/`）。

**后端**

```bash
cd xingshu-admin

docker build -t xingshu/admin-service:1.0.0 .

docker run -d --name admin-service \
  -p 8081:8081 \
  -e MYSQL_HOST=192.168.1.10 \
  -e MYSQL_PASSWORD=secret \
  -e JWT_SECRET="$(openssl rand -base64 32)" \
  -e NACOS_SERVER_ADDR=http://192.168.1.10:8848 \
  xingshu/admin-service:1.0.0
```

**前端**（Nginx 托管 + `/api` 同源反代）

```bash
cd xingshu-admin/ui

docker build -t xingshu/admin-web:1.0.0 .

docker run -d --name admin-web \
  -p 8080:80 \
  -e NGINX_BACKEND_UPSTREAM=admin-service:8081 \
  xingshu/admin-web:1.0.0
```

部署在子路径时加构建参数：

```bash
docker build --build-arg VITE_BASE=/mcp-admin/ -t xingshu/admin-web:1.0.0 .
```

镜像约定：

| 项 | 后端 | 前端 |
|---|---|---|
| 基础镜像 | `maven:3.9-eclipse-temurin-17` / `eclipse-temurin:17-jre-jammy` | `node:20-alpine` / `nginx:1.27-alpine` |
| 端口 | `8081` | `80` |
| 用户 | `app`（UID 10001，非 root） | nginx 默认 |
| 健康检查 | `GET /api/v1/health` | `GET /` |

> 数据库需在容器外先初始化（`sql/schema.sql` + `sql/data.sql`），镜像不包含自动建库。

### 7. Docker Compose 一键栈

`docker-compose.yml` 会拉起 **MySQL + 后端 + 前端**，并自动执行 `sql/` 下的建表与初始化脚本：

```bash
cp .env.compose.example .env
docker compose up -d --build
```

启动后：

| 入口 | 地址 |
|---|---|
| 管理界面 | http://localhost:8000 |
| 后端 API | http://localhost:8081/api/v1/health |
| MySQL | localhost:3306（库名 `xingshu`） |

**本栈不内建 Nacos**——它是平台连接的外部基础设施。网络名为 `xingshu-net`，与网关仓库共用，因此默认按服务名访问：

```yaml
NACOS_SERVER_ADDR: http://nacos:8848
```

所以请**先启动网关仓库的栈**（它会创建 `xingshu-net` 与 `nacos` 服务）：

```bash
cd ../xingshu-gateway && docker compose up -d
```

Nacos 部署在别处时，改 `.env` 里的 `NACOS_SERVER_ADDR` 即可。

> 两个栈共用同一张网络：单独 `docker compose down` 本栈时，Docker 因网络仍被占用而拒绝删除，不影响网关栈运行；但若把网关栈也停掉，记得重新 `up` 一次以恢复网络与 Nacos。

**与 Nacos 相关的两项约定**

| 变量 | 说明 |
|---|---|
| `MCP_GATEWAY_INTERNAL_TOKEN` | 必须与网关 `.env` 里的同名变量完全一致，否则 `/internal/gateway/**` 全部返回 401 |
| `NACOS_AUTH_ENABLE` | 需与 Nacos 的鉴权开关一致。Nacos 关闭鉴权时这里也要设 `false`，否则后端仍会尝试带 Token 登录 |

Nacos 3 官方镜像的强制参数（`NACOS_AUTH_TOKEN` / `NACOS_AUTH_IDENTITY_KEY` / `NACOS_AUTH_IDENTITY_VALUE`）、端口分工（8848 / 9848 / 8080 / 9080）以及首次启动的管理员密码初始化步骤，见网关仓库（`xingshu-gateway`）的 README「Docker Compose 一键栈」章节。

---

## 配置

所有密钥通过环境变量注入，**禁止入库明文、禁止下发前端**。

### 认证

| 变量 | 说明 | 默认 |
|---|---|---|
| `AUTH_MODE` | `local` / `none` | `local` |
| `BOOTSTRAP_ADMIN_ENABLED` | 首次启动创建引导管理员 | `true` |
| `BOOTSTRAP_ADMIN_USERNAME` / `_PASSWORD` / `_EMAIL` / `_NAME` | 引导管理员信息 | `admin` / `admin123456` |
| `JWT_SECRET` | HS256 密钥，**≥32 字节强随机** | dev 占位值 |
| `ENV_TAG` | 顶栏环境徽章（`xingshu.app.env-tag`） | `TEST` |

### 外部依赖

| 变量 | 说明 | 默认 |
|---|---|---|
| `MYSQL_HOST` / `_PORT` / `_DATABASE` / `_USER` / `_PASSWORD` | MySQL | `localhost` / `3306` / `xingshu` / `root` / `root` |
| `NACOS_SERVER_ADDR` | Nacos 地址，**留空视为未配置** | `http://localhost:8848` |
| `NACOS_CONTEXT_PATH` | Nacos contextPath | `/nacos` |
| `NACOS_CONSOLE_API_URL` | 分离部署时的控制台地址 | 自动推导 |
| `NACOS_USERNAME` / `NACOS_PASSWORD` | Nacos 账号 | `nacos` / `nacos` |
| `NACOS_AUTH_ENABLED` | Nacos 未开鉴权时置 `false` | `true` |
| ~~`GATEWAY_INTERNAL_TOKEN`~~ | 已废弃：网关令牌改为按实例在「网关实例」页面登记 | — |
| `YAPI_AES_KEY` | 来源凭证与实例内部令牌的加密口令（内部派生 32 字节密钥） | dev 占位值 |
| `CORS_ALLOWED_ORIGINS` | 允许的前端来源 | `http://localhost:5173` |
| `DB_TYPE` | MyBatis-Plus `DbType` | `MYSQL` |
| `AI_ENABLED` | 是否启用 AI 辅助（工具名/参数描述/模版修复，配置即全开） | `false` |
| `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL` | 兼容 OpenAI 协议的地址、密钥、模型 | 空 |

> `NACOS_CONTEXT_PATH` 配置成 `/` 会导致登录与 Console API 全部 404。

### AI 辅助（可选）

导入接口时可以调用大模型把接口变成语义化工具名、给参数补描述、生成工具描述四段（做什么 / 何时用 / 返回什么 / 注意事项）、按校验错误修模版。**默认关闭**，关闭时页面上不出现任何 AI 入口，平台行为与未接入时一致。

```bash
export AI_ENABLED=true
export AI_BASE_URL=https://api.openai.com/v1   # 也可指向内网 / 本地模型
export AI_API_KEY=sk-xxx
export AI_MODEL=gpt-4o-mini
```

配置齐 `AI_BASE_URL` / `AI_API_KEY` / `AI_MODEL` 即全部能力（工具名、参数描述、工具描述、模版修复、语义查重）一起打开，没有场景级开关。

- 只支持兼容 OpenAI 协议的 `/chat/completions`，不绑定具体厂商；
- 单次调用 `AI_TIMEOUT_MS`（默认 20s）硬超时，超时/失败时保留原工具名与描述，只提示原因，不阻断导入；
- 发出去的内容只有接口路径、方法、标题与字段名/类型，**不含示例值与响应报文**；`AI_MASK_ENABLED=true` 时路径里的数字与 UUID 会替换成 `{id}`，模版修复时内网 host 换成 `{baseUrl}` 并在回包时还原；
- 模型输出一律过校验：工具名不合法直接丢弃，参数描述只接受入参中出现过的参数名，与已有名字冲突自动加 `_2` 后缀并标注，工具描述「做什么」为空即整条不采用、其余段落按 `100/200/200/200` 字截断，**修复后的模版必须重跑 `TemplateValidator` 才可见**，且不允许出现 `errorResponseTemplate`；
- 语义查重只回传输入里出现过的工具名（模型臆造的名字整条丢弃），配对去重后最多 20 条；单次最多比对 40 个草稿工具与 80 个已有工具，超出部分不比对并在结果里标注；
- AI 只产出建议，采纳与否由人决定，写库仍走原有保存链路；
- 每次建议落一行 `ai_suggestions`（场景、输入摘要、建议结果、采纳状态），命中「同输入且已采纳」的历史记录时直接复用，不重复调用模型；采纳率见仪表盘顶部「AI 建议」一行或 `GET /api/v1/ai/suggestions/stats`。

---

## 角色与权限

三个内置角色（`sql/data.sql` 初始化）：

| 角色 | 权限范围 |
|---|---|
| **admin** | 全部权限 + 用户/角色管理 + 网关实例管理 + 审计查询 |
| **developer** | 服务/工具 CRUD、发布、接口导入、在线调试 |
| **viewer** | 列表、详情、监控、审计查看 |

```mermaid
flowchart LR
    U["请求"] --> F["JwtAuthenticationFilter<br/>解析 HS256 token"]
    F --> B{"token 有效?"}
    B -->|否| E401["401"]
    B -->|是| C{"路径 + 方法<br/>匹配权限规则?"}
    C -->|否| E403["403"]
    C -->|是| S2["业务处理<br/>@Audited 记录审计"]
    S2 --> R["Result 包装返回"]
```

**两种认证模式共用同一套 JWT 会话与 RBAC**，切换模式不需要改业务代码：

- `local`：账号密码 + BCrypt，管理员开号，开箱即用；
- `none`：关闭认证，全部请求以匿名管理员执行 —— **仅限本地体验，禁止生产**。

新增认证方式：实现 `AuthProvider` 接口注册为 Bean，`AuthService` 按 `mode()` 路由。

**注意**：`POST /api/v1/auth/logout` 只把 token 加入**内存**黑名单，重启后端即清空；会话有效性最终以 JWT 过期时间为准。

---

## 数据模型

16 张表，按职责分组：

```mermaid
erDiagram
    users ||--o{ user_roles : "拥有"
    roles ||--o{ user_roles : "被分配"
    users {
        bigint id PK
        varchar email UK
        varchar username UK
        varchar password_hash
        varchar status
        datetime last_login_at
    }
    roles {
        bigint id PK
        varchar code UK
        varchar name
    }
    user_roles {
        bigint id PK
        bigint user_id FK
        bigint role_id FK
    }

    gateway_instances {
        bigint id PK
        varchar name
        varchar base_url UK
        varchar env_tag
        varchar status
    }
    service_bindings {
        bigint id PK
        varchar mcp_service_name UK
        varchar backend_service_ref
        varchar server_group
        varchar owner
    }
    tool_descriptions {
        bigint id PK
        varchar service_name UK
        varchar tool_name UK
        varchar audience
        varchar when_to_use
        varchar returns
        varchar cautions
        varchar source
    }
    api_doc_sources {
        bigint id PK
        varchar name
        varchar source_type
        varchar base_url
        varchar token_cipher
    }
    import_drafts {
        bigint id PK
        bigint source_id FK
        json draft_json
        varchar status
    }
    audit_logs {
        bigint id PK
        varchar operator_email
        varchar action
        varchar target_type
        varchar target_id
        json detail
        varchar result
        bigint cost_ms
    }

    api_doc_sources ||--o{ import_drafts : "产生"
    gateway_tenants ||--o{ gateway_api_keys : "持有"
    gateway_api_keys ||--o{ gateway_api_key_groups : "授权"

    gateway_consumer_stats {
        bigint id PK
        bigint instance_id
        varchar consumer_name
        bigint requests
        bigint failures
        datetime last_seen
    }
    gateway_consumer_daily {
        bigint id PK
        date stat_date
        bigint instance_id
        varchar consumer_name
        bigint requests
    }
    gateway_tenants {
        bigint id PK
        varchar name UK
        varchar status
    }
    gateway_api_keys {
        bigint id PK
        bigint tenant_id FK
        varchar key_prefix
        char key_hash UK
        int rpm
        varchar status
    }
    gateway_api_key_groups {
        bigint id PK
        bigint api_key_id FK
        varchar group_name
    }
    gateway_group_limits {
        bigint id PK
        varchar group_name UK
        int rpm
    }
    gateway_call_logs {
        bigint id PK
        datetime called_at
        varchar tool_name
        varchar server_group
        bigint tenant_id
        varchar key_prefix
        varchar result_code
        tinyint is_error
    }
```

| 分组 | 表 | 说明 |
|---|---|---|
| 权限 | `users` / `roles` / `user_roles` | 用户、角色、多对多关联；`username` 唯一，只存 BCrypt 哈希 |
| 运行态 | `gateway_instances` | 监控轮询与调试目标，`base_url` 唯一 |
| 消费端统计 | `gateway_consumer_stats` / `gateway_consumer_daily` | 跨网关重启的累计值（`reported_*` 作增量基线，管理端重启不重复累加）+ 按自然日趋势，保留 90 天 |
| 业务元数据 | `service_bindings` | 与 Nacos 按 `mcp_service_name` 关联，`server_group` 决定归属分组 |
| 工具描述 | `tool_descriptions` | 工具的结构化描述四段（做什么 / 何时用 / 返回什么 / 注意事项），保存时拼装成 `tools[].description` 下发 Nacos；`source` 标记来源（`manual` / `apidoc` / `ai`） |
| 导入 | `api_doc_sources` / `import_drafts` | 接口文档来源（YApi / OpenAPI，凭证 AES 加密）+ 草稿（`DRAFT` → `PUBLISHED`） |
| 调用方准入 | `gateway_tenants` / `gateway_api_keys` / `gateway_api_key_groups` / `gateway_group_limits` | 租户 → 密钥（只存 SHA-256 哈希 + 展示前缀）→ 分组授权（多对多）；分组限流总阀为可选覆盖，无记录时取该组密钥 `rpm` 之和 |
| 调用明细 | `gateway_call_logs` | 只落 `tools/call` 与被拦截请求，含拒绝原因、耗时、租户/密钥快照，保留 90 天 |
| 审计 | `audit_logs` | `@Audited` 切面写入，参数已脱敏 |
| AI 建议 | `ai_suggestions` | 一次建议一行（场景 / 输入摘要 / 结果 / 采纳状态），`input_digest` 命中已采纳记录即复用；只服务统计与回溯，不参与下发 |

补充说明：

- `gateway_api_key_groups.group_name`、`gateway_group_limits.group_name` 对应 `service_bindings.server_group`，靠应用层约定关联、**没有外键**，改分组名要两边同步。
- `tool_descriptions` 按 `(service_name, tool_name)` 关联 Nacos 侧工具实体，同样**没有外键**：工具实体的准绳仍是 Nacos，这张表只存平台侧的结构化描述。四段拼装后的文本是 `tools[].description` 的唯一口径，Nacos 结构与网关无需改动；四段全空时回退为原 `description`，旧调用方行为不变。
- `gateway_call_logs.instance_id` 是网关自报的实例标识（字符串），不是 `gateway_instances.id`；实例下线后历史明细仍保留。
- `gateway_api_keys` 轮换时旧行置 `ROTATING` 并记录 `rotated_at`，24h 宽限期内新旧密钥都可用；宽限期结束后由网关按过期处理（管理端不主动改回 `REVOKED`）。

**升级脚本**（针对旧版本建库的环境，全新部署可跳过）：

| 脚本 | 内容 |
|---|---|
| `upgrade-01-local-auth.sql` | `users` 增加 `username` / `password_hash`，启用 local 模式 |
| `upgrade-02-api-doc-sources.sql` | `yapi_projects` 增加 `source_type` / `spec_url` / `auth_header`，`project_id` 允许为空 |
| `upgrade-03-mcp-server-groups.sql` | `service_bindings` 增加 `server_group`，支持多虚拟 Server |
| `upgrade-04-consumer-stats.sql` | 新增 `gateway_consumer_stats`，消费端累计统计 |
| `upgrade-05-remove-sso-columns.sql` | 移除 SSO 相关列，改用本地账号 |
| `upgrade-06-auth-ratelimit.sql` | 租户 / API Key / 分组授权与限流 / 调用明细 |
| `upgrade-07-rename-api-doc-sources.sql` | `yapi_projects` → `api_doc_sources`，`import_drafts.yapi_project_id` → `source_id` |
| `upgrade-08-tool-descriptions.sql` | 新增 `tool_descriptions`，工具结构化描述四段 |
| `upgrade-09-instance-internal-token.sql` | `gateway_instances` 增加加密令牌与末四位提示，替代全局环境变量 |
| `upgrade-10-ai-suggestions.sql` | 新增 `ai_suggestions`，AI 建议留存与采纳率统计 |

---

## API 概览

统一响应包：

```json
{ "code": 0, "message": "success", "data": { } }
```

`code != 0` 即失败。错误码分段：

| 段 | 含义 |
|---|---|
| `1001~1008` | 认证 / 权限 |
| `2000~2020` | Nacos 交互（含 `2020` 注册中心未配置） |
| `3000~3010` | 接口文档来源（含 `3010` 文档源未配置） |
| `4000~4003` | 参数 / 模版 / 工具名 / 草稿状态校验 |
| `5000~5010` | 网关实例 / 调试会话 |
| `6000~6002` | AI 辅助（未启用 / 调用失败 / 超时） |
| `9999` | 系统兜底 |

| 模块 | 前缀 | 典型端点 |
|---|---|---|
| 认证 | `/api/v1` | `health`、`auth/config`、`auth/login`、`auth/me`、`auth/logout`、`auth/password` |
| 能力探测 | `/api/v1/capabilities` | 返回各 SPI 实现的 `{id, available, reason}` |
| MCP 服务 | `/api/v1/mcp-services` | CRUD、`{name}/publish`、`/online`、`/offline` |
| 工具 | `/api/v1/mcp-services/{name}/tools` | CRUD（含结构化描述 `descriptionParts`，四段拼装后写入 `tools[].description`）、`.../toggle` |
| 模版 | `/api/v1/templates` | `validate` |
| 接口导入 | `/api/v1/api-docs` | `sources`、`source-types`、`sources/{id}/cats`、`sources/{id}/interfaces`、`import/drafts` |
| 调试 | `/api/v1/debug` | `{instanceId}/tools`、`{instanceId}/call` |
| 监控 | `/api/v1/monitor` | `overview`、`services/{name}`、`instances` |
| 用户 | `/api/v1/users` | CRUD、重置密码、分配角色 |
| 审计 | `/api/v1/audit-logs` | 分页检索 |
| 实例 | `/api/v1/gateway-instances` | 读全员 / 写 admin |
| AI 辅助 | `/api/v1/ai` | `tool-names`、`param-descriptions`、`tool-description`、`template-repair`、`duplicate-check`、`suggestions/{id}/status`、`suggestions/stats`（只出建议，写库仍走原链路） |

`GET /api/v1/capabilities` 是前端的入口依据：`apiDoc` 恒可用，`registry` 与 `serviceList` 取决于 Nacos 是否配置成功，`ai` 额外返回 `scenes`（本次可用的场景列表）。

---

## 仓库结构

仓库根即后端工程，前端是同级 `ui/` 子目录：

```text
xingshu-admin/
├── pom.xml            # Spring Boot 后端（根即工程）
├── src/               # 后端源码
├── Dockerfile         # 后端镜像（上下文 = 仓库根）
├── ui/                # Vue 3 前端
├── sql/               # 建库建表与升级脚本
├── docs/              # 架构与需求文档
└── docker-compose.yml # MySQL + 后端 + 前端一键栈
```

| 路径 | 说明 |
|---|---|
| `pom.xml` + `src/` | Spring Boot 后端，封装 Nacos / 导入管线 / 调试代理 / 指标聚合，详见 [`docs/backend.md`](docs/backend.md) |
| [`ui/`](ui/README.md) | Vue 3 前端，管理界面与设计规范 |
| [`sql/`](sql) | 建库建表与升级脚本 |
| [`docs/`](docs) | 后端架构（`backend.md`）、需求文档（`prd/`） |

---

## 工程约定

| 约定 | 说明 |
|---|---|
| **统一响应** | 所有接口包 `Result`，前端在 `api/http.ts` 统一解包 |
| **密钥外置** | 仓库内不保存真实凭据；来源凭证 AES-256 加密入库 |
| **审计切面** | 写操作标注 `@Audited`，参数经 `SensitiveDataMasker` 脱敏 |
| **SPI 优先** | 业务层只依赖 `spi/` 接口，不直接引用实现类 |
| **降级可读** | 依赖未配置返回业务错误码，不抛底层连接异常 |
| **前端 token** | 全部 UI token 收敛在 `src/styles/tokens.css`，不改 Element Plus 源码 |

---

## 安全默认值

本项目采用 dev / prod 双 profile：

- **dev（默认）**：内置弱口令/弱密钥以便一键体验，启动时打印醒目安全告警；
- **prod**：`JWT_SECRET`、`YAPI_AES_KEY`、`MYSQL_PASSWORD`、`NACOS_PASSWORD`、`BOOTSTRAP_ADMIN_PASSWORD` 缺失或仍为默认值时**拒绝启动**；`AUTH_MODE=none` 与 CORS 通配 `*` 同样拒绝。网关内部令牌不参与启动校验，改为实例登记后由「测试连接」和轮询失败提示。

生产部署请先阅读 [SECURITY.md](SECURITY.md)，设置 `SPRING_PROFILES_ACTIVE=prod` 并注入真实密钥。

## 许可证

[Apache License 2.0](LICENSE)

第三方组件声明见 [NOTICE](NOTICE)。
