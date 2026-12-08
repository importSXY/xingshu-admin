/**
 * JSON 展示工具：格式化 + 轻量着色
 * 控制台皮肤里的 .code 用 .k/.s/.n 三个类着色，这里只做最小分词，
 * 不引入额外高亮库（与 icons.ts 的理由一致：控制台只需要这三种语义色）。
 */

function escapeHtml(s: string): string {
  return s
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
}

/** 对象/字符串 → 缩进 2 空格的 JSON 文本 */
export function prettyJson(value: unknown): string {
  if (typeof value === 'string') {
    try {
      return JSON.stringify(JSON.parse(value), null, 2)
    } catch {
      return value
    }
  }
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

/**
 * 返回已转义的 HTML 片段（调用方用 v-html）
 * key → .k，字符串 → .s，数字/布尔/null → .n
 */
export function highlightJson(value: unknown): string {
  const text = prettyJson(value)
  const re = /("(?:\\u[\da-fA-F]{4}|\\[^u]|[^\\"])*")(\s*:)?|\b(true|false|null)\b|(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)/g
  let out = ''
  let last = 0
  for (const m of text.matchAll(re)) {
    const idx = m.index ?? 0
    out += escapeHtml(text.slice(last, idx))
    const cls = m[1] ? (m[2] ? 'k' : 's') : 'n'
    out += `<span class="${cls}">${escapeHtml(m[0])}</span>`
    last = idx + m[0].length
  }
  out += escapeHtml(text.slice(last))
  return out
}

/** 千分位 */
export function fmtNum(n: number | undefined | null): string {
  if (n === undefined || n === null || Number.isNaN(n)) return '--'
  return n.toLocaleString('en-US')
}

/** 字节 → 人类可读（1.8KB） */
export function fmtBytes(n: number | undefined | null): string {
  if (!n) return '--'
  if (n < 1024) return `${n}B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)}KB`
  return `${(n / 1024 / 1024).toFixed(1)}MB`
}
