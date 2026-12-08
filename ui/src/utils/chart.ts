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
  accent: '#2A557F',
  success: '#2A9D67',
  warning: '#D79F3E',
  danger: '#C9302D',
  textSecondary: '#53555F',
  textTertiary: '#6C7278',
  border: '#DEDFE3',
  bgSubtle: '#F2F2F4',
  elevated: '#FFFFFF'
}
const PALETTE_DARK: ChartPalette = {
  /* 暗色下语义色相不变、明度抬一档保证可辨 */
  accent: '#96BBE3',
  success: '#4ECB9B',
  warning: '#E0B65B',
  danger: '#F0746A',
  textSecondary: '#AEB1BC',
  textTertiary: '#9EA1AB',
  border: '#3D3F47',
  bgSubtle: '#2E3037',
  elevated: '#26272D'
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
  let chartEl: HTMLDivElement | null = null
  let ro: ResizeObserver | null = null

  /**
   * 惰性初始化：容器可能不在首帧渲染（外层 v-if / 空态分支），
   * 此时 ref 为 undefined。绝不能把 undefined 交给 echarts.init —— 它会抛
   * "Initialize failed: invalid dom."，而该错误发生在 post-flush 中会中断
   * Vue 的调度队列，导致后续渲染任务（含路由切换）全部卡死。
   */
  const ensureChart = () => {
    const el = host.value
    if (!el) return null
    if (!chart || chart.isDisposed() || chartEl !== el) {
      chart?.dispose()
      ro?.disconnect()
      chart = echarts.init(el)
      chartEl = el
      /* 容器尺寸变化都要重算：v-show 从 display:none 恢复、栅格换列、侧栏折叠都会触发 */
      ro = new ResizeObserver(() => chart?.resize())
      ro.observe(el)
    }
    return chart
  }

  const render = () => {
    const c = ensureChart()
    if (!c) return
    c.setOption(buildOption(), { notMerge: true })
    /* 初始化时容器可能还是 0×0，setOption 之后补一次尺寸重算 */
    c.resize()
  }

  const resize = () => ensureChart()?.resize()

  onMounted(() => {
    render()
    window.addEventListener('resize', resize)
  })
  /* 容器挂载/重建（v-if 分支切换）后补一次初始化 */
  watch(host, () => render(), { flush: 'post' })
  onBeforeUnmount(() => {
    window.removeEventListener('resize', resize)
    ro?.disconnect()
    ro = null
    chart?.dispose()
    chart = null
    chartEl = null
  })
  watch([...deps, isDarkTheme], render, { deep: true, flush: 'post' })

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
