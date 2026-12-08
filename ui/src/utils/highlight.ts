/** JSON 轻量高亮（先转义再包 span，供 v-html 使用，避免注入） */

const ESCAPE: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;' }

export function escapeHtml(value: string): string {
  return value.replace(/[&<>]/g, (c) => ESCAPE[c])
}

export function highlightJson(input: string): string {
  return escapeHtml(input)
    .split('\n')
    .map((line) => {
      // 键名
      let out = line.replace(/"([^"\\]*(?:\\.[^"\\]*)*)"(\s*:)/g, '<span class="k">"$1"</span>$2')
      // 字符串值
      out = out.replace(/:\s*"((?:[^"\\]|\\.)*)"/g, ': <span class="s">"$1"</span>')
      // 布尔 / null
      out = out.replace(/(\s|:|\[|, )(true|false|null)(?=[,\s}\]])/g, '$1<span class="n">$2</span>')
      return out
    })
    .join('\n')
}
