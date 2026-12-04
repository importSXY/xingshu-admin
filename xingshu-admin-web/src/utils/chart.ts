/**
 * ECharts / count-up 复用工具（§3.5 / §4.7）
 * 主题感知：only source of truth 是 <html class="dark">，MutationObserver 监听后所有 useChart 图表自动重渲染。
 * 注意：zrender 内部不解析 oklch（hover emphasis 会丢扇形），深浅主题各维护一套 hex。
 */
import { onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import * as echarts from 'echarts'
import type { EChartsOption } from 'echarts'

/* ===== 主题检测 ===== */
export const isDarkTheme = ref(document.documentElement.classList.contains('dark'))
new MutationObserver(() => {
  isDarkTheme.value = document.documentElement.classList.contains('dark')
}).observe(document.documentElement, { attributes: true, attributeFilter: ['class'] })

/* ===== 调色板（与 tokens.css 的 oklch 一一对应的 hex 近似值） ===== */
export interface ChartPalette {
  accent: string
  success: string
  warning: string
  danger: string
  textSecondary: string
  textTertiary: string
  border: string
  bgSubtle: string
  elevated: string
}
const PALETTE_LIGHT: ChartPalette = {
  accent: '#4F46E5',
  success: '#2BA471',
  warning: '#CD9B00',
  danger: '#D0342C',
  textSecondary: '#53555F',
  textTertiary: '#86878F',
  border: '#E4E4E8',
  bgSubtle: '#F4F4F6',
  elevated: '#FCFCFD'
}
const PALETTE_DARK: ChartPalette = {
  /* 暗色下语义色相不变、明度抬一档保证可辨 */
  accent: '#7B78F0',
  success: '#3CB88A',
  warning: '#D9A90A',
  danger: '#E06055',
  textSecondary: '#AEB1BC',
  textTertiary: '#7C7E89',
  border: '#45464E',
  bgSubtle: '#35363E',
  elevated: '#232429'
}

/** 当前主题调色板（每次渲染时取值，配合 useChart 的主题 watch 自动生效） */
export function chartPalette(): ChartPalette {
  return isDarkTheme.value ? PALETTE_DARK : PALETTE_LIGHT
}

/** hex → rgba 字符串（面积图/半透明用） */
export function hexAlpha(hex: string, alpha: number): string {
  const n = parseInt(hex.slice(1), 16)
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${alpha})`
}

/* ===== 通用构建块（主题感知，函数每次调用取当前调色板） ===== */
export const chartGrid = { left: 40, right: 40, top: 32, bottom: 28 }

export function chartAxis() {
  const p = chartPalette()
  return {
    axisLine: { lineStyle: { color: p.border } },
    axisLabel: { color: p.textTertiary, fontSize: 12, fontFamily: 'Geist Mono, ui-monospace, monospace' },
    splitLine: { lineStyle: { color: p.bgSubtle } },
    axisTick: { show: false }
  }
}

/** tooltip 底盒：默认白底在暗色下刺眼，统一为主题 elevated + 发丝边框 */
export function chartTooltip() {
  const p = chartPalette()
  return {
    backgroundColor: p.elevated,
    borderColor: p.border,
    borderWidth: 1,
    padding: [8, 12] as [number, number],
    textStyle: { fontSize: 12, color: p.textSecondary }
  }
}

/* ===== 图表生命周期封装：初始化 / resize / 配置更新 / 主题切换重渲染 ===== */
export function useChart(buildOption: () => EChartsOption, deps: Ref<unknown>[]) {
  const host = ref<HTMLDivElement>()
  let chart: echarts.ECharts | null = null

  const render = () => {
    if (!chart || !host.value) return
    chart.setOption(buildOption(), { notMerge: true })
  }

  const resize = () => chart?.resize()

  onMounted(() => {
    chart = echarts.init(host.value!)
    render()
    window.addEventListener('resize', resize)
  })
  onBeforeUnmount(() => {
    window.removeEventListener('resize', resize)
    chart?.dispose()
    chart = null
  })
  watch([...deps, isDarkTheme], render, { deep: true })

  return { host, resize }
}

/** count-up 数字动画（§4.7：400ms，ease-out-expo） */
export function useCountUp(target: Ref<number>, duration = 400) {
  const display = ref(0)
  let raf = 0

  function animate(to: number) {
    cancelAnimationFrame(raf)
    const startVal = display.value
    const start = performance.now()
    const tick = (now: number) => {
      const t = Math.min(1, (now - start) / duration)
      const eased = t === 1 ? 1 : 1 - Math.pow(2, -10 * t) // ease-out-expo 近似
      display.value = startVal + (to - startVal) * eased
      if (t < 1) raf = requestAnimationFrame(tick)
    }
    raf = requestAnimationFrame(tick)
  }

  watch(target, (v) => animate(Number(v) || 0), { immediate: true })
  onBeforeUnmount(() => cancelAnimationFrame(raf))
  return display
}
