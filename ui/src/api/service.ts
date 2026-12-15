/** 服务 API（§8：GET/POST/PUT/DELETE /mcp-services、publish、online/offline） */
import { del, get, post, put, type RequestOptions } from './http'
import type {
  ImportExecuteResult,
  ImportValidateResult,
  McpServiceDetail,
  NamingInstance,
  NamingInstanceStatus,
  OnlineOfflineResult,
  PageResult,
  ServiceConnection,
  ServiceListItem
} from '@/types'

export interface ServiceListQuery {
  pageNo?: number
  pageSize?: number
  search?: string
  /** 传 'blur' 表示模糊搜索 */
  searchType?: string
}

/** 前端表单模型 → 后端 payload（tags 数组↔逗号串转换在 api 层做） */
export interface ServiceFormModel {
  name: string
  description?: string
  protocol?: string
  frontProtocol?: string
  version?: string
  endpoint: {
    type: 'REF' | 'DIRECT'
    namespaceId?: string
    groupName?: string
    serviceName?: string
    instances?: NamingInstance[]
    address?: string
    port?: number
    /** 后端传输协议（http/https） */
    transportProtocol?: string
    /** MCP 导出路径（默认 /mcp） */
    exportPath?: string
  }
  owner?: string
  bizDesc?: string
  /** 数组形式，api 层转逗号串 */
  tags?: string[]
  /** 网关虚拟 MCP Server 分组，空 = default */
  serverGroup?: string
}

export const serviceApi = {
  list: (q: ServiceListQuery = {}) =>
    get<PageResult<ServiceListItem>>('/mcp-services', q as Record<string, unknown>),
  detail: (name: string, version?: string) =>
    get<McpServiceDetail>(`/mcp-services/${encodeURIComponent(name)}`, version ? { version } : undefined),
  create: (p: ServiceFormModel) => post<void>('/mcp-services', toSavePayload(p)),
  update: (name: string, p: ServiceFormModel) =>
    put<void>(`/mcp-services/${encodeURIComponent(name)}`, toSavePayload(p)),
  remove: (name: string) => del<void>(`/mcp-services/${encodeURIComponent(name)}`),
  /** 发布新版本 */
  publish: (name: string, version: string) =>
    post<void>(`/mcp-services/${encodeURIComponent(name)}/publish`, { version }),
  /** 上线/下线 = 网关服务清单进出 */
  online: (name: string) => post<OnlineOfflineResult>(`/mcp-services/${encodeURIComponent(name)}/online`),
  offline: (name: string) => post<OnlineOfflineResult>(`/mcp-services/${encodeURIComponent(name)}/offline`),
  /** 客户端接入信息：分组、端点、实例 URL、网关侧工具名 */
  connection: (name: string, opts?: RequestOptions) =>
    get<ServiceConnection>(`/mcp-services/${encodeURIComponent(name)}/connection`, undefined, opts),
  /** REF 端点下拉：Nacos 命名服务候选（按 group 过滤，缺省 DEFAULT_GROUP） */
  namingServices: (keyword?: string, groupName?: string) =>
    get<Array<{ namespaceId: string; groupName: string; serviceName: string }>>('/mcp-services/naming-services', {
      keyword,
      groupName
    }),
  /** 查询命名服务当前实例（含健康状态） */
  namingInstances: (serviceName: string, groupName?: string) =>
    get<NamingInstanceStatus[]>('/mcp-services/naming-services/instances', { serviceName, groupName }),
  /** 注销命名服务实例（端点绑定页「当前实例」删除） */
  deleteNamingInstance: (p: { serviceName: string; groupName?: string; ip: string; port: number }) =>
    del<void>('/mcp-services/naming-services/instances', p),
  /** 批量导入校验（§8 批量导入：透传 Nacos 官方 import/validate，附加审计与权限） */
  importValidate: (importType: string, data: unknown) =>
    post<ImportValidateResult>('/mcp-services/import/validate', { importType, data }),
  /** 批量导入执行（§8 批量导入：透传 Nacos 官方 importExecute(data, overrideExisting, skipInvalid, selectedServers)） */
  importExecute: (p: {
    data: unknown
    overrideExisting?: boolean
    skipInvalid?: boolean
    selectedServers?: string[]
  }) => post<ImportExecuteResult>('/mcp-services/import/execute', p)
}

/** 前端表单模型 → 后端 SavePayload（tags 数组转逗号串） */
function toSavePayload(p: ServiceFormModel) {
  const binding =
    p.owner || p.bizDesc || p.serverGroup || (p.tags && p.tags.length)
      ? {
          owner: p.owner || undefined,
          bizDesc: p.bizDesc || undefined,
          tags: p.tags && p.tags.length ? p.tags.join(',') : undefined,
          serverGroup: p.serverGroup || undefined
        }
      : undefined
  return {
    name: p.name,
    protocol: p.protocol,
    frontProtocol: p.frontProtocol,
    description: p.description,
    version: p.version,
    endpoint: p.endpoint,
    binding
  }
}
