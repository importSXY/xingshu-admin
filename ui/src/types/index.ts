/**
 * 平台数据模型（对齐 03-管理后端设计.md §8 REST 契约 field-diff）
 * 字段命名以后端实际实现为准。
 */

/** 统一响应包 */
export interface ApiResponse<T = unknown> {
  code: number
  message: string
  data: T
}

/** 分页包（后端分页响应统一形态） */
export interface PageResult<T> {
  list: T[]
  total: number
  pageNo?: number
  pageSize?: number
}

/* ===================== 认证 / 用户 ===================== */

export type RoleCode = 'admin' | 'developer' | 'viewer'

export interface UserInfo {
  id: number
  email: string
  name: string
  role?: RoleCode
  roles?: RoleCode[]
  status?: string
  lastLoginAt?: string
  /** 是否设置了本地密码；SSO 自动建档用户为 false，不展示重置密码入口 */
  hasPassword?: boolean
}

export interface LoginResult {
  token: string
  user: UserInfo
  roles: RoleCode[]
  expiresIn?: number
}

/** 外部身份源登录入口（/auth/config 下发） */
export type IdentityProviderType = 'LDAP' | 'OIDC' | 'OAUTH2'

export interface ProviderOption {
  id: number
  code: string
  name: string
  type: IdentityProviderType
  /** password：账号密码表单选择该身份源；redirect：点击跳转 IdP 授权 */
  loginType: 'password' | 'redirect'
}

/** 管理端身份源配置视图（敏感凭据仅回显掩码） */
export interface IdentityProviderView {
  id: number
  code: string
  name: string
  type: IdentityProviderType
  enabled: boolean
  sortOrder: number
  config: Record<string, unknown>
  hasSecret: boolean
  secretHint: string
  createdBy?: string
  createdAt?: string
  updatedAt?: string
}

export interface IdentityProviderPayload {
  id?: number
  code: string
  name: string
  type: IdentityProviderType
  enabled?: boolean
  sortOrder?: number
  config: Record<string, unknown>
  /** 敏感凭据明文：编辑时留空表示不修改 */
  secret?: string
}

/* ===================== MCP 服务 / 工具 ===================== */

export type EndpointType = 'REF' | 'DIRECT'

/** Nacos 命名服务实例（管理台手工注册，持久实例） */
export interface NamingInstance {
  ip: string
  port: number
  weight?: number
}

/** 命名服务实例运行态（查询返回） */
export interface NamingInstanceStatus extends NamingInstance {
  healthy?: boolean
  enabled?: boolean
  ephemeral?: boolean
  clusterName?: string
}

export interface ServiceEndpoint {
  type: EndpointType
  /** REF：Nacos 命名服务 */
  namespaceId?: string
  groupName?: string
  serviceName?: string
  /** REF 可选：随服务一并注册到 Nacos 的后端实例（服务不存在时自动创建） */
  instances?: NamingInstance[]
  /** DIRECT：直连地址（仅调试） */
  address?: string
  port?: number
  /** 后端传输协议（控制台「传输协议」）：http/https，默认 http */
  transportProtocol?: string
  /** MCP 导出路径（remoteServerConfig.exportPath），默认 /mcp */
  exportPath?: string
}

/** Nacos 返回的端点声明（官方 McpEndpointSpec 结构：type + data） */
export interface ServiceEndpointSpec {
  type: EndpointType
  /** REF: namespaceId/groupName/serviceName/transportProtocol；DIRECT: address/port/transportProtocol */
  data?: Record<string, string>
}

export interface ServiceBinding {
  owner?: string
  /** 逗号分隔字符串 */
  tags?: string
  bizDesc?: string
  /** 网关虚拟 MCP Server 分组：default 端点 /mcp，其余 /mcp/{group} */
  serverGroup?: string
}

/** 客户端接入信息（GET /mcp-services/{name}/connection） */
export interface ServiceConnection {
  name: string
  group: string
  endpoint: string
  transport: string
  online: boolean
  toolPrefix: string
  tools: Array<{ name: string; exposedName: string; description?: string }>
  candidates: Array<{ instanceId: number; name: string; envTag?: string; url: string }>
  hint: string
}

