/**
 * AI 辅助 API（§5.1 工具名 / §5.2 参数描述 / §5.3 模版修复 / §5.4 工具描述）。
 *
 * 所有响应都带 available/reason：可用性失败不是异常，调用方按普通结果处理，
 * 把 reason 显示在按钮旁边即可，不要弹错误框打断导入。
 *
 * suggestionId 指向 ai_suggestions：采纳/忽略时回传状态，用于采纳率统计；
 * 为空表示本次结果未落库（AI 关闭或建表脚本未执行），前端静默跳过即可。
 */
import { get, post } from './http'
import type { RequestTemplate } from '@/types'

/** 一条待命名的接口 */
export interface AiNameInput {
  /** 调用方自用，原样回传（前端传草稿行下标） */
  key: string
  method: string
  path: string
  title?: string
  paramNames?: string[]
}

export interface AiNameSuggestion {
  key: string
  name: string
  reason?: string
  confidence?: number
  /** 与已有名字冲突而被追加了 _2 后缀 */
  deduped?: boolean
}

export interface AiNameResult {
  available: boolean
  reason?: string
  suggestions: AiNameSuggestion[]
  /** 无建议或建议不合法的 key */
  failedKeys: string[]
  suggestionId?: number
}

export interface AiParamInput {
  name: string
  type?: string
  required?: boolean
  description?: string
}

export interface AiParamSuggestion {
  name: string
  description: string
  /** 原描述，用于对比展示 */
  original?: string
  /** 原描述是占位值（空/同名/泛称） */
  placeholder?: boolean
}

export interface AiParamResult {
  available: boolean
  reason?: string
  descriptions: AiParamSuggestion[]
  failedNames: string[]
  suggestionId?: number
}

export interface AiTemplateRepair {
  changed: boolean
  requestTemplate: RequestTemplate
  /** 改动说明，后端最多给 3 条 */
  notes: string[]
}

export interface AiTemplateRepairResult {
  available: boolean
  reason?: string
  suggestionId?: number
  /** 为空表示没有可用建议（未改动 / 修复后仍校验失败） */
  repair?: AiTemplateRepair
}

/** 工具描述四段：audience 必填，其余可为空串 */
export interface AiToolDesc {
  audience: string
  whenToUse: string
  returns: string
  cautions: string
}

export interface AiToolDescResult {
  available: boolean
  reason?: string
  suggestion?: AiToolDesc
  suggestionId?: number
}

/** 参与语义查重的一个工具：只有名字与描述 */
export interface AiDupTool {
  name: string
  description?: string
}

export interface AiDupPair {
  /** 草稿侧工具名 */
  draftName: string
  /** 重复对象的工具名 */
  existingName: string
  /** existing=与目标服务已有工具重复；draft=草稿之间互相重复 */
  scope: 'existing' | 'draft'
  reason?: string
  confidence?: number
}

export interface AiDupResult {
  available: boolean
  reason?: string
  pairs: AiDupPair[]
  /** 工具数超过单次比对上限，只比对了前若干条 */
  truncated: boolean
  suggestionId?: number
}

export interface AiSceneStat {
  scene: string
  total: number
  applied: number
  pending: number
  dismissed: number
  adoptionRate: number
}

export interface AiSuggestionStats {
  available: boolean
  days: number
  total: number
  applied: number
  pending: number
  dismissed: number
  adoptionRate: number
  byScene: AiSceneStat[]
}

export const aiApi = {
  /** 批量（后端按 20 条分批）或单条建议工具名 */
  suggestToolNames: (p: { serviceName?: string; existingNames?: string[]; tools: AiNameInput[] }) =>
    post<AiNameResult>('/ai/tool-names', p),

  /** 为单个接口补参数描述；overwriteExisting=false 时只补占位值 */
  fillParamDescriptions: (p: {
    method: string
    path: string
    title?: string
    params: AiParamInput[]
    overwriteExisting?: boolean
  }) => post<AiParamResult>('/ai/param-descriptions', p),

  /** 生成工具描述（做什么 / 何时用 / 返回什么 / 注意事项） */
  describeTool: (p: {
    method: string
    path: string
    title?: string
    params: AiParamInput[]
  }) => post<AiToolDescResult>('/ai/tool-description', p),

  /** 按校验错误修复 requestTemplate；返回的模版已重跑过后端校验器 */
  repairTemplate: (p: {
    inputSchema?: Record<string, unknown>
    requestTemplate: RequestTemplate
    errors: string[]
  }) => post<AiTemplateRepairResult>('/ai/template-repair', p),

  /** 语义查重：与目标服务已有工具比对，只返回疑似重复的配对，不改任何内容 */
  checkDuplicates: (p: { serviceName?: string; existingTools: AiDupTool[]; draftTools: AiDupTool[] }) =>
    post<AiDupResult>('/ai/duplicate-check', p),

  /** 回写建议状态：applied / dismissed（只允许 pending → 终态，重复调用无副作用） */
  markSuggestion: (id: number, status: 'applied' | 'dismissed') =>
    post<boolean>(`/ai/suggestions/${id}/status`, { status }),

  /** 采纳率统计，默认近 30 天 */
  suggestionStats: (days = 30) => get<AiSuggestionStats>('/ai/suggestions/stats', { days })
}
