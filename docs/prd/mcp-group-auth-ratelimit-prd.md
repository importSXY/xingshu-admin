# MCP 服务分组鉴权与限流 PRD

| 项 | 内容 |
| --- | --- |
| 文档版本 | v1.0 |
| 状态 | 待评审 |
| 日期 | 2026-12-07 |
| 涉及仓库 | `xingshu-gateway`（网关）、`xingshu-admin`（管理端 + 前端） |
| 关联代码 | `DynamicMcpServerManager`、`ConsumerTrackingFilter`、`InstrumentedToolCallback`、`ServiceListPublisher`、`DynamicServiceListRefresher`、`TenantKeys.vue`、`CallLog.vue` |

---

## 1. 背景与问题

### 1.1 现状

- 网关对外暴露 `/mcp`（default 组）与 `/mcp/{group}`（分组），**没有任何调用方鉴权**，任何能访问端口的客户端都能调用全部工具。
- `ConsumerTrackingFilter` 读取的 `X-MCP-Client` 是**客户端自报**标识，可任意伪造，只用于客流统计，不能作为鉴权依据。
- 管理端 `系统管理 → 租户与密钥`（`/system/tenant`）是**原型页**：后端无租户表、密钥表，无 `/tenants`、`/api-keys` 接口，前端请求失败后回退 `src/mocks/console.ts` 的示例数据；页面上的 `quota`、`monthlyCalls`、`members`、`scopes` 均无真实来源。
- 调用日志页同为原型，后端无 `/call-logs` 接口。
- 分组清单下发通道已成熟：管理端发布 Nacos 配置 `mcp-gateway-service-list.json`（group `mcp-gateway`），网关 `DynamicServiceListRefresher` 监听 + 30s 兜底回读。

### 1.2 问题

1. 网关处于无鉴权状态，MCP 工具可能触达内部业务数据，必须先有调用方身份。
2. 仅有身份不够，还要控制**谁能访问哪个分组**（如财务分组只对财务中心开放）。
3. 缺少密钥生命周期管理（签发、吊销、过期），密钥只能靠口头传递。
4. 缺少调用方维度限流，单个客户端异常重试会打挂整个分组。
5. 调用记录为空，出问题无法按租户/密钥定位是谁调的。

### 1.3 本期目标

租户 → 密钥 → 分组授权 → 网关校验 → 限流 → 调用明细，这条链路真实闭环，管理端页面全部接真数据。

---

## 2. 术语

| 术语 | 含义 |
| --- | --- |
| 租户（Tenant） | 调用方的归属主体（团队/系统），只做归属与启停，**不绑定分组** |
| 密钥（API Key） | 调用凭证，可授权到多个分组；明文只展示一次，服务端只存 SHA-256 |
| 分组（Group） | 虚拟 MCP Server 分组，对应端点 `/mcp`（default）或 `/mcp/{group}` |
| 授权（Grant） | 密钥与分组的多对多绑定 |
| rpm | 每分钟请求上限，本期唯一限流维度 |
| 调用明细 | 每次工具调用（`tools/call`）与被拦截请求落库一行，供调用日志页查询 |

---

## 3. 已确认决策（评审基线）

| # | 决策项 | 结论 |
| --- | --- | --- |
| D1 | 租户/密钥来源 | 复用管理端 `system/tenant` 页面模型，**后端建表落库**，网关鉴权真实生效 |
| D2 | 凭据传递与校验位置 | `Authorization: Bearer <key>`，网关**本地校验**（密钥 SHA-256 指纹随授权配置下发） |
| D3 | 授权粒度 | **密钥直接绑分组（多对多）**；租户只是归属维度 |
| D4 | 限流范围 | 只做 **rpm 限流**；月度配额不做，页面展示一并移除 |
| D5 | 限流维度 | **密钥 + 分组**（每把密钥一个窗口 + 每个分组一个总阀） |
| D6 | KeyScope | **删除** `scopes` 字段与页面展示 |
| D7 | 拦截响应 | `401` 未带/无效/过期/吊销，`403` 无该分组权限，`429` 超 rpm（带 `Retry-After`） |
| D8 | 部署形态 | **多实例 + Redis** 共享限流窗口，阈值不随实例数放大 |
| D9 | 生效时效 | **≤ 30s**（Nacos 推送 + 30s 兜底回读） |
| D10 | 调用明细 | 新建明细表，工具调用**不采样、全量落库**（成功、失败、被拦截），批量异步写入，保留 90 天 |
| D11 | 匿名访问 | **不保留**，上线即全量强制鉴权 |
| D12 | 明细采集范围 | 只落 **`tools/call` + 被拦截请求**；`initialize`/`tools/list`/`ping` 不落明细，但**仍计入 rpm 限流** |

---

## 4. 范围

### 4.1 本期包含

1. 租户 CRUD（启用/停用）。
2. 密钥签发、吊销、轮换、到期；密钥-分组授权编辑。
3. 授权配置发布到 Nacos，网关监听热更新。
4. 网关 `Bearer` 鉴权过滤器（401/403）。
5. 网关 Redis 限流（密钥 + 分组，429）。
6. 调用明细采集、批量上报、落库与 90 天清理。
7. 管理端页面真实化：租户与密钥页、调用日志页。
8. 审计：租户/密钥/授权变更写入现有 `audit_logs`。
9. 客户端接入说明（Claude Desktop / Cursor / 自研客户端如何配 header）。

### 4.2 本期不包含

