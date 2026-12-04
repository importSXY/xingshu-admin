/**
 * 展示格式化工具（§4.10 文案规范）
 */

/** 空值统一 `--`，禁止渲染 null/undefined */
export function display(value: unknown): string {
  if (value === null || value === undefined || value === '') return '--'
  if (Array.isArray(value)) return value.length ? value.join(', ') : '--'
  return String(value)
}

/**
 * 版本号归一化：后端 versionDetail 既可能是版本号字符串，
 * 也可能是 Nacos 的版本对象 { version, releaseDate, isLatest }。
 */
export function versionText(value?: string | { version?: string } | null): string {
  if (value === null || value === undefined || value === '') return '--'
  if (typeof value === 'string') return value
  return value.version || '--'
}

/** 下一个补丁版本：v1.0.0 / 1.0.0 → 1.0.1（发布入参只填数字与点，Nacos 自动加 v 前缀） */
export function nextVersion(v?: string): string {
  const m = /^v?(\d+)\.(\d+)\.(\d+)$/.exec(v ?? '')
  if (!m) return '1.0.0'
  return `${m[1]}.${m[2]}.${Number(m[3]) + 1}`
}

/** 绝对时间：2026-09-21 14:02 */
export function formatDateTime(value?: string | number | Date): string {
  if (!value) return '--'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return '--'
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/** 相对时间：3 分钟前 */
export function relativeTime(value?: string | number | Date): string {
  if (!value) return '--'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return '--'
  const diff = Date.now() - d.getTime()
  if (diff < 0) return '刚刚'
  const min = Math.floor(diff / 60000)
  if (min < 1) return '刚刚'
  if (min < 60) return `${min} 分钟前`
  const hour = Math.floor(min / 60)
  if (hour < 24) return `${hour} 小时前`
  const day = Math.floor(hour / 24)
  if (day < 30) return `${day} 天前`
  return formatDateTime(d)
}

/** 相对 + 绝对（§4.10：3 分钟前 · 2026-09-21 14:02） */
export function timeText(value?: string | number | Date): string {
  if (!value) return '--'
  return `${relativeTime(value)} · ${formatDateTime(value)}`
}

/** 千分位 */
export function formatNumber(value?: number | null, digits = 0): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '--'
  return value.toLocaleString('zh-CN', { minimumFractionDigits: digits, maximumFractionDigits: digits })
}

/** 大数字缩写：12.4k */
export function abbrNumber(value?: number | null): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '--'
  if (Math.abs(value) >= 1000000) return `${(value / 1000000).toFixed(1)}M`
  if (Math.abs(value) >= 1000) return `${(value / 1000).toFixed(1)}k`
  return String(Math.round(value))
}

/** 百分数展示：入参本身已是 0-100 的百分数（后端监控接口口径），直接拼 % */
export function percent(value?: number | null, digits = 1): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '--'
  return `${value.toFixed(digits)}%`
}

/** 耗时文案 */
export function latencyText(ms?: number | null): string {
  if (ms === null || ms === undefined) return '--'
  if (ms < 1000) return `${Math.round(ms)}ms`
  return `${(ms / 1000).toFixed(2)}s`
}
