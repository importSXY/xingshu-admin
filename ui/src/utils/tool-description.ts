import type { ToolDescriptionParts } from '@/types'

/**
 * 拼装结构化描述。
 *
 * <p>规则与后端 {@code ToolDescriptionService#compose} 保持一致，仅用于前端实时预览
 * 与 JSON 预览展示；<b>不参与提交</b>——提交只发四段结构，成品文本由后端拼装，
 * 保证下发到 Nacos 的内容只有一份来源。</p>
 */
export function composeDescription(parts?: ToolDescriptionParts): string {
  const strip = (s: string) => s.trim().replace(/[。.；;，,、\s]+$/, '')
  const audience = strip(parts?.audience ?? '')
  if (!audience) return ''
  const segments = [audience + '。']
  const when = strip(parts?.whenToUse ?? '')
  if (when) segments.push(whenClause(when) + '。')
  const ret = strip(parts?.returns ?? '')
  if (ret) segments.push((ret.startsWith('返回') ? ret : `返回${ret}`) + '。')
  const caution = strip(parts?.cautions ?? '')
  if (caution) {
    segments.push((caution.startsWith('注意') ? caution : `注意：${caution}`) + '。')
  }
  return segments.join('')
}

/** 已自带条件词的开头，不再追加「当」，否则会拼成「当如果…」。 */
const CONDITION_PREFIX = /^(?:若|如果|一旦|在)/

/**
 * 「何时用」补全为「当…时使用」。
 *
 * <p>用户常自己写出时间词（「…的时候」「…时」），直接再追加「时使用」会得到
 * 「…的时候时使用」这种病句，所以先识别尾部时间词再决定补什么。</p>
 */
function whenClause(when: string): string {
  let text = when
  if (!text.startsWith('当') && !CONDITION_PREFIX.test(text)) text = `当${text}`
  if (text.endsWith('时使用') || text.endsWith('时调用')) return text
  if (text.endsWith('的时候')) return `${text.slice(0, -3)}时使用`
  if (text.endsWith('时候')) return `${text.slice(0, -2)}时使用`
  if (text.endsWith('时') || text.endsWith('情况下')) return `${text}使用`
  return `${text}时使用`
}

/** 描述是否已填足够信息：有「做什么」，且「何时用」「返回什么」都不为空。 */
export function isDescriptionComplete(parts?: ToolDescriptionParts): boolean {
  const filled = (s?: string) => !!s && s.trim().length > 0
  return filled(parts?.audience) && filled(parts?.whenToUse) && filled(parts?.returns)
}