/** 服务列表项（替换旧 McpServiceSummary） */
export interface ServiceListItem {
  name: string
  protocol: string
  version?: string
  toolCount: number
  description?: string
  /** 'online' = 已在网关清单；'registered' = 仅注册 */
  status: 'registered' | 'online'
  owner?: string
  /** 逗号分隔字符串 */
  tags?: string
  bizDesc?: string
  /** 所属虚拟 MCP Server 分组，空 = default */
  serverGroup?: string
  allVersions?: string[]
}

/** 旧别名，便于渐进迁移 */
export type McpServiceSummary = ServiceListItem

/** 版本明细（对应 Nacos allVersions 元素，序列化为 camelCase） */
export interface ServiceVersion {
  version: string
  releaseDate?: string
  isLatest?: boolean
}

/** 服务详情 */
export interface McpServiceDetail {
  id?: number
  name: string
  protocol: string
  frontProtocol?: string
  description?: string
  namespaceId?: string
  /** 兼容两种形态：版本号字符串，或 Nacos 版本对象 */
  versionDetail?: string | ServiceVersion
  endpointSpec?: ServiceEndpointSpec
  remoteServerConfig?: { exportPath?: string } | null
  toolSpec?: {
    tools: Array<{ name: string; description?: string; inputSchema?: JsonSchema }>
    toolsMeta: Record<string, { enabled?: boolean; templates?: ToolTemplates }>
  }
  allVersions?: string[]
  allVersionDetails?: ServiceVersion[]
  binding?: ServiceBinding
  status: 'registered' | 'online'
}

/** 创建/更新 payload（api 层做 tags 数组↔逗号串转换） */
export interface ServiceSavePayload {
  name: string
  protocol?: string
  frontProtocol?: string
  description?: string
  version?: string
  endpoint: ServiceEndpoint
  binding?: {
    owner?: string
    tags?: string
    bizDesc?: string
    serverGroup?: string
  }
  toolSpecification?: {
    tools: Array<{ name: string; description?: string; inputSchema?: JsonSchema }>
    toolsMeta: Record<string, { enabled?: boolean; templates?: ToolTemplates }>
  }
}

/** 上线/下线操作返回 */
export interface OnlineOfflineResult {
  serviceNames: string[]
  /** 清单已按预期包含/移除该服务的实例 */
  verified: string[]
  /** 清单尚未同步的实例（网关 30s 回读兜底会继续收敛） */
  pending: string[]
  /** 清单已生效、但工具尚未注册完成的实例（上线场景） */
  toolPending?: string[]
  /** 逐实例明细：serviceList = OK/PENDING/UNREACHABLE，tools = OK/PENDING/UNKNOWN */
  details?: Array<{ baseUrl: string; serviceList: string; tools: string; error?: string }>
  message: string
}

/** 批量导入校验结果（§8：透传 Nacos 官方 import/validate） */
export type ImportValidateResult = Record<string, unknown>

/** 批量导入执行结果（§8：透传 Nacos 官方 import/execute） */
export type ImportExecuteResult = Record<string, unknown>

/** 工具名/描述/入参 Schema（前端 UI 模型，与后端扁平模型在 api 层双向映射） */
export interface ToolDefinition {
  name: string
  description?: string
  inputSchema?: JsonSchema
  enabled?: boolean
  argsPosition?: Record<string, ArgPosition>
  templates?: ToolTemplates
  /** 结构化描述：非空时由后端拼装覆盖 description */
  descriptionParts?: ToolDescriptionParts
  /** 草稿态：未发布 */
  draft?: boolean
  /** 网关运行时注册名 {serviceName}_tools_{toolName} */
  runtimeName?: string
}

/**
 * 工具结构化描述片段。
 * 存结构而非成品文本，便于编辑态回显与后续 AI 优化；拼装规则在后端 ToolDescriptionService。
 */
