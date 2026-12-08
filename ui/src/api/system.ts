/** 系统管理 API（§8：GET /users · PUT /users/{id}/roles · GET /audit-logs · CRUD /gateway-instances） */
import { del, get, post, put } from './http'
import type { AuditLog, AuditQuery, GatewayInstance, PageResult, RoleCode, UserInfo } from '@/types'

/** 单个外部依赖（SPI 实现）的可用性 */
export interface CapabilityItem {
  id: string
  available: boolean
  reason?: string
}

/** 外部依赖能力探测结果：注册中心 / 服务清单存储 / API 文档源 */
export interface Capabilities {
  registry: CapabilityItem
  serviceList: CapabilityItem
  apiDoc: CapabilityItem
}

export const systemApi = {
  /* ---- 用户（PageResult） ---- */
  users: (pageNo = 1, pageSize = 20) =>
    get<PageResult<UserInfo>>('/users', { pageNo, pageSize }),
  updateRole: (id: number, roles: string[]) => put<void>(`/users/${id}/roles`, { roles }),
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
  createInstance: (p: { name: string; baseUrl: string; envTag?: 'TEST' | 'PROD'; status?: 'ENABLED' | 'DISABLED' }) =>
    post<GatewayInstance>('/gateway-instances', p),
  updateInstance: (id: number, p: Partial<{ name: string; baseUrl: string; envTag?: 'TEST' | 'PROD'; status?: 'ENABLED' | 'DISABLED' }>) =>
    put<void>(`/gateway-instances/${id}`, p),
  removeInstance: (id: number) => del<void>(`/gateway-instances/${id}`)
}