- 月度配额拦截、日配额巡检、配额告警（`quota`、`monthlyCalls` 字段删除）。
- KeyScope 权限位（`tools:call`、`read:only` 等）。
- 工具级鉴权（只到分组）。
- 租户成员管理（`members` 字段删除）。
- 网关 OAuth2 / OIDC 接入（仅静态 API Key）。
- 分组级 QPS/并发限流（只做 rpm）。
- 密钥 IP 白名单。
- 独立限流事件表（429 在调用明细里可查）。

---

## 5. 角色与场景

| 角色 | 场景 |
| --- | --- |
| 平台管理员 | 建租户 → 签发密钥 → 勾选授权分组 → 交付；密钥泄露后吊销重签 |
| 业务方（密钥持有者） | 把密钥配置到 MCP 客户端（`Authorization: Bearer xxx`），调用被授权的分组端点 |
| 运维 | 按租户/密钥前缀/分组/状态码排查调用；观察 429 判断是否调大 rpm |

---

## 6. 功能需求

### 6.1 租户管理（FR-TENANT）

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| T-1 | 租户列表 | 展示：租户名、状态、密钥数、备注、创建时间；支持按名称筛选 |
| T-2 | 新建租户 | 名称唯一（≤128 字符）、备注 ≤512 字符；创建人取当前登录用户 |
| T-3 | 编辑租户 | 可改名（重名校验）、改备注 |
| T-4 | 停用/启用 | `DISABLED` 后该租户下**所有密钥立即失效**（401，`TENANT_DISABLED`），≤30s 生效 |
| T-5 | 删除租户 | 仅无密钥时允许；有密钥时提示先吊销 |

> 租户**不再**有 `serverGroup`、`rpm`、`quota`、`monthlyCalls`、`members` 字段。

### 6.2 密钥管理（FR-KEY）

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| K-1 | 签发 | 输入：名称、所属租户、授权分组（≥1）、rpm（默认 600）、有效期天数（默认 90，可设永久）、备注 |
| K-2 | 明文只展示一次 | 响应返回 `plaintext`，前端弹窗展示 + 复制；关闭后不可再取 |
| K-3 | 格式 | `xs_live_` + 40 位 base62 随机，总长 48；展示前缀为前 16 位（如 `xs_live_9f3c8a21`） |
| K-4 | 存储 | 只存 `SHA-256(plaintext)` 十六进制 + 前缀；**禁止明文入库、入日志、下发前端**（沿用 SECURITY.md） |
| K-5 | 列表 | 名称、所属租户、前缀、授权分组（标签）、rpm、最近使用、到期、状态（活跃/已吊销/已过期） |
| K-6 | 吊销 | 二次确认；`REVOKED`，≤30s 生效，不可恢复 |
| K-7 | 轮换 | 旧密钥置 `ROTATING`（24h 宽限期内仍可用），新密钥明文展示一次 |
| K-8 | 到期 | `expires_at < now` 视为过期，网关拒绝（401，`EXPIRED`）；管理端状态由查询时计算，无需定时改库 |
| K-9 | 最近使用 | 明细落库后按密钥前缀回写 `last_used_at`（异步，分钟级精度） |

### 6.3 授权管理（FR-GRANT）

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| G-1 | 授权编辑 | 在密钥上多选/取消分组；候选来自 `service_bindings.server_group` 的现有取值 ∪ 清单已存在分组 |
| G-2 | 校验 | 授权分组必须存在（拒绝幽灵分组）；允许 0 个分组（等于全拒，用于临时冻结） |
| G-3 | 变更即发布 | 保存后立即重新发布授权配置；页面提示「秒级生效，最长 30s」 |

### 6.4 网关鉴权（FR-AUTH）

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| A-1 | 拦截范围 | 仅 `/mcp` 路径族；`OPTIONS` 预检与 `/internal/**` 不受影响 |
| A-2 | 凭据解析 | `Authorization: Bearer <token>`，大小写不敏感、容忍多余空格 |
| A-3 | 校验顺序 | ① 有 token → ② 前缀索引命中 → ③ SHA-256 比对 → ④ 未吊销/宽限 → ⑤ 未过期 → ⑥ 租户未停用 → ⑦ 已授权该分组 → ⑧ 限流 |
| A-4 | 分组判定 | `/mcp` → `default`，`/mcp/{group}` → `{group}`；**必须复用 `DynamicMcpServerManager` 的端点索引**，不另写正则 |
| A-5 | 失败响应 | 见 §8.2；同时写调用明细（`result_code` + `reject_reason`） |
| A-6 | 上下文透传 | 通过后把 `tenantId / tenantName / keyId / keyPrefix / group` 写入 exchange attributes，供统计、明细使用 |
| A-7 | 回滚开关 | `xingshu.mcp.gateway.authz.enabled=false` 时退回现状（只告警不拦截），便于排障 |
| A-8 | 常量时间比较 | 哈希比对用 `MessageDigest.isEqual`，避免计时攻击 |

### 6.5 限流（FR-RATE）

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| R-1 | 维度 | 两级：`key:{keyId}` 的 rpm 与 `group:{group}` 总阀；**先 key 后 group**，任一超限即 429 |
| R-2 | 分组总阀阈值 | 默认 = 该分组已授权密钥 rpm 之和；可由「分组限额」显式覆盖（见 §7.1 `gateway_group_limits`） |
| R-3 | 算法 | Redis 固定分钟窗口：`INCR` + `EXPIRE 120s`，key 形如 `mcp:rl:{scope}:{id}:{epochMinute}`。误差仅窗口边界抖动，可接受 |
| R-4 | 计数范围 | 所有进入 `/mcp` 的 JSON-RPC 请求（含 `initialize`、`tools/list`）；不含 `OPTIONS` 与 `GET` SSE 建连 |
| R-5 | 超限响应 | `429` + `Retry-After: <到下一分钟秒数>` + JSON-RPC error（`RATE_LIMIT_KEY` / `RATE_LIMIT_GROUP`） |
| R-6 | Redis 降级 | Redis 不可用时**放行**（fail-open）+ WARN + 指标计数：鉴权是安全边界，限流是保护边界，不应因缓存抖动导致全站拒绝 |
| R-7 | 多实例一致性 | 所有实例共用同一 Redis 与同一 key 命名空间，阈值不随实例数放大 |

