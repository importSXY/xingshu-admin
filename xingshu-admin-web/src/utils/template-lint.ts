/**
 * 模版前端预检（04 篇 §3.2 / 03 篇 §4.4）
 * 与后端 /templates/validate 同规则的子集校验：
 *   1. 仅允许网关支持的子集语法：{{ .args.x }} / {{ .extendedData }} / {{ ${dataId/group}.key }}
 *   2. 互斥规则：argsToJsonBody / argsToUrlParam / argsToFormBody / body 至多一个
 *   3. 参数交叉校验：模版引用的 .args.x 必须在 inputSchema.properties 中存在
 *   4. 工具名约束：[a-zA-Z0-9_-]，禁止包含 `_tools_`
 */
import type { LintIssue, RequestTemplate, JsonSchema, ArgPosition } from '@/types'

/** 网关支持的子集插值语法 */
const EXPR_ARGS = /^\.args\.[a-zA-Z0-9_]+(\.[a-zA-Z0-9_.\[\]-]+)*$/
const EXPR_EXTENDED = /^\.extendedData(\.[a-zA-Z0-9_.\[\]-]+)*$/
const EXPR_NACOS = /^\$\{[^}:/]+\/[^}:]+\}\.[a-zA-Z0-9_.\[\]-]+$/

/** 提取文本中的全部 {{ ... }} 表达式 */
export function extractExpressions(text: string): Array<{ expr: string; index: number }> {
  const out: Array<{ expr: string; index: number }> = []
  const re = /\{\{([^{}]*)\}\}/g
  let m: RegExpExecArray | null
  while ((m = re.exec(text)) !== null) {
    out.push({ expr: m[1].trim(), index: m.index })
  }
  return out
}

/** 提取 .args 引用参数名（首段） */
export function extractArgsRefs(text: string): string[] {
  const names = new Set<string>()
  for (const { expr } of extractExpressions(text)) {
    const m = expr.match(/^\.args\.([a-zA-Z0-9_]+)/)
    if (m) names.add(m[1])
  }
  return [...names]
}

/** 校验单个表达式是否属于子集语法 */
export function isSubsetExpr(expr: string): boolean {
  return EXPR_ARGS.test(expr) || EXPR_EXTENDED.test(expr) || EXPR_NACOS.test(expr)
}

/** 工具名约束 */
export function validateToolName(name: string): string | null {
  if (!name) return '工具名不能为空'
  if (name.includes('_tools_')) return '工具名禁止包含 `_tools_`（网关运行时分隔符）'
  if (!/^[a-zA-Z0-9_-]+$/.test(name)) return '工具名仅允许字母、数字、下划线、中划线'
  return null
}

export interface LintInput {
  name: string
  inputSchema?: JsonSchema
  requestTemplate?: RequestTemplate
  argsPosition?: Record<string, ArgPosition>
  responseTemplate?: string
  errorResponseTemplate?: string
}

/** 运行预检，返回错误/警告列表（含分区锚点，供点击跳转） */
export function lintTool(input: LintInput): LintIssue[] {
  const issues: LintIssue[] = []

  // ---- 工具名 ----
  const nameErr = validateToolName(input.name)
  if (nameErr) issues.push({ section: 'basic', field: 'name', message: nameErr, severity: 'error' })

  const schemaProps = input.inputSchema?.properties ?? {}
  const schemaKeys = new Set(Object.keys(schemaProps))

  // ---- 请求构造 ----
  const rt = input.requestTemplate
  if (rt) {
    const mutualFlags = [rt.argsToJsonBody, rt.argsToUrlParam, rt.argsToFormBody, !!rt.body]
    const enabled = mutualFlags.filter(Boolean).length
    if (enabled > 1) {
      issues.push({
        section: 'request',
        field: 'body',
        message: 'argsToJsonBody / argsToUrlParam / argsToFormBody / 自定义 body 互斥，只能启用一项',
        severity: 'error'
      })
    }
    if (rt.url) lintTemplateText(rt.url, 'request', 'url', schemaKeys, issues)
    if (rt.body) lintTemplateText(rt.body, 'request', 'body', schemaKeys, issues)
    for (const h of rt.headers ?? []) {
      if (h.key) lintTemplateText(h.value ?? '', 'request', `headers.${h.key}`, schemaKeys, issues)
    }
  }

  // ---- 参数位置交叉校验 ----
  for (const key of Object.keys(input.argsPosition ?? {})) {
    if (!schemaKeys.has(key)) {
      issues.push({
        section: 'position',
        field: key,
        message: `参数位置表中存在入参 Schema 未定义的参数 \`${key}\``,
        severity: 'warning'
      })
    }
  }

  // ---- 响应 / 错误改写 ----
  if (input.responseTemplate) {
    lintTemplateText(input.responseTemplate, 'response', 'responseTemplate', schemaKeys, issues)
  }
  if (input.errorResponseTemplate) {
    lintTemplateText(input.errorResponseTemplate, 'error', 'errorResponseTemplate', schemaKeys, issues)
    issues.push({
      section: 'error',
      field: 'errorResponseTemplate',
      message: '当前网关版本暂不支持错误改写模版，配置会保存但不生效（随网关升级后生效）',
      severity: 'warning'
    })
  }

  return issues
}

function lintTemplateText(
  text: string,
  section: LintIssue['section'],
  field: string,
  schemaKeys: Set<string>,
  issues: LintIssue[]
) {
  // 未闭合检测
  const open = (text.match(/\{\{/g) ?? []).length
  const close = (text.match(/\}\}/g) ?? []).length
  if (open !== close) {
    issues.push({ section, field, message: '模版存在未闭合的 `{{ }}` 表达式', severity: 'error', line: 1 })
    return
  }
  for (const { expr, index } of extractExpressions(text)) {
    const line = text.slice(0, index).split('\n').length
    if (!isSubsetExpr(expr)) {
      issues.push({
        section,
        field,
        message: `不支持的模版表达式 \`{{ ${expr} }}\`，仅允许 {{ .args.x }} / {{ .extendedData }} / {{ \${dataId/group}.key }}`,
        severity: 'error',
        line
      })
      continue
    }
    const m = expr.match(/^\.args\.([a-zA-Z0-9_]+)/)
    if (m && schemaKeys.size > 0 && !schemaKeys.has(m[1])) {
      issues.push({
        section,
        field,
        message: `模版引用的参数 \`${m[1]}\` 未在入参 Schema 中定义`,
        severity: 'error',
        line
      })
    }
  }
}
