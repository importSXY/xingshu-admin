/** 接口文档导入 API（§8：/api-docs/sources · cats · interfaces · import/drafts）
 * 来源类型由界面选择（YAPI / OPENAPI），地址与凭证随配置走，不再依赖部署方全局配置。
 * cats 返回分组树 [{id, name, count, children?}]（父级 count 含子孙分组，子分组在 children）
 * interfaces 返回全量列表 [{id, title, method, path, catId}]（后端自动翻页取全并完成字段映射）
 */
import { del, get, post, put } from './http'
import type {
  ApiDocSourcePayload,
  CreateDraftResult,
  ImportDraft,
  ImportPublishResult,
  PublishDraftRequest,
  ApiDocCat,
  ApiDocInterface,
  ApiDocSourceConfig
} from '@/types'

export const apiDocApi = {
  /* ---- 来源配置（admin） ---- */
  sources: () => get<ApiDocSourceConfig[]>('/api-docs/sources'),
  sourceTypes: () => get<string[]>('/api-docs/source-types'),
  createSource: (p: ApiDocSourcePayload) => post<ApiDocSourceConfig>('/api-docs/sources', p),
  updateSource: (id: number, p: Partial<ApiDocSourcePayload>) =>
    put<void>(`/api-docs/sources/${id}`, p),
  /** 连通性测试：只拉一次来源信息，不落库；编辑时可带 id 复用已存凭证 */
  testSource: (p: ApiDocSourcePayload & { id?: number }) =>
    post<{ ok: boolean; source: string }>('/api-docs/sources/test', p),
  removeSource: (id: number) => del<void>(`/api-docs/sources/${id}`),

  /* ---- 接口浏览（后端结构化返回） ---- */
  cats: (sourceId: number) => get<ApiDocCat[]>(`/api-docs/sources/${sourceId}/cats`),
  interfaces: (sourceId: number, params?: { catId?: number }) =>
    get<ApiDocInterface[]>(`/api-docs/sources/${sourceId}/interfaces`, params as Record<string, unknown>),

  /* ---- 导入草稿 ---- */
  /** createDraft 请求 {sourceId, interfaceIds}，响应仅 {draftId, toolCount, warnings} */
  createDraft: (p: { sourceId: number; interfaceIds: number[] }) =>
    post<CreateDraftResult>('/api-docs/import/drafts', p),
  /** 拿全量草稿 */
  draft: (id: number) => get<ImportDraft>(`/api-docs/import/drafts/${id}`),
  /** updateDraft body 为草稿内容本体 {tools, warnings} */
  updateDraft: (id: number, p: { tools?: unknown; warnings?: string[] }) =>
    put<void>(`/api-docs/import/drafts/${id}`, p),
  /** publishDraft 请求 {targetMcpService, overrideConflicts, selectedToolNames?} */
  publishDraft: (id: number, p: PublishDraftRequest) =>
    post<ImportPublishResult>(`/api-docs/import/drafts/${id}/publish`, p)
}