export interface ToolDescriptionParts {
  /** 做什么（必填，短句） */
  audience?: string
  /** 何时用 */
  whenToUse?: string
  /** 返回什么 */
  returns?: string
  /** 前置条件 / 注意事项 */
  cautions?: string
  /** 来源：manual / apidoc / ai，仅后端回填（只读） */
  source?: string
}

/** 后端扁平工具模型（ToolUpsertRequest / 工具详情返回） */
export interface ToolFlatModel {
  name: string
  description?: string
  inputSchema?: JsonSchema
  enabled?: boolean
  requestTemplate?: RequestTemplate
  descriptionParts?: ToolDescriptionParts
}

export type ArgPosition = 'query' | 'path' | 'header' | 'cookie' | 'body'

export interface ToolTemplates {
  'json-go-template'?: {
    requestTemplate?: RequestTemplate
    argsPosition?: Record<string, ArgPosition>
    responseTemplate?: string
    errorResponseTemplate?: string
  }
}

export interface RequestTemplate {
  method: string
  url: string
  headers?: Array<{ key: string; value: string }>
  body?: string
  /** 互斥三选一 */
  argsToJsonBody?: boolean
  argsToUrlParam?: boolean
  argsToFormBody?: boolean
}

/* ---- JSON Schema（子集） ---- */

export type JsonSchemaType = 'string' | 'number' | 'integer' | 'boolean' | 'object' | 'array'

export interface JsonSchema {
  type: JsonSchemaType
  properties?: Record<string, JsonSchema>
  required?: string[]
  description?: string
  items?: JsonSchema
  example?: unknown
  enum?: unknown[]
  default?: unknown
  [key: string]: unknown
}

/** SchemaTableEditor 的行模型 */
export interface SchemaRow {
  name: string
  type: JsonSchemaType
  required: boolean
  description?: string
  example?: string
}

/* ---- 模版校验 ---- */

export interface LintIssue {
  section: ToolSectionKey
  field?: string
  message: string
  line?: number
  severity: 'error' | 'warning'
}

export type ToolSectionKey = 'basic' | 'schema' | 'request' | 'position' | 'response' | 'error'

/** 后端返回纯字符串数组，前端映射为 {message} 对象 */
export interface TemplateValidateResult {
  valid: boolean
  errors: Array<{ field?: string; message: string }>
  warnings: Array<{ field?: string; message: string }>
}

/* ===================== 接口导入 ===================== */

/** 接口来源类型：YApi 控制台 / OpenAPI（Swagger、Knife4j、springdoc、Apifox 导出等） */
export type ApiDocSourceType = 'YAPI' | 'OPENAPI'

export interface ApiDocSourceConfig {
  id: number
  name: string
  sourceType: ApiDocSourceType
  /** 服务地址：YApi 站点，或 OpenAPI 文档所在服务根地址 */
  baseUrl: string
  /** OpenAPI 文档地址（sourceType=OPENAPI） */
  specUrl?: string
  /** 鉴权头名称，如 Authorization / X-API-Key */
  authHeader?: string
  /** YApi 项目 ID（OpenAPI 为空） */
  projectId?: number | null
  /** AES 密文 */
  tokenCipher?: string
  /** UI 掩码展示 */
  tokenMask?: string
  createdBy?: string
  createdAt?: string
  updatedAt?: string
}

/** 新增/编辑来源配置的提交体 */
export interface ApiDocSourcePayload {
  name: string
  sourceType: ApiDocSourceType
  /** YApi 站点或服务根地址 */
  baseUrl?: string
  /** OpenAPI 文档地址 */
  specUrl?: string
  /** 鉴权头名称 */
  authHeader?: string
  /** 凭证明文：YApi token 或 OpenAPI 鉴权值；编辑时留空表示不修改 */
  credential?: string
}

export interface ApiDocCat {
  id: number
  name: string
  count?: number
  children?: ApiDocCat[]
}

export interface ApiDocInterface {
  id: number
  title: string
  method: string
  path: string
  catId?: number
  /** 映射后的建议工具名 */
  suggestedToolName?: string
  selected?: boolean
}