### 6.6 调用明细（FR-LOG）

| 编号 | 需求 | 说明 |
| --- | --- | --- |
| L-1 | 采集范围 | 仅 **`tools/call`（成功与失败）** + **所有被拦截请求**（401/403/429/503）；`initialize`、`tools/list`、`ping` 不落明细；`GET /mcp`（SSE 建连）不落明细 |
| L-2 | 字段 | 见 §7.1 `gateway_call_logs`；必含租户、密钥前缀、分组、工具名、结果码、拒绝原因、耗时 |
| L-3 | 采集判定 | 先按请求体 `method` 判定：非 `tools/call` 且未被拦截 → 直接跳过，连请求体都不缓存；`tools/call` 再读 `params.name` 取工具名（缓存上限 64 KB，解析失败置空，不阻断请求） |
| L-4 | 上报方式 | 内存队列（8192）+ 单线程批量（500 条或 1s，先到先发）→ `POST {admin.base-url}/internal/gateway/call-logs`，头 `X-Internal-Token` |
| L-5 | 失败策略 | 上报失败重试 1 次（100ms 退避），仍失败则丢弃并累加 `dropped`（通过 `/internal/gateway/consumers` 暴露），**不阻塞业务请求** |
| L-6 | 查询 | 分页：时间范围、分组、工具名、租户、密钥前缀、客户端、requestId、结果类型；默认时间倒序 |
| L-7 | 详情 | 按 `request_id` 返回单条 + 链路节点（edge → auth → gateway → service，auth 展示鉴权结果与拒绝原因） |
| L-8 | 保留 | 每日 03:30 清理 90 天前数据（沿用 `monitor` 下现有定时清理风格） |
| L-9 | 慢调用排行 | `/call-logs/slow` 先实现「平均耗时 + 最大耗时 + 次数 Top N」；P95 需额外聚合，列入后续优化 |

### 6.7 管理端页面改造（FR-UI）

**A. 租户与密钥页（`/system/tenant`）**

- 指标卡：租户数、活跃密钥数、近 24h 被拦截次数、近 24h 429 次数。
- 租户表：租户 / 状态 / 密钥数 / 备注 / 操作（编辑、停用、删除）。
- 密钥表：名称 / 所属租户 / 前缀 / 授权分组 / rpm / 最近使用 / 到期 / 状态 / 操作（授权、轮换、吊销）。
- 授权编辑：抽屉内多选分组 + 保存，保存后提示生效时效。
- 签发卡：名称、租户、授权分组（多选，≥1）、rpm、有效期天数。
- **移除**：配额占用进度条、`quota`、`monthlyCalls`、`members`、`scopes`、限流事件（`QuotaEvent`）。
- 不再回退 demo 数据；接口失败直接报错，避免「看着有数据其实是假的」。

**B. 调用日志页（`/calls`）**

- 接真实接口；筛选：时间范围、分组、工具名、租户、密钥前缀、客户端、结果、requestId。
- 列表列：时间、分组、方法/工具、租户、密钥前缀、客户端、结果码、耗时。
- 详情抽屉：JSON-RPC 请求摘要 + 链路节点 + 拒绝原因（如「密钥未授权 finance 分组」）。
- **移除** demo 回退。

**C. 分组限额（可选入口）**

- 表格：分组名 / 已授权密钥数 / 各密钥 rpm 之和 / 生效总阀 / 是否覆盖。
- 支持编辑覆盖值；留空则使用 Σ 密钥 rpm。

---

## 7. 数据模型

### 7.1 新增表（管理端库，MySQL 8，`utf8mb4_general_ci`）

```sql
-- 租户：仅归属与启停
CREATE TABLE IF NOT EXISTS `gateway_tenants` (
    `id`         BIGINT       NOT NULL AUTO_INCREMENT,
    `name`       VARCHAR(128) NOT NULL COMMENT '租户名',
    `note`       VARCHAR(512) NOT NULL DEFAULT '',
    `status`     VARCHAR(16)  NOT NULL DEFAULT 'ENABLED' COMMENT 'ENABLED/DISABLED',
    `created_by` VARCHAR(128) NOT NULL DEFAULT '',
    `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_tenant_name` (`name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='调用方租户';

