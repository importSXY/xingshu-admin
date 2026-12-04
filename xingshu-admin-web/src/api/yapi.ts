/** YApi API（§8：CRUD /yapi/projects · cats · interfaces · import/drafts）
 * cats 返回分组树 [{id, name, count, children?}]（父级 count 含子孙分组，子分组在 children）
 * interfaces 返回全量列表 [{id, title, method, path, catId}]（后端自动翻页取全并完成字段映射）
 */
import { del, get, post, put } from './http'
import type {
  CreateDraftResult,
  ImportDraft,
  ImportPublishResult,
  PublishDraftRequest,
  YapiCat,
  YapiInterface,
  YapiProject
} from '@/types'

export const yapiApi = {
  /* ---- 项目管理（admin）：地址固定、projectId 由后端用 token 反查 ---- */
  projects: () => get<YapiProject[]>('/yapi/projects'),
  createProject: (p: { name: string; token: string }) => post<YapiProject>('/yapi/projects', p),
  updateProject: (id: number, p: { name?: string; token?: string }) => put<void>(`/yapi/projects/${id}`, p),
  removeProject: (id: number) => del<void>(`/yapi/projects/${id}`),

  /* ---- 接口浏览（后端结构化返回） ---- */
  cats: (projectId: number) => get<YapiCat[]>(`/yapi/projects/${projectId}/cats`),
  interfaces: (projectId: number, params?: { catId?: number }) =>
    get<YapiInterface[]>(`/yapi/projects/${projectId}/interfaces`, params as Record<string, unknown>),

  /* ---- 导入草稿 ---- */
  /** createDraft 请求改 {projectId, interfaceIds}，响应仅 {draftId, toolCount, warnings} */
  createDraft: (p: { projectId: number; interfaceIds: number[] }) =>
    post<CreateDraftResult>('/yapi/import/drafts', p),
  /** 拿全量草稿 */
  draft: (id: number) => get<ImportDraft>(`/yapi/import/drafts/${id}`),
  /** updateDraft body 为草稿内容本体 {tools, warnings} */
  updateDraft: (id: number, p: { tools?: unknown; warnings?: string[] }) =>
    put<void>(`/yapi/import/drafts/${id}`, p),
  /** publishDraft 请求改 {targetMcpService, overrideConflicts, selectedToolNames?} */
  publishDraft: (id: number, p: PublishDraftRequest) =>
    post<ImportPublishResult>(`/yapi/import/drafts/${id}/publish`, p)
}