/** createDraft 返回 */
export interface CreateDraftResult {
  draftId: number
  toolCount: number
  warnings?: string[]
}

/** 草稿 */
export interface ImportDraft {
  id: number
  /** 接口文档来源 ID（api_doc_sources.id） */
  sourceId: number
  targetMcpService?: string
  status: 'DRAFT' | 'PUBLISHED'
  createdBy?: string
  createdAt?: string
  updatedAt?: string
  draft: {
    tools: DraftTool[]
    warnings?: string[]
  }
}

export interface DraftTool {
  sourceInterfaceId?: number
  sourceMethod?: string
  sourcePath?: string
  sourceTitle?: string
  name: string
  description?: string
  inputSchema?: JsonSchema
  requestTemplate?: RequestTemplate
  /** 结构化描述：导入时「做什么」预填接口标题，其余待人工补齐 */
  descriptionParts?: ToolDescriptionParts
  _unmapped?: Record<string, unknown>
}

/** publishDraft 请求 */
export interface PublishDraftRequest {
  targetMcpService: string
  overrideConflicts: boolean
  selectedToolNames?: string[]
}

/** publishDraft 响应 */
export interface ImportPublishResult {
  targetMcpService: string
  success: string[]
  overridden: string[]
  skipped: string[]
  /** 元素为 "工具名: 原因" 字符串 */
  failed: string[]
}

/* ===================== 在线调试 ===================== */

/** 网关实例配置（CRUD /gateway-instances） */
export interface GatewayInstance {
  id: number
  name: string
  baseUrl: string
  envTag?: 'TEST' | 'PROD'
  /** CRUD 状态：ENABLED / DISABLED */
  status?: 'ENABLED' | 'DISABLED'
  /** 是否已登记内部令牌（明文永不返回） */
  hasToken?: boolean
  /** 令牌指纹：明文末 4 位，仅用于辨识是否更换过 */
  internalTokenHint?: string
  createdAt?: string
  updatedAt?: string
}

/** 实例连通性探测结果（POST /gateway-instances/test-connection） */
export interface InstanceProbeResult {
  ok: boolean
  latencyMs: number
  message: string
}

/** 监控实例运行态（monitor/instances 返回） */
export interface InstanceMetrics {
  id: number
  name: string
  baseUrl: string
  envTag?: 'TEST' | 'PROD'
  /** 运行态：ONLINE / OFFLINE / DISABLED */
  status: 'ONLINE' | 'OFFLINE' | 'DISABLED'
  consecutiveFailures?: number
  lastSuccessTime?: string
  lastError?: string
  /** 实例已生效服务清单 */
  serviceList?: string[]
  /** 实例已注册工具总数 */
  toolCount?: number
  /** 实例自己的服务视图：每个服务暴露的工具与该实例单独的调用指标 */
  services?: Array<{
    service: string
    toolCount: number
    tools: string[]
    calls: number
    successRate: number
  }>
}

/** 消费端（MCP 客户端）活跃度（monitor/consumers 返回，多实例按调用方名合并） */
export interface ConsumerView {
  /** 展示名：鉴权通过时为密钥名（未命名密钥为展示前缀）；鉴权未启用时退回 X-MCP-Client / User-Agent 产品名 / 来源地址 */
  name: string
  /** MCP 端点请求数累计值（含 initialize / tools/list 等，不等于工具调用数；跨网关重启不清零） */
  requests: number
  failures: number
  /** 最近 5 分钟内有请求 */
  active: boolean
  firstSeen?: string
  lastSeen?: string
  userAgent?: string
  address?: string
  endpoints?: string[]
  instances?: string[]
  /** 近 7 天请求数（按天升序，含今天；服务端趋势表保留 90 天） */
  trend?: Array<{ date: string; requests: number }>
}

export interface MonitorConsumers {
  total: number
  active: number
  /** 本轮有消费端快照的实例数 */
  instances: number
  items: ConsumerView[]
  updatedAt?: string
}

