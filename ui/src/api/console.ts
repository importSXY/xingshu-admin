/**
 * 租户 / 密钥 / 分组限流 / 调用明细接口。
 *
 * 契约来源：后端 `tenant` 模块
 * （/api/v1/tenants、/api/v1/api-keys、/api/v1/group-limits、/api/v1/call-logs）。
 */
import { del, get, post, put } from './http'
import type {
  ApiKeyItem,
  CallDetail,
  CallQuery,
  CallRecord,
  CallStats,
  GroupInfo,
  IssueKeyPayload,
  IssuedKey,
  KeyGroupsPayload,
  PageResult,
  SlowCall,
  Tenant,
  TenantPayload,
  TenantStatus
} from '@/types'

function toParams(q: CallQuery): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  Object.entries(q).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== '' && v !== 'all') out[k] = v
  })
  return out
}

export const consoleApi = {
  /** 调用明细分页（PRD L-6） */
  calls: (q: CallQuery) => get<PageResult<CallRecord>>('/call-logs', toParams(q)),
  /** 单条明细 + 链路（按主键） */
  callDetail: (id: number) => get<CallDetail>(`/call-logs/${id}`),
  /** 慢调用 Top N（窗口按分钟，与页面时间范围一致） */
  slowCalls: (minutes = 1440, limit = 5) => get<SlowCall[]>('/call-logs/slow-calls', { minutes, limit }),
  /** 指标卡：总量 / 被拦截 / 429（窗口按分钟，与页面时间范围一致） */
  callStats: (minutes = 1440) => get<CallStats>('/call-logs/stats', { minutes }),

  tenants: () => get<Tenant[]>('/tenants'),
  createTenant: (payload: TenantPayload) => post<Tenant>('/tenants', payload),
  updateTenant: (id: number, payload: TenantPayload) => put<Tenant>(`/tenants/${id}`, payload),
  /** 启用/停用：停用后该租户全部密钥立即失效 */
  updateTenantStatus: (id: number, status: TenantStatus) =>
    put<Tenant>(`/tenants/${id}/status`, { status }),
  deleteTenant: (id: number) => del<void>(`/tenants/${id}`),

  /** 手动重试推送鉴权快照（写操作已自动推送，用于排障） */
  publishAuthz: () => post<{ published: boolean }>('/tenants/authz/publish'),

  /** 分组限额目录（含 Σ 密钥 rpm 与生效值） */
  groups: () => get<GroupInfo[]>('/group-limits'),
  /** rpm=null 表示恢复默认（Σ 密钥 rpm） */
  updateGroupLimit: (name: string, rpm: number | null) =>
    put<void>(`/group-limits/${encodeURIComponent(name)}`, { rpm }),

  apiKeys: (tenantId?: number) => get<ApiKeyItem[]>('/api-keys', tenantId ? { tenantId } : undefined),
  /** 签发：明文只在响应里返回一次，服务端只存 SHA-256 指纹 */
  issueKey: (payload: IssueKeyPayload) => post<IssuedKey>('/api-keys', payload),
  /** 覆盖式授权（空数组 = 全拒） */
  updateKeyGroups: (id: number, payload: KeyGroupsPayload) =>
    put<ApiKeyItem>(`/api-keys/${id}/groups`, payload),
  /** 轮换：旧 Key 进入 24h 宽限期，返回新明文 */
  rotateKey: (id: number) => post<IssuedKey>(`/api-keys/${id}/rotate`),
  /** 吊销：不可恢复，网关 ≤30s 生效 */
  revokeKey: (id: number) => del<void>(`/api-keys/${id}`)
}
