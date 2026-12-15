/** 系统管理 API（§8：GET /users · PUT /users/{id}/roles · GET /audit-logs · CRUD /gateway-instances） */
import { del, get, post, put } from './http'
import type {
  AuditLog,
  AuditQuery,
  GatewayInstance,
  IdentityProviderPayload,
  IdentityProviderView,
  InstanceProbeResult,
  PageResult,
  RoleCode,
  UserInfo
} from '@/types'

/** 单个外部依赖（SPI 实现）的可用性 */
export interface CapabilityItem {
  id: string
  available: boolean
  reason?: string
}

/** AI 能力：available 之外还要看 scenes（后端返回本次支持的全部场景），两者都满足才显示入口 */
export interface AiCapability extends CapabilityItem {
  /** 本次支持的场景：toolName / paramDesc / toolDesc / templateRepair / dedup；空数组表示全部关闭 */
  scenes?: string[]
}

/** 外部依赖能力探测结果：注册中心 / 服务清单存储 / API 文档源 / AI 辅助 */
export interface Capabilities {
  registry: CapabilityItem
  serviceList: CapabilityItem
  apiDoc: CapabilityItem
  ai?: AiCapability
}

export const systemApi = {
  /* ---- 用户（PageResult） ---- */
  users: (pageNo = 1, pageSize = 20) =>
    get<PageResult<UserInfo>>('/users', { pageNo, pageSize }),
  updateRole: (id: number, roles: string[]) => put<void>(`/users/${id}/roles`, { roles }),
  /** admin 启用 / 禁用用户 */
  updateUserStatus: (id: number, status: 'ACTIVE' | 'DISABLED') =>
    put<void>(`/users/${id}/status`, { status }),
  /** admin 新建本地账号（local 模式） */
  createUser: (p: { username: string; name?: string; email: string; password: string; roles?: string[] }) =>
    post<number>('/users', p),
  /** admin 重置本地账号密码 */
  resetPassword: (id: number, newPassword: string) => post<void>(`/users/${id}/password`, { newPassword }),

  /* ---- 外部依赖能力探测 ---- */
  capabilities: () => get<Capabilities>('/capabilities'),

  /* ---- 审计（参数 operator/targetType/targetId/from/to/pageNo/pageSize） ---- */
  auditLogs: (q: AuditQuery) => get<PageResult<AuditLog>>('/audit-logs', q as Record<string, unknown>),

  /* ---- 网关实例（CRUD /gateway-instances） ---- */
  instances: () => get<GatewayInstance[]>('/gateway-instances'),
  createInstance: (p: {
    name: string
    baseUrl: string
    envTag?: 'TEST' | 'PROD'
    status?: 'ENABLED' | 'DISABLED'
    /** 内部令牌明文：新增必填，与网关配置文件中的值一致 */
    internalToken: string
  }) => post<GatewayInstance>('/gateway-instances', p),
  /** 内部令牌留空表示沿用原值 */
  updateInstance: (
    id: number,
    p: Partial<{
      name: string
      baseUrl: string
      envTag?: 'TEST' | 'PROD'
      status?: 'ENABLED' | 'DISABLED'
      internalToken: string
    }>
  ) => put<void>(`/gateway-instances/${id}`, p),
  removeInstance: (id: number) => del<void>(`/gateway-instances/${id}`),
  /** 保存前探测：token 为空时后端取该实例已登记的令牌 */
  testInstance: (p: { baseUrl: string; internalToken?: string; id?: number }) =>
    post<InstanceProbeResult>('/gateway-instances/test-connection', p),

  /* ---- 外部身份源（SSO / LDAP，CRUD /system/identity-providers） ---- */
  identityProviders: () => get<IdentityProviderView[]>('/system/identity-providers'),
  createIdentityProvider: (p: IdentityProviderPayload) =>
    post<IdentityProviderView>('/system/identity-providers', p),
  /** 敏感凭据 secret 留空表示沿用原值 */
  updateIdentityProvider: (id: number, p: IdentityProviderPayload) =>
    put<IdentityProviderView>(`/system/identity-providers/${id}`, p),
  removeIdentityProvider: (id: number) => del<void>(`/system/identity-providers/${id}`),
  enableIdentityProvider: (id: number, enabled: boolean) =>
    post<IdentityProviderView>(`/system/identity-providers/${id}/enable`, { enabled })
}