export interface DebugTool {
  name: string
  /** 展示名（MCP 2025-06-18 起），缺省回退 name */
  title?: string
  description?: string
  inputSchema?: JsonSchema
  /** 结构化输出 schema */
  outputSchema?: JsonSchema
  /** 工具注解：readOnlyHint / destructiveHint / idempotentHint / openWorldHint */
  annotations?: Record<string, unknown>
}

export interface DebugCallResult {
  content?: Array<{ type: string; text?: string; [key: string]: unknown }>
  /** 结构化结果（与 outputSchema 对应） */
  structuredContent?: unknown
  isError: boolean
  latencyMs: number
}

export interface DebugHistoryItem {
  id: string
  toolName: string
  instanceId: number
  arguments: Record<string, unknown>
  isError: boolean
  latencyMs: number
  calledAt: string
}

/* ===================== 监控 ===================== */

export interface MonitorOverview {
  instances: {
    total: number
    online: number
    offline: number
    disabled: number
  }
  /** 集群已注册工具总数（在线实例 /internal/gateway/tools 并集） */
  totalTools: number
  /** 提供工具的服务数（按注册名 {service}_tools_{tool} 前缀去重） */
  serviceCount: number
  totalCalls: number
  successRate: number
  avgLatencyMs: number
  maxLatencyMs: number
  /** 近 1h 调用量：取调用明细（gateway_call_logs），与「调用日志」页 stats 同源同窗口 */
  hourCallCount: number
  /** 近 1h 失败（被拦截）次数：与 hourCallCount 同源，失败率用它才不会跨口径 */
  hourFailCount: number
  /** calls = 桶内原始调用次数（qps 是 round2(calls/300)，低流量会被抹成 0，判空态要用 calls） */
  qpsSeries: Array<{ time: string; qps: number; successRate: number; calls?: number }>
  topTools: Array<{
    toolName: string
    service: string
    total: number
    fail: number
    successRate: number
    avgLatencyMs: number
    maxLatencyMs: number
    lastError?: string
  }>
  topErrors: Array<{ service: string; failCount: number; lastError: string }>
  servicesHealth: { healthy: number; warning: number; unhealthy: number }
  services: Array<{
    service: string
    calls: number
    success: number
    fail: number
    successRate: number
    avgLatencyMs: number
    maxLatencyMs: number
  }>
  updatedAt?: string
}

/** 单服务指标 */
export interface ServiceMetrics {
  service: string
  toolCount: number
  total: number
  success: number
  fail: number
  successRate: number
  avgLatencyMs: number
  maxLatencyMs: number
  tools: Array<{
    toolName: string
    service: string
    total: number
    fail: number
    successRate: number
    avgLatencyMs: number
    maxLatencyMs: number
    lastError?: string
  }>
  instances: Array<{
    id: number
    baseUrl: string
    online: boolean
    toolRows?: unknown
  }>
  qpsSeries: Array<{ time: string; qps: number; successRate: number; calls?: number }>
}

/* ===================== 审计 ===================== */

export interface AuditLog {
  id: number
  operatorEmail: string
  action: string
  targetType: string
  targetId: string
  /** 后端按 targetType+targetId 解析的显示名（用户/实例/接口来源/草稿），未解析到时缺省 */
  targetName?: string
  /** JSON 字符串，展示前 JSON.parse */
  detail?: string
  result: 'SUCCESS' | 'FAIL'
  costMs?: number
  ip?: string
  createdAt: string
}

export interface AuditQuery {
  operator?: string
  targetType?: string
  targetId?: string
  from?: string
  to?: string
  pageNo?: number
  pageSize?: number
}

/* ===================== 调用日志 ===================== */

/** 结构化字段级变更（审计详情里的前后快照，后端可选返回） */
export interface FieldDiff {
  field: string
  before?: string
  after?: string
}

/** 拒绝原因（PRD §8.2）：无 KEY / 指纹不匹配 / 过期 / 吊销 / 租户停用 / 无分组权限 / 超限 */
export type RejectReason =
  | ''
  | 'NO_KEY'
  | 'INVALID_KEY'
  | 'EXPIRED'
  | 'REVOKED'
  | 'TENANT_DISABLED'
  | 'NO_GROUP_PERM'
  | 'RATE_LIMIT_KEY'
  | 'RATE_LIMIT_GROUP'
  | 'AUTHZ_NOT_READY'

