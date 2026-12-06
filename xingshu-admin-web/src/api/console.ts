/**
 * 观测 / 租户接口（对应 design-demos/system 05 调用日志、07 租户与密钥）
 *
 * 后端契约待补：当前 xingshu-admin-service 没有调用明细落库与租户/密钥表，
 * 这些接口按设计稿先约定 REST 形态，前端在 404/网络失败时回退到 mocks/console.ts。
 * 约定：请求一律 silent，避免接口未上线时每次进页面都弹全局错误。
 */
import { del, get, post, type RequestOptions } from './http'
import type {
  ApiKeyItem,
  CallDetail,
  CallQuery,
  CallRecord,
  IssueKeyPayload,
  IssuedKey,
  PageResult,
  QuotaEvent,
  SlowCall,
  Tenant
} from '@/types'

const SILENT: RequestOptions = { silent: true }

function toParams(q: CallQuery): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  Object.entries(q).forEach(([k, v]) => {
    if (v !== undefined && v !== '' && v !== 'all') out[k] = v
  })
  return out
}

export const consoleApi = {
  /** 调用记录分页（筛选 + 分页） */
  calls: (q: CallQuery) => get<PageResult<CallRecord>>('/call-logs', toParams(q), SILENT),
  /** 单次调用回放：链路 + JSON-RPC 原文 */
  callDetail: (requestId: string) =>
    get<CallDetail>(`/call-logs/${encodeURIComponent(requestId)}`, undefined, SILENT),
  /** 慢调用 P95 排行 */
  slowCalls: () => get<SlowCall[]>('/call-logs/slow', undefined, SILENT),

  tenants: () => get<Tenant[]>('/tenants', undefined, SILENT),
  apiKeys: () => get<ApiKeyItem[]>('/api-keys', undefined, SILENT),
  quotaEvents: () => get<QuotaEvent[]>('/tenants/quota-events', undefined, SILENT),

  /** 签发：明文只在响应里返回一次，服务端只存 SHA-256 指纹 */
  issueKey: (payload: IssueKeyPayload) => post<IssuedKey>('/api-keys', payload),
  /** 吊销：5s 内网关全实例生效 */
  revokeKey: (id: number) => del<void>(`/api-keys/${id}`)
}
