/** 工具 API（§8：CRUD /mcp-services/{name}/tools/{tool} · toggle · /templates/validate）
 * 后端扁平模型 ToolFlatModel{name,description,inputSchema,enabled,requestTemplate}
 * requestTemplate = json-go-template 的内容本体（含 method/url/headers/body/argsToXxx/argsPosition/responseTemplate/errorResponseTemplate）
 * api 层做双向映射：读出时构造 templates['json-go-template']；保存时反向拍平
 * templates/validate 响应 errors/warnings 为纯字符串数组，映射为 {message} 对象
 */
import { del, get, post, put } from './http'
import type { ArgPosition, TemplateValidateResult, ToolDefinition, ToolFlatModel, ToolTemplates } from '@/types'

export const toolApi = {
  list: (service: string) => get<ToolFlatModel[]>(`/mcp-services/${encodeURIComponent(service)}/tools`),
  detail: (service: string, tool: string) =>
    get<ToolFlatModel>(`/mcp-services/${encodeURIComponent(service)}/tools/${encodeURIComponent(tool)}`),
  create: (service: string, tool: ToolDefinition) =>
    post<void>(`/mcp-services/${encodeURIComponent(service)}/tools`, toFlatModel(tool)),
  update: (service: string, tool: string, def: ToolDefinition) =>
    put<void>(`/mcp-services/${encodeURIComponent(service)}/tools/${encodeURIComponent(tool)}`, toFlatModel(def)),
  remove: (service: string, tool: string) =>
    del<void>(`/mcp-services/${encodeURIComponent(service)}/tools/${encodeURIComponent(tool)}`),
  /** 启用/停用 */
  toggle: (service: string, tool: string, enabled: boolean) =>
    post<void>(`/mcp-services/${encodeURIComponent(service)}/tools/${encodeURIComponent(tool)}/toggle`, { enabled }),
  /** 模版服务端复检（响应 errors/warnings 为纯字符串数组，映射为 {message}） */
  validate: async (payload: {
    toolName?: string
    inputSchema?: unknown
    requestTemplate?: unknown
    argsPosition?: unknown
    responseTemplate?: string
    errorResponseTemplate?: string
  }): Promise<TemplateValidateResult> => {
    const raw = await post<{ valid: boolean; errors?: string[]; warnings?: string[] }>('/templates/validate', payload)
    return {
      valid: raw.valid,
      errors: (raw.errors ?? []).map((s) => ({ message: s })),
      warnings: (raw.warnings ?? []).map((s) => ({ message: s }))
    }
  }
}

/** 前端 ToolDefinition → 后端扁平 ToolFlatModel（拍平 templates['json-go-template']） */
function toFlatModel(t: ToolDefinition): ToolFlatModel {
  const tpl = t.templates?.['json-go-template']
  const rt = tpl?.requestTemplate
  // argsPosition 优先取顶层，其次取 template 内的
  const argsPosition = t.argsPosition ?? tpl?.argsPosition
  const requestTemplate = rt
    ? {
        ...rt,
        ...(argsPosition ? { argsPosition } : {}),
        ...(tpl?.responseTemplate ? { responseTemplate: tpl.responseTemplate } : {}),
        ...(tpl?.errorResponseTemplate ? { errorResponseTemplate: tpl.errorResponseTemplate } : {})
      }
    : undefined
  return {
    name: t.name,
    description: t.description,
    inputSchema: t.inputSchema,
    enabled: t.enabled,
    descriptionParts: t.descriptionParts,
    requestTemplate: requestTemplate as ToolFlatModel['requestTemplate']
  }
}

/** 后端扁平 ToolFlatModel → 前端 ToolDefinition（构造 templates['json-go-template']） */
export function fromFlatModel(f: ToolFlatModel): ToolDefinition {
  const rt = f.requestTemplate
  if (!rt) {
    return {
      name: f.name,
      description: f.description,
      inputSchema: f.inputSchema,
      enabled: f.enabled,
      descriptionParts: f.descriptionParts
    }
  }
  // 从 requestTemplate 中提取 argsPosition / responseTemplate / errorResponseTemplate
  const rtCopy: Record<string, unknown> = { ...rt }
  const argsPosition = rtCopy.argsPosition as Record<string, ArgPosition> | undefined
  delete rtCopy.argsPosition
  const responseTemplate = rtCopy.responseTemplate as string | undefined
  delete rtCopy.responseTemplate
  const errorResponseTemplate = rtCopy.errorResponseTemplate as string | undefined
  delete rtCopy.errorResponseTemplate

  const templates: ToolTemplates = {
    'json-go-template': {
      requestTemplate: rtCopy as unknown as NonNullable<NonNullable<ToolDefinition['templates']>['json-go-template']>['requestTemplate'],
      ...(argsPosition ? { argsPosition } : {}),
      ...(responseTemplate ? { responseTemplate } : {}),
      ...(errorResponseTemplate ? { errorResponseTemplate } : {})
    }
  }
  return {
    name: f.name,
    description: f.description,
    inputSchema: f.inputSchema,
    enabled: f.enabled,
    descriptionParts: f.descriptionParts,
    argsPosition,
    templates
  }
}