/** 单次 MCP 调用（列表行，对应后端 CallLogView） */
export interface CallRecord {
  id: number
  requestId: string
  calledAt: string
  /** 上报实例（host:port） */
  instanceId: string
  /** JSON-RPC 方法（tools/call 等） */
  method: string
  toolName: string
  service: string
  serverGroup: string
  tenantId?: number | null
  tenantName?: string | null
  apiKeyId?: number | null
  /** 展示前缀（明文不可回显） */
  keyPrefix: string
  clientName: string
  remoteAddr: string
  userAgent: string
  /** HTTP 状态码：200 / 401 / 403 / 429 / 500 */
  resultCode: string
  error: boolean
  /** 被拦截时的原因，正常调用为空串 */
  rejectReason: RejectReason | string
  latencyMs: number
  responseBytes: number
}

/** 调用链路节点（edge → auth → gateway → service） */
export interface CallChainNode {
  name: string
  detail: string
  costMs: number
  failed?: boolean
}

/** 单次调用详情：明细 + 链路（网关不落报文） */
export interface CallDetail {
  log: CallRecord
  chain: CallChainNode[]
}

/** 慢调用排行（平均 / 最大耗时 + 调用数） */
export interface SlowCall {
  toolName: string
  serverGroup: string
  calls: number
  avgMs: number
  maxMs: number
}

/** 指标卡：窗口内总量 / 被拦截 / 429 */
export interface CallStats {
  total: number
  blocked: number
  throttled: number
}

export interface CallQuery {
  tenantId?: number
  serverGroup?: string
  toolName?: string
  keyPrefix?: string
  requestId?: string
  clientName?: string
  /** all | success | error | 429 */
  result?: string
  from?: string
  to?: string
  pageNo?: number
  pageSize?: number
}

/* ===================== 租户 / 密钥 / 限流 ===================== */

export type TenantStatus = 'ENABLED' | 'DISABLED'

export interface Tenant {
  id: number
  name: string
  status: TenantStatus
  note?: string | null
  /** 该租户下未吊销的密钥数 */
  keyCount: number
  createdAt: string
}

export interface TenantPayload {
  name: string
  note?: string
}

export interface TenantStatusPayload {
  status: TenantStatus
}

/** 分组目录：服务清单 + 密钥授权聚合 */
export interface GroupInfo {
  name: string
  endpoint?: string
  serviceCount: number
  /** 已授权（未吊销）的密钥数 */
  activeKeys: number
  /** Σ 已授权密钥 rpm */
  keysRpm: number
  /** 生效总阀：覆盖值优先，否则 Σ 密钥 rpm */
  effectiveRpm: number
  /** 是否被显式覆盖 */
  overridden: boolean
}

/** 密钥状态：ACTIVE 可正常使用；ROTATING 处于 24h 轮换宽限期 */
export type ApiKeyStatus = 'ACTIVE' | 'ROTATING' | 'REVOKED' | 'EXPIRED'

export interface ApiKeyItem {
  id: number
  tenantId: number
  tenantName: string
  name: string
  /** 展示前缀（明文不可回显） */
  prefix: string
  rpm: number
  expiresAt?: string | null
  status: ApiKeyStatus
  lastUsedAt?: string | null
  note?: string | null
  createdAt: string
  groups: string[]
}

/** 签发/轮换结果：明文只在此刻返回一次 */
export interface IssuedKey {
  id: number
  tenantId: number
  tenantName: string
  name: string
  plaintext: string
  prefix: string
  rpm: number
  expiresAt?: string | null
  groups: string[]
}

export interface IssueKeyPayload {
  name: string
  tenantId: number
  groups: string[]
  /** 默认 600 */
  rpm?: number
  /** null 表示永久有效 */
  expiresInDays?: number | null
  note?: string
}

/** 覆盖式授权：空数组表示全拒（临时冻结） */
export interface KeyGroupsPayload {
  groups: string[]
}