-- 密钥：只存哈希与前缀
CREATE TABLE IF NOT EXISTS `gateway_api_keys` (
    `id`           BIGINT       NOT NULL AUTO_INCREMENT,
    `tenant_id`    BIGINT       NOT NULL COMMENT '所属租户',
    `name`         VARCHAR(128) NOT NULL COMMENT '密钥名称',
    `key_prefix`   VARCHAR(24)  NOT NULL COMMENT '展示前缀（明文前 16 位）',
    `key_hash`     CHAR(64)     NOT NULL COMMENT 'SHA-256(明文) 十六进制',
    `rpm`          INT          NOT NULL DEFAULT 600 COMMENT '本密钥每分钟上限',
    `expires_at`   DATETIME     DEFAULT NULL COMMENT '到期时间，NULL=永久',
    `status`       VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ROTATING/REVOKED',
    `last_used_at` DATETIME     DEFAULT NULL,
    `note`         VARCHAR(512) NOT NULL DEFAULT '',
    `created_by`   VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_key_hash` (`key_hash`),
    KEY `idx_key_tenant` (`tenant_id`),
    KEY `idx_key_prefix` (`key_prefix`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='调用方 API 密钥';

-- 密钥 <-> 分组（多对多）
CREATE TABLE IF NOT EXISTS `gateway_api_key_groups` (
    `id`         BIGINT      NOT NULL AUTO_INCREMENT,
    `api_key_id` BIGINT      NOT NULL,
    `group_name` VARCHAR(64) NOT NULL COMMENT '虚拟 MCP Server 分组名',
    `created_at` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_key_group` (`api_key_id`, `group_name`),
    KEY `idx_key_group_name` (`group_name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='密钥分组授权';

-- 分组限流总阀（可选覆盖；无记录则取 Σ 密钥 rpm）
CREATE TABLE IF NOT EXISTS `gateway_group_limits` (
    `id`           BIGINT      NOT NULL AUTO_INCREMENT,
    `group_name`   VARCHAR(64) NOT NULL,
    `rpm`          INT         NOT NULL COMMENT '分组每分钟总上限',
    `updated_by`   VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`   DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_group_limit` (`group_name`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='分组限流总阀';

-- 调用明细
CREATE TABLE IF NOT EXISTS `gateway_call_logs` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT,
    `request_id`    VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '网关生成或客户端透传的 X-Request-Id',
    `called_at`     DATETIME(3)  NOT NULL COMMENT '请求进入网关时间',
    `instance_id`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '网关实例标识（host:port 或 SERVER_ID）',
    `method`        VARCHAR(32)  NOT NULL DEFAULT '' COMMENT 'initialize/tools/list/tools/call/ping 等',
    `tool_name`     VARCHAR(191) NOT NULL DEFAULT '' COMMENT 'tools/call 的工具名',
    `service`       VARCHAR(128) NOT NULL DEFAULT '' COMMENT '上游服务名（若能解析）',
    `server_group`  VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '命中的虚拟 Server 分组',
    `tenant_id`     BIGINT       DEFAULT NULL,
    `tenant_name`   VARCHAR(128) NOT NULL DEFAULT '',
    `api_key_id`    BIGINT       DEFAULT NULL,
    `key_prefix`    VARCHAR(24)  NOT NULL DEFAULT '',
    `client_name`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '沿用 X-MCP-Client / UA 产品名',
    `remote_addr`   VARCHAR(64)  NOT NULL DEFAULT '',
    `user_agent`    VARCHAR(256) NOT NULL DEFAULT '',
    `result_code`   VARCHAR(16)  NOT NULL DEFAULT '' COMMENT '200/401/403/429/500 等',
    `is_error`      TINYINT(1)   NOT NULL DEFAULT 0,
    `reject_reason` VARCHAR(32)  NOT NULL DEFAULT '' COMMENT 'NO_KEY/INVALID_KEY/EXPIRED/REVOKED/TENANT_DISABLED/NO_GROUP_PERM/RATE_LIMIT_KEY/RATE_LIMIT_GROUP',
    `latency_ms`    INT          NOT NULL DEFAULT 0,
    `response_bytes` INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_call_time` (`called_at`),
    KEY `idx_call_group_time` (`server_group`, `called_at`),
    KEY `idx_call_key_time` (`key_prefix`, `called_at`),
    KEY `idx_call_tool_time` (`tool_name`, `called_at`),
    KEY `idx_call_result_time` (`result_code`, `called_at`),
    KEY `idx_call_request` (`request_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT ='MCP 调用明细';
```

### 7.2 容量与清理

- 只落 `tools/call` 与被拦截请求，`initialize`/`tools/list` 不占容量：按页面示例量级（工具调用百万/月）估算，单月约 100 万行以内，单行 < 1 KB，90 天约 1000 万行、约 8～10 GB。单表 + 时间索引足够；若增长超出预期，再按 `called_at` 月分区。
- 每日 03:30 执行 `DELETE FROM gateway_call_logs WHERE called_at < NOW() - INTERVAL 90 DAY`，单批 5000 行循环删除，避免长事务锁表。
- `last_used_at` 回写：管理端接收上报时按 `key_prefix` 批量更新（合并同一批内的同键，最多每 key 每分钟一次）。

---

## 8. 接口设计

### 8.1 管理端 REST（前缀沿用 `/api/v1`，角色 `admin`）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/tenants` | 租户列表（含 `keyCount`、`status`） |
| POST | `/tenants` | 新建：`{name, note}` |
| PUT | `/tenants/{id}` | 编辑：`{name, note}` |
| PUT | `/tenants/{id}/status` | 启用/停用：`{status: ENABLED\|DISABLED}` |
| DELETE | `/tenants/{id}` | 删除（无密钥时） |
| GET | `/api-keys` | 密钥列表（含 `tenantName`、`groups[]`、`status`、`expiresAt`） |
| POST | `/api-keys` | 签发：`{name, tenantId, groups[], rpm, expiresInDays\|null, note}` → 返回 `plaintext`（仅此一次） |
| PUT | `/api-keys/{id}/groups` | 覆盖式授权：`{groups: []}` |
| POST | `/api-keys/{id}/rotate` | 轮换 → 返回新 `plaintext` |
| DELETE | `/api-keys/{id}` | 吊销 |
| GET | `/group-limits` | 分组限额列表（含 Σ 密钥 rpm 与生效值） |
| PUT | `/group-limits/{group}` | 覆盖分组总阀：`{rpm}`；`rpm=null` 表示恢复默认 |
| GET | `/call-logs` | 分页查询，参数见 `CallQuery`（`serverGroup/toolName/tenantName/keyPrefix/clientName/result/requestId/from/to/pageNo/pageSize`） |
| GET | `/call-logs/{requestId}` | 单条详情 + 链路 |
| GET | `/call-logs/slow` | 慢调用 Top N |

> 变更类接口（签发/吊销/轮换/授权/停用/限额）全部 `@Audited`，写入现有 `audit_logs`。
> 任何变更成功后调用 `AuthzPublisher.publish()`：重新生成全量授权快照并发布 Nacos。

### 8.2 拦截响应契约（网关）

统一 body 为 JSON-RPC 2.0 error（HTTP 状态码与 body 同时表达）：

```json
{
  "jsonrpc": "2.0",
  "id": null,
  "error": {
    "code": -32001,
    "message": "missing or invalid credential: NO_KEY",
    "data": { "reason": "NO_KEY", "group": "finance" }
  }
}
```

| HTTP | 触发 | reason | 附加头 |
| --- | --- | --- | --- |
| 401 | 未带 `Authorization` / 非 Bearer / 前缀未命中 / 哈希不匹配 | `NO_KEY` / `INVALID_KEY` | `WWW-Authenticate: Bearer realm="mcp-gateway"` |
| 401 | 密钥已吊销 / 已过期 / 租户停用 | `REVOKED` / `EXPIRED` / `TENANT_DISABLED` | 同上 |
| 403 | 密钥有效但未授权该分组 | `NO_GROUP_PERM` | 无 |
| 429 | 超密钥或分组 rpm | `RATE_LIMIT_KEY` / `RATE_LIMIT_GROUP` | `Retry-After: <秒>` |
| 503 | 授权配置尚未加载完成（启动窗口） | `AUTHZ_NOT_READY` | —— |

约定：

- `Content-Type: application/json; charset=utf-8`。
- **不返回** `resource_metadata` / OAuth 发现链接，避免 MCP 客户端自动进入 OAuth 流程（见 §13 风险 R2）。
- 所有拦截响应均产生一条调用明细（`result_code` = 401/403/429，`reject_reason` 见上表）。

### 8.3 网关 → 管理端 明细上报（新增内部接口）

```
POST /internal/gateway/call-logs
X-Internal-Token: <与现有内部令牌一致>
Content-Type: application/json

{"instanceId":"gw-1:18080","logs":[ { ...CallLog } ]}
```

- 管理端侧需放行 `/internal/**`（不走 JWT 过滤器，改用 `X-Internal-Token` 比对；可与网关侧 `InternalTokenFilter` 同一套逻辑镜像实现）。
- 单批 ≤ 500 条，单条 ≤ 8 KB，超出直接丢弃并计数。
- 管理端返回 200 即认为成功；4xx 视为不可重试（丢弃），5xx 重试 1 次。
- 批量幂等：`request_id` 不做唯一约束（同一 requestId 可能有多条，如重试），查询按 `id` 排序。

---

## 9. 授权配置下发契约（Nacos）

### 9.1 发布

- dataId：`mcp-gateway-authz.json`，group：`mcp-gateway`（与清单同 group，便于统一命名空间与权限控制）。
- 发布方：管理端 `AuthzPublisher`（新增，风格对齐 `ServiceListPublisher`：本地锁串行、全量发布、失败抛 `BizException`）。
- 内容为**全量快照**，不做增量；每次签发/吊销/轮换/授权/停用/限额变更都重发。

```json
{
  "version": 1765000000000,
  "generatedAt": "2026-12-07T10:00:00Z",
  "keys": [
    {
      "id": 12,
      "prefix": "xs_live_9f3c8a21",
      "hash": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
      "tenantId": 3,
      "tenantName": "财务中心",
      "rpm": 800,
      "expiresAt": 1798761600000,
      "rotatingUntil": null,
      "groups": ["finance", "default"]
    }
  ],
  "groups": [
    { "name": "finance", "rpm": 2000 },
    { "name": "default", "rpm": 6000 }
  ]
}
```

字段说明：

- `hash`：SHA-256 十六进制（小写）；网关只做前缀定位 + 哈希比对。
- `expiresAt` / `rotatingUntil`：epoch millis，`null` 表示无限制。
- `groups[].rpm`：分组总阀生效值（管理端已把「覆盖值 or Σ 密钥 rpm」算好再下发，网关不再计算）。
- `keys[]` 只包含可用的密钥（`ACTIVE` 或宽限期内的 `ROTATING`），已吊销/已过期/租户停用的**不下发**，从源头减少网关数据量。
- 快照体积估算：1000 把密钥 ≈ 250 KB，Nacos 单配置上限 100 KB（默认）→ 需在运维文档注明调大 `nacos.config.content.maxsize` 或改为按分组拆分；本期按 1000 把以内设计。

### 9.2 网关侧消费

- 新增 `AuthzRefresher`（结构对齐 `DynamicServiceListRefresher`）：
  - 启动时 `addListener` + `getConfig`，失败按 10s 重试；
  - 30s 兜底回读，内容未变化（`version` 相同）则跳过；
  - 解析失败 → 保留旧快照 + 标记 `lastError`，**不切换到空快照**（避免误拦截全网）。
- 内存结构：
  - `Map<String /*prefix*/, List<KeyRule>>` 前缀索引（同一前缀极小概率冲突，命中列表逐个比对）；
  - `Map<String /*group*/, Integer /*rpm*/>` 分组总阀。
- 未加载完成（启动窗口）：`authz.enabled=true` 且无快照 → 返回 503 `AUTHZ_NOT_READY`；文档要求「先发清单、再发授权、最后切开关」。
- 热更新原子性：构建新不可变快照后一次性替换 `volatile` 引用，请求线程无锁读取。

---

## 10. 网关实现设计

### 10.1 新增组件（`com.xingshu.mcp.gateway.authz` / `ratelimit` / `calllog`）

| 组件 | 职责 |
| --- | --- |
| `AuthzProperties` | `xingshu.mcp.gateway.authz.*` 配置绑定 |
| `AuthzRefresher` | 监听 Nacos `mcp-gateway-authz.json`，构建不可变快照，30s 兜底回读 |
| `AuthzSnapshot` | 不可变快照：前缀索引 + 分组总阀 + `version` |
| `McpAuthnFilter` | WebFilter：解析 Bearer、校验、分组判定、写上下文、拦截 401/403 |
| `RateLimitProperties` / `RateLimiter` | Redis 固定窗口计数，key 维度 + 分组维度 |
| `CallLogCollector` | 采集事件 → 有界队列 → 批量 POST 管理端 |
| `CallLogClient` | RestClient 封装（连接 1s / 读 3s，复用连接池） |

### 10.2 过滤器顺序

```
CORS(内置) → McpAuthnFilter(@Order(HIGHEST_PRECEDENCE + 10))
           → ConsumerTrackingFilter(+20) → InternalTokenFilter → RouterFunction(分组传输层)
```

- 鉴权在统计**之前**：被拦截请求由 `McpAuthnFilter` 自己写明细，不会污染现有客流统计（`ConsumerRegistry` 仍只统计放行流量）。
- `/internal/**` 不匹配 `/mcp` 前缀，两者互不影响。
- `GET /mcp` 的 SSE 建连同样校验（不落明细，但鉴权/限流照常）。

### 10.3 鉴权过滤器主流程（伪代码）

```java
if (!pathIsMcpFamily(path) || OPTIONS.equals(method)) return chain.filter(exchange);
String token = parseBearer(exchange.getRequest().getHeaders().getFirst(AUTHORIZATION));
if (token == null) return reject(exchange, 401, "NO_KEY");

String group = serverManager.groupOfPath(path);           // 复用端点索引，未命中 → 404 交由路由兜底
AuthzSnapshot snap = refresher.snapshot();                 // volatile 读
if (snap == null) return reject(exchange, 503, "AUTHZ_NOT_READY");

KeyRule key = snap.lookup(token);                          // 前缀定位 + MessageDigest.isEqual(hash)
if (key == null) return reject(exchange, 401, "INVALID_KEY");
if (!key.available(now)) return reject(exchange, 401, key.rejectReason()); // REVOKED/EXPIRED
if (key.tenantDisabled()) return reject(exchange, 401, "TENANT_DISABLED");
if (!key.groups().contains(group)) return reject(exchange, 403, "NO_GROUP_PERM");

RateLimitDecision d = rateLimiter.tryAcquire(key.id(), key.rpm(), group, snap.groupRpm(group));
if (!d.allowed()) return reject(exchange, 429, d.reason(), retryAfterSeconds());

exchange.getAttributes().put(AUTHZ_CTX, new AuthzContext(key, group, requestId()));
return chain.filter(exchange);   // 由 CallLogCollector 在 beforeCommit 时补结果码
```

要点：

- `reject(...)` 在返回前**同步投递一条明细**（`tenantId/tenantName/keyPrefix/group/reject_reason` 已知），不依赖响应钩子。
- 放行请求的明细在 `beforeCommit` 钩子里生成（可拿到最终状态码、耗时），与 `ConsumerTrackingFilter` 的钩子同风格，但因需读取请求体，缓存逻辑放在本过滤器。
- 拒绝时若 `reject_reason` 属于「密钥类」错误，日志只打印前缀后 4 位（如 `****8a21`），**不打印明文**。

### 10.4 限流实现

Redis 固定分钟窗口（Lettuce + `ReactiveStringRedisTemplate`，单脚本原子执行）：

```lua
-- KEYS[1] = mcp:rl:key:{keyId}:{minute}   KEYS[2] = mcp:rl:group:{group}:{minute}
-- ARGV[1] = keyRpm  ARGV[2] = groupRpm
local kc = redis.call('INCR', KEYS[1])
if kc == 1 then redis.call('EXPIRE', KEYS[1], 120) end
if kc > tonumber(ARGV[1]) then return {0, 1} end        -- 1 = key 超限
local gc = redis.call('INCR', KEYS[2])
if gc == 1 then redis.call('EXPIRE', KEYS[2], 120) end
if gc > tonumber(ARGV[2]) then return {0, 2} end        -- 2 = 分组超限
return {1, 0}
```

- `minute = epochSecond / 60`；`Retry-After = 60 - (epochSecond % 60)`。
- 分组 `rpm` 缺失或 ≤ 0 → 该维度不限（只按密钥）。
- Redis 异常：捕获后 `return allow`（fail-open），`GatewayMetricsRegistry` 累加 `ratelimit_degraded` 计数，5 分钟最多告警一次。
- 性能：每请求 1 次 Redis 往返（Lua 内含 2～4 次命令），内网 RTT < 1ms 时总开销 < 3ms。

### 10.5 明细采集与上报

```java
record CallLogEvent(String requestId, Instant at, String method, String toolName,
                    String service, String group, Long tenantId, String tenantName,
                    Long keyId, String keyPrefix, String client, String remoteAddr,
                    String userAgent, String resultCode, boolean error,
                    String rejectReason, int latencyMs, int responseBytes) {}
```

- 采集点：`McpAuthnFilter`。拒绝类在返回前同步投递；放行类在 `beforeCommit` 投递，且**只有方法为 `tools/call` 才投递**，`initialize`/`tools/list`/`ping` 直接跳过（不缓存请求体、不占队列）。
- 请求体解析：为判定方法，仅对 `POST /mcp` 且 `Content-Length <= 64KB` 时用 `ServerHttpRequestDecorator` 缓存后读取 `method`；确认是 `tools/call` 才继续读 `params.name`，其余方法立即跳过。读取完成后**重新放出同一份 buffer**，不影响下游传输层。`Content-Length` 缺失或超限 → 不解析、不落明细（限流计数不受影响）。
- 队列：`ArrayBlockingQueue<CallLogEvent>(8192)`；满则丢弃并计数（不阻塞）。
- 发送线程：单线程，`take` 批量累积到 500 条或 1s 超时即发；`instanceId` 取 `xingshu.mcp.gateway.instance-id`（默认 `hostname:port`）。
- 关闭钩子：`@PreDestroy` 时尝试 flush 剩余队列（最多 3s）。

### 10.6 对现有代码的改动点

| 文件 | 改动 |
| --- | --- |
| `DynamicMcpServerManager` | 新增 `groupOfPath(String path)`：复用 `endpointIndex` 反查分组；未命中返回 `null`（不抛异常） |
| `ConsumerTrackingFilter` | 无须改动；如需在统计里带上租户，可读取 `AUTHZ_CTX` 附加属性（可选） |
| `application.yml` | 新增 `authz`、`rate-limit`、`call-log` 三段配置（见 §11） |
| `pom.xml` | 新增 `spring-boot-starter-data-redis`（Lettuce） |
| `GatewayInternalController` | `/consumers` 增加 `droppedCallLogs`、`ratelimitDegraded` 两个计数，便于运维观察 |
| 前端 `TenantKeys.vue` / `CallLog.vue` | 按 §6.7 改造，删除 demo 回退 |
| 前端 `types/index.ts` | 删除 `Tenant.serverGroup/quota/monthlyCalls/members`、`ApiKeyItem.scopes`、`QuotaEvent`；新增 `groups[]`、`rpm` |
| `console.ts` | 补齐租户/密钥/授权/限额/调用日志接口 |
| `sql/schema.sql` + 新增 `sql/upgrade-05-authz.sql` | 建表脚本，与现有 upgrade 序列一致 |

---

## 11. 配置项

### 11.1 网关（`application.yml`）

```yaml
xingshu:
  mcp:
    gateway:
      instance-id: ${MCP_GATEWAY_INSTANCE_ID:}   # 空则 hostname:port
      authz:
        enabled: ${MCP_GATEWAY_AUTHZ_ENABLED:true}
        data-id: mcp-gateway-authz.json
        group: mcp-gateway
        refresh-interval-seconds: 30
      rate-limit:
        enabled: ${MCP_GATEWAY_RATE_LIMIT_ENABLED:true}
        redis:
          host: ${MCP_GATEWAY_REDIS_HOST:127.0.0.1}
          port: ${MCP_GATEWAY_REDIS_PORT:6379}
          password: ${MCP_GATEWAY_REDIS_PASSWORD:}
          database: ${MCP_GATEWAY_REDIS_DB:0}
          timeout: 1s
        key-namespace: mcp:rl
      call-log:
        enabled: ${MCP_GATEWAY_CALL_LOG_ENABLED:true}
        admin-base-url: ${MCP_ADMIN_BASE_URL:}     # 空则不上报，仅打 WARN
        batch-size: 500
        flush-interval-ms: 1000
        queue-capacity: 8192
        max-body-bytes: 65536
```

- `admin-base-url` 为空时：`call-log.enabled` 视为 false 并 WARN 一次，不影响鉴权与限流。
- prod profile 中若 `authz.enabled=true` 但 `admin-base-url` 为空，启动时打印一次醒目 WARN（不阻断启动）。

### 11.2 管理端（`application.yml`）

```yaml
xingshu:
  nacos:
    authz:
      data-id: mcp-gateway-authz.json
      group: mcp-gateway
```

---

## 12. 非功能需求

| 维度 | 要求 |
| --- | --- |
| 性能 | 鉴权本地校验 p99 < 1ms；含 Redis 限流端到端新增 p99 < 5ms；明细解析与上报不得在请求线程上做网络 IO |
| 可用性 | 授权快照缺失时快速失败 503 而非放行；Redis 不可用时限流放行但鉴权不放行；明细上报失败不影响业务 |
| 一致性 | 授权变更 ≤30s 全实例收敛；限流计数全局一致（Redis 单命名空间） |
| 安全 | 明文密钥不落库、不落日志、不回显；哈希比对常量时间；Nacos 需开启鉴权 + 独立命名空间；管理端接口仅 admin 角色 |
| 可观测 | `droppedCallLogs`、`ratelimitDegraded`、`authzVersion`、`authzLastError` 通过 `/internal/gateway/consumers` 暴露 |
| 兼容性 | 旧客户端不带密钥将被 401 拒绝（预期行为）；接入方式见 §17 |

---

## 13. 风险与缓解

| # | 风险 | 缓解 |
| --- | --- | --- |
| R1 | 1000+ 密钥时快照超过 Nacos 100 KB 上限 | 本期约定 ≤1000 把；超限时按分组拆分为多个 dataId，网关聚合加载（列入后续） |
| R2 | MCP 客户端收到 401 后尝试 OAuth 发现流程，报错信息晦涩 | 不返回 `resource_metadata`；在接入文档中明确「需配置静态 Bearer，网关不提供 OAuth」 |
| R3 | 网关内存持有**全部密钥哈希**，Nacos 配置泄露 = 可离线爆破 | 密钥 40 位 base62 随机（≈238 bit），爆破不可行；Nacos 开启鉴权；哈希不含盐但无需盐（高熵） |
| R4 | 明细表体量增长 | 90 天清理 + 时间索引；超预期改月分区 |
| R5 | 请求体缓存影响大 body 请求 | 64 KB 上限 + 仅 `POST /mcp` + 读完即重放，SSE 响应侧不受影响 |
| R6 | Redis 抖动导致 429 误判或降级 | 限流 fail-open + 告警；鉴权不依赖 Redis |
| R7 | 授权误配置导致业务中断 | 发布前校验分组存在；授权清空即全拒，提供「恢复上一版」——保存旧快照最近 5 版供回滚 |
| R8 | 客户端不支持自定义 header | 不支持，属明确约束；在内网文档说明可用的客户端清单 |

---

## 14. 验收标准

| # | 场景 | 期望 |
| --- | --- | --- |
| V1 | 不带 `Authorization` 调 `/mcp` | 401 + `reason=NO_KEY` + `WWW-Authenticate` |
| V2 | 带随机字符串 | 401 + `reason=INVALID_KEY` |
| V3 | 密钥已吊销 | 401 + `reason=REVOKED`，且 ≤30s 生效 |
| V4 | 密钥已过期 | 401 + `reason=EXPIRED` |
| V5 | 租户已停用 | 401 + `reason=TENANT_DISABLED`（该租户所有密钥） |
| V6 | 密钥未授权 `finance` 分组 | 403 + `reason=NO_GROUP_PERM`；同密钥访问已授权分组正常 |
| V7 | 密钥 rpm=10，1 分钟内发 100 次 | 10 次成功、90 次 429，`Retry-After` 合理 |
| V8 | 分组总阀 20，两把 rpm=15 的密钥各发 15 次 | 总成功 20 次，超出的 429 `reason=RATE_LIMIT_GROUP` |
| V9 | 两个网关实例 + 同一 Redis，阈值 10 | 总成功 10 次（不翻倍） |
| V10 | 停掉 Redis 后调用 | 放行（fail-open），日志有 WARN，`ratelimitDegraded` 增长 |
| V11 | 授权变更后 | ≤30s 内新授权生效、取消的授权失效 |
| V12 | 调用一次工具 | 30s 内调用日志页可查，租户/前缀/工具/耗时正确 |
| V13 | 被 401 拒绝的请求 | 明细中存在该条记录，`reject_reason` 正确 |
| V14 | 90 天前数据 | 清理任务执行后被删除 |
| V15 | 签发密钥 | 明文仅返回一次；DB 中只有哈希与前缀；日志中搜不到明文 |
| V16 | 审计 | 签发/吊销/轮换/授权/停用均出现在审计日志页 |
| V17 | 页面 | 租户与密钥页、调用日志页无 demo 数据回退；配额/成员/scopes 相关 UI 已删除 |
| V18 | 压测 | 500 并发持续 5 分钟，鉴权 p99 < 1ms（不含 Redis）、错误率 0、无内存泄漏 |
| V19 | 连续调用 `initialize` / `tools/list` 超阈值 | 不产生明细；但计入 rpm，超过阈值后返回 429 |
| V20 | 被拦截请求 | 明细中存在，`reject_reason` 正确，且不因未解析出 `method` 而丢失 |

---

## 15. 里程碑

| 阶段 | 内容 | 产出 |
| --- | --- | --- |
| M1 | 数据模型 + 管理端租户/密钥/授权 CRUD + 审计 + `AuthzPublisher` | 接口可用，Nacos 能读到快照 |
| M2 | 网关 `AuthzRefresher` + `McpAuthnFilter`（401/403） | 鉴权真实生效，可回滚开关 |
| M3 | Redis 限流（密钥 + 分组，429，多实例） | 限流生效，降级可观测 |
| M4 | 明细采集/上报 + 管理端落库 + 调用日志页 + 清理任务 | 调用可追溯 |
| M5 | 前端页面改造收尾 + 联调 + 压测 + 接入文档 | 可上线 |

依赖顺序：M1 → M2 → M3 → M4，M5 与 M4 并行。

---

## 16. 开放问题（已给默认值，可在评审时否决）

| # | 问题 | 默认取值 |
| --- | --- | --- |
| O1 | 分组总阀默认值是否接受「Σ 已授权密钥 rpm」 | 接受，可覆盖 |
| O2 | 是否保留 `X-MCP-Client` | 保留，仅作明细里的客户端标识，不参与鉴权 |
| O3 | 密钥是否区分 test/prod 前缀（如 `xs_test_`） | 不区分，统一 `xs_live_` |
| O4 | 轮换宽限期 24h 是否合适 | 24h，可配置 |
| O5 | 慢调用排行 P95 是否本期必须 | 本期用平均/最大耗时近似，P95 后续 |
| O6 | 是否提供「密钥自助查看用量」页面 | 本期不做，仅管理员可见 |

> 原「明细是否覆盖 `initialize` / `tools/list`」已定为**不覆盖**（见 D12），不再列为开放项。

---

## 17. 客户端接入说明（上线交付物）

- Claude Desktop / Cursor 等支持自定义 header 的 MCP 客户端，在 `mcpServers` 配置中加：

```json
{
  "mcpServers": {
    "finance": {
      "url": "https://gateway.example.com/mcp/finance",
      "headers": { "Authorization": "Bearer xs_live_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx" }
    }
  }
}
```

- 不支持自定义 header 的客户端**无法接入**，需改用本网关提供的统一接入层（后续评估）。
- 上线切换建议：先给所有存量调用方签发密钥并完成配置，再打开 `authz.enabled`；回滚只需置 `false`（网关立即恢复无鉴权）。
