<script setup lang="ts">
/**
 * 仪表盘（§3.5 / §4.6 线框）
 * 浅色杂志式 hero 概览（顶部状态渐变条 + 状态文案/药丸 + 发丝线分割的 6 格大数字统计带，count-up 与 stagger 入场）、QPS+成功率双轴折线（10s 轮询）、服务健康度环图、耗时/调用量 TopN 条形（前三名奖牌标记）、错误摘要、实例健康清单
 * MonitorOverview 新形状：instances.{online,total,offline,disabled}、totalTools、serviceCount、totalCalls、hourCallCount、successRate、topTools、topErrors、servicesHealth、services
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh, VideoPause, VideoPlay } from '@element-plus/icons-vue'
import { monitorApi } from '@/api/monitor'
import { useAppStore } from '@/stores/app'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { useChart, useCountUp, chartPalette, chartGrid, chartAxis, chartTooltip, hexAlpha } from '@/utils/chart'
import { abbrNumber, formatNumber, latencyText, percent, timeText } from '@/utils/format'
import type { InstanceMetrics, MonitorOverview } from '@/types'

const router = useRouter()
const app = useAppStore()

const loading = ref(true)
const refreshing = ref(false)
const paused = ref(false)
const overview = ref<MonitorOverview | null>(null)
const instances = ref<InstanceMetrics[]>([])
const lastRefresh = ref('')

/* ---- 10s 轮询（可暂停、可手动刷新） ---- */
let timer: ReturnType<typeof setInterval> | null = null
async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    const [o, ins] = await Promise.all([monitorApi.overview(), monitorApi.instances()])
    overview.value = o
    instances.value = ins ?? []
    lastRefresh.value = new Date().toISOString()
  } catch {
    /* 拦截器已提示（来源：网关实例） */
  } finally {
    loading.value = false
  }
}
async function onRefresh() {
  refreshing.value = true
  try {
    await load(true)
  } finally {
    refreshing.value = false
  }
}
onMounted(async () => {
  await load()
  timer = setInterval(() => {
    if (!paused.value) void load(true)
  }, 10000)
})
onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
})

/* ---- 六指标卡 + count-up ---- */
const instancesOnline = computed(() => overview.value?.instances.online ?? 0)
const instancesTotal = computed(() => overview.value?.instances.total ?? 0)
const toolTotal = computed(() => overview.value?.totalTools ?? 0)
const serviceTotal = computed(() => overview.value?.serviceCount ?? 0)
const callCount1h = computed(() => overview.value?.hourCallCount ?? 0)
const totalCalls = computed(() => overview.value?.totalCalls ?? 0)
// 后端 successRate 口径为 0-100 百分数，直接使用
const successRate = computed(() => overview.value?.successRate ?? 0)
const rateTone = computed<'success' | 'warning' | 'danger'>(() =>
  successRate.value >= 99 ? 'success' : successRate.value >= 95 ? 'warning' : 'danger'
)

/* 指标卡次级信息：让单个数字带上下文 */
const instancesSub = computed(() => {
  const ins = overview.value?.instances
  if (!ins) return ''
  return ins.offline + ins.disabled > 0 ? `离线 ${ins.offline} · 禁用 ${ins.disabled}` : '全部在线'
})
const instancesSubTone = computed<'success' | 'danger'>(() =>
  overview.value && overview.value.instances.offline + overview.value.instances.disabled > 0 ? 'danger' : 'success'
)
/* 服务总数卡次级信息：健康/告警/异常分布（§4.5 语义色） */
const servicesSub = computed(() => {
  const h = overview.value?.servicesHealth
  if (!h) return ''
  return h.warning + h.unhealthy > 0 ? `告警 ${h.warning} · 异常 ${h.unhealthy}` : '全部健康'
})
const servicesSubTone = computed<'success' | 'warning' | 'danger'>(() => {
  const h = overview.value?.servicesHealth
  if (!h) return 'success'
  return h.unhealthy > 0 ? 'danger' : h.warning > 0 ? 'warning' : 'success'
})
/* 累计调用量卡次级信息：单调用峰值耗时 */
const totalCallsSub = computed(() => (overview.value ? `单调用峰值 ${latencyText(overview.value.maxLatencyMs)}` : ''))
/* 后端 overview 未返回总失败数，用服务明细汇总 */
const totalFail = computed(() => (overview.value?.services ?? []).reduce((s, x) => s + (x.fail ?? 0), 0))
const callsSub = computed(() => {
  if (!overview.value) return ''
  return totalFail.value > 0 ? `失败 ${formatNumber(totalFail.value)} 次` : '无失败调用'
})
const callsSubTone = computed<'success' | 'danger'>(() => (totalFail.value ? 'danger' : 'success'))
const rateSub = computed(() => (overview.value ? `平均耗时 ${latencyText(overview.value.avgLatencyMs)}` : ''))

/* ---- hero 具体异常清单：让「出现异常」指向具体病灶，失败项可点击跳转服务监控 ---- */
interface HeroIssue {
  tone: 'danger' | 'warning'
  text: string
  to?: string
}
const heroIssues = computed<HeroIssue[]>(() => {
  const o = overview.value
  if (!o) return []
  const list: HeroIssue[] = []
  const { offline, disabled } = o.instances
  if (offline > 0) list.push({ tone: 'danger', text: `${offline} 个实例离线` })
  if (disabled > 0) list.push({ tone: 'danger', text: `${disabled} 个实例被禁用` })
  const h = o.servicesHealth
  if (h.unhealthy > 0) list.push({ tone: 'danger', text: `${h.unhealthy} 个服务健康异常` })
  if (h.warning > 0) list.push({ tone: 'warning', text: `${h.warning} 个服务存在告警` })
  // 失败调用：点名服务 + 最近异常文案（优先错误摘要，缺失时按服务明细兜底）
  const errs = (o.topErrors ?? []).filter((e) => e.failCount > 0).slice(0, 3)
  errs.forEach((e) => {
    const brief = (e.lastError || '调用失败').slice(0, 40)
    list.push({
      tone: 'danger',
      text: `${e.service}：${brief} · 失败 ${formatNumber(e.failCount)} 次`,
      to: `/monitor/service/${encodeURIComponent(e.service)}`
    })
  })
  if (!errs.length && totalFail.value > 0) {
    o.services
      .filter((s) => s.fail > 0)
      .sort((a, b) => b.fail - a.fail)
      .slice(0, 3)
      .forEach((s) =>
        list.push({
          tone: 'danger',
          text: `${s.service} 失败 ${formatNumber(s.fail)} 次`,
          to: `/monitor/service/${encodeURIComponent(s.service)}`
        })
      )
  }
  return list
})

/* 数字染色策略：默认中性，仅异常时上色（焦点卡正常态不抢视觉） */
const instancesTone = computed<'default' | 'danger'>(() => (instancesSubTone.value === 'danger' ? 'danger' : 'default'))

/* ---- sparkline 序列与环比（后半小时 vs 前半小时均值） ---- */
const qpsValues = computed(() => (overview.value?.qpsSeries ?? []).map((p) => p.qps))
const rateValues = computed(() => (overview.value?.qpsSeries ?? []).map((p) => p.successRate))
/** 半窗环比：序列一分为二，后段均值相对前段均值的变化率（%）；前段均值为 0 或点太少不展示 */
function halfWindowDelta(values: number[]): number | null {
  if (values.length < 4) return null
  const half = Math.floor(values.length / 2)
  const prev = values.slice(0, values.length - half)
  const curr = values.slice(values.length - half)
  const mean = (a: number[]) => a.reduce((s, v) => s + v, 0) / a.length
  const p = mean(prev)
  if (!p) return null
  return ((mean(curr) - p) / p) * 100
}
const callsDelta = computed(() => halfWindowDelta(qpsValues.value))
const rateDelta = computed(() => halfWindowDelta(rateValues.value))

/* ---- hero 状态文案：折合成 良好/告警/异常 三档，驱动标题与顶部渐变条换色 ---- */
const heroMood = computed<'good' | 'warn' | 'bad'>(() => {
  const bad =
    rateTone.value === 'danger' || instancesSubTone.value === 'danger' || servicesSubTone.value === 'danger'
  const warn = rateTone.value === 'warning' || servicesSubTone.value === 'warning'
  return bad ? 'bad' : warn ? 'warn' : 'good'
})
const heroTitle = computed(() =>
  heroMood.value === 'good' ? '运行状态良好' : heroMood.value === 'warn' ? '存在告警项，建议关注' : '出现异常，请优先处理'
)
const heroDesc = computed(() => {
  const o = overview.value
  if (!o) return ''
  return `近 1 小时调用 ${formatNumber(o.hourCallCount)} 次 · 累计 ${formatNumber(o.totalCalls)} 次 · 平均耗时 ${latencyText(o.avgLatencyMs)}`
})

const dInstances = useCountUp(instancesOnline)
const dServices = useCountUp(serviceTotal)
const dTools = useCountUp(toolTotal)
const dCalls = useCountUp(callCount1h)
const dTotalCalls = useCountUp(totalCalls)
const dRate = useCountUp(successRate)

/* ---- QPS & 成功率双轴折线 ---- */
const series = computed(() => overview.value?.qpsSeries ?? [])

interface TipParam {
  seriesName?: string
  name?: string
  value?: number | string
  marker?: string
}
/** 双轴 tooltip：QPS 千分位、成功率两位小数 + % */
function axisTip(params: unknown): string {
  const list = (Array.isArray(params) ? params : [params]) as TipParam[]
  if (!list.length) return ''
  const head = list[0]?.name
    ? `<div style="color:${chartPalette().textTertiary};margin-bottom:2px">${list[0].name}</div>`
    : ''
  const rows = list
    .map((p) => {
      const isRate = p.seriesName === '成功率'
      const v = Number(p.value)
      const text = isRate ? `${v.toFixed(2)}%` : formatNumber(Math.round(v * 100) / 100)
      return `${p.marker ?? ''}${p.seriesName ?? ''}&nbsp;&nbsp;<b style="font-family:var(--font-mono)">${text}</b>`
    })
    .join('<br/>')
  return head + rows
}

const { host: qpsHost } = useChart(
  () => {
    const p = chartPalette()
    return {
      grid: chartGrid,
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'cross', label: { show: false } },
        formatter: axisTip,
        ...chartTooltip()
      },
      legend: { data: ['QPS', '成功率'], textStyle: { color: p.textSecondary, fontSize: 12 } },
      xAxis: {
        type: 'category',
        data: series.value.map((x) => x.time),
        ...chartAxis(),
        boundaryGap: false
      },
      yAxis: [
        { type: 'value', name: 'QPS', nameTextStyle: { color: p.textTertiary }, ...chartAxis() },
        {
          type: 'value',
          name: '成功率',
          nameTextStyle: { color: p.textTertiary },
          // 下限自适应：成功率低于 90% 时仍完整显示，避免曲线飞出可视区
          min: (v: { min: number }) => Math.min(90, Math.floor(v.min)),
          max: 100,
          ...chartAxis(),
          splitLine: { show: false },
          axisLabel: { ...chartAxis().axisLabel, formatter: '{value}%' }
        }
      ],
      series: [
        {
          name: 'QPS',
          type: 'line',
          smooth: true,
          symbol: 'none',
          data: series.value.map((x) => x.qps),
          lineStyle: { color: p.accent, width: 2 },
          areaStyle: { color: hexAlpha(p.accent, 0.1) }
        },
        {
          name: '成功率',
          type: 'line',
          smooth: true,
          symbol: 'none',
          yAxisIndex: 1,
          // 后端返回的已是 0-100 百分数，不再 *100（否则飞出右轴 90-100 区间，曲线不可见）
          data: series.value.map((x) => x.successRate),
          lineStyle: { color: p.success, width: 2 }
        }
      ]
    }
  },
  [series]
)

/* 运行时注册名 {service}_tools_{tool} 前缀折叠，图表轴标签用短名 */
const shortToolName = (n: string) => (n.includes('_tools_') ? n.split('_tools_')[1] : n)
/* TopN 轴标签前三名奖牌（数据已反转，末尾 index 为 rank 1） */
const MEDALS = ['🥇', '🥈', '🥉']
const medalLabel = (len: number) => (value: string, index: number) => {
  const rank = len - index
  return rank <= 3 ? `${MEDALS[rank - 1]} ${value}` : value
}

/* ---- 耗时 TopN 条形（topTools 按 avgLatencyMs 排序前端截取，反转后大值在上） ---- */
const topN = computed(() =>
  [...(overview.value?.topTools ?? [])]
    .sort((a, b) => b.avgLatencyMs - a.avgLatencyMs)
    .slice(0, 10)
    .reverse()
)
function barTip(params: unknown): string {
  const p = (Array.isArray(params) ? params[0] : params) as TipParam
  if (!p) return ''
  return `${p.marker ?? ''}${p.name ?? ''}&nbsp;&nbsp;<b style="font-family:var(--font-mono)">${latencyText(Number(p.value))}</b>`
}
const { host: topNHost } = useChart(
  () => {
    const p = chartPalette()
    return {
      grid: { ...chartGrid, left: 132 },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        formatter: barTip,
        ...chartTooltip()
      },
      xAxis: { type: 'value', ...chartAxis() },
      yAxis: {
        type: 'category',
        data: topN.value.map((t) => shortToolName(t.toolName)),
        ...chartAxis(),
        splitLine: { show: false },
        axisLabel: { ...chartAxis().axisLabel, width: 120, overflow: 'truncate' as const, formatter: medalLabel(topN.value.length) }
      },
      series: [
        {
          type: 'bar',
          data: topN.value.map((t) => t.avgLatencyMs),
          barWidth: 14,
          itemStyle: { borderRadius: [0, 4, 4, 0], color: p.warning },
          label: {
            show: true,
            position: 'right' as const,
            color: p.textSecondary,
            fontFamily: 'Geist Mono, monospace',
            fontSize: 11,
            formatter: (x: { value?: unknown }) => latencyText(x.value as number)
          }
        }
      ]
    }
  },
  [topN]
)

/* ---- 服务健康度环图（servicesHealth：healthy/warning/unhealthy） ---- */
const health = computed(() => overview.value?.servicesHealth)
const healthTotal = computed(() => {
  const h = health.value
  return h ? h.healthy + h.warning + h.unhealthy : 0
})

interface PieTipParam {
  name?: string
  value?: number
  percent?: number
  marker?: string
}
function pieTip(p: unknown): string {
  const d = p as PieTipParam
  return `${d.marker ?? ''}${d.name ?? ''}&nbsp;&nbsp;<b style="font-family:var(--font-mono)">${d.value ?? 0}</b> 个服务（${(d.percent ?? 0).toFixed(1)}%）`
}

const { host: healthHost } = useChart(
  () => {
    const p = chartPalette()
    return {
      tooltip: {
        trigger: 'item',
        formatter: pieTip,
        ...chartTooltip()
      },
      legend: {
        bottom: 0,
        icon: 'circle',
        itemWidth: 8,
        itemHeight: 8,
        itemGap: 16,
        textStyle: { color: p.textSecondary, fontSize: 12 }
      },
      series: [
        {
          type: 'pie',
          radius: ['58%', '80%'],
          center: ['50%', '42%'],
          label: { show: false },
          labelLine: { show: false },
          /* 扇形分隔线用卡片底色（暗色下不再露白边） */
          itemStyle: { borderColor: p.elevated, borderWidth: 2 },
          emphasis: { scaleSize: 4 },
          data: [
            { name: '健康', value: health.value?.healthy ?? 0, itemStyle: { color: p.success } },
            { name: '告警', value: health.value?.warning ?? 0, itemStyle: { color: p.warning } },
            { name: '异常', value: health.value?.unhealthy ?? 0, itemStyle: { color: p.danger } }
          ]
        }
      ]
    }
  },
  [health]
)

/* ---- 调用量 TopN 工具（topTools 按 total 排序，大值在上） ---- */
const callsTopN = computed(() =>
  [...(overview.value?.topTools ?? [])]
    .sort((a, b) => b.total - a.total)
    .slice(0, 10)
    .reverse()
)

function callsTip(params: unknown): string {
  const p = (Array.isArray(params) ? params[0] : params) as TipParam & { dataIndex?: number }
  if (!p) return ''
  const d = callsTopN.value[p.dataIndex ?? 0]
  if (!d) return ''
  return [
    `<span style="font-family:var(--font-mono)">${d.toolName}</span>`,
    `调用量&nbsp;&nbsp;<b style="font-family:var(--font-mono)">${formatNumber(d.total)}</b> 次`,
    `成功率&nbsp;&nbsp;<b style="font-family:var(--font-mono)">${percent(d.successRate)}</b>`
  ].join('<br/>')
}

const { host: callsHost } = useChart(
  () => {
    const p = chartPalette()
    return {
      grid: { ...chartGrid, left: 132 },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        formatter: callsTip,
        ...chartTooltip()
      },
      xAxis: { type: 'value', ...chartAxis() },
      yAxis: {
        type: 'category',
        data: callsTopN.value.map((t) => shortToolName(t.toolName)),
        ...chartAxis(),
        splitLine: { show: false },
        axisLabel: { ...chartAxis().axisLabel, width: 120, overflow: 'truncate' as const, formatter: medalLabel(callsTopN.value.length) }
      },
      series: [
        {
          type: 'bar',
          data: callsTopN.value.map((t) => t.total),
          barWidth: 14,
          itemStyle: { borderRadius: [0, 4, 4, 0], color: p.accent },
          label: {
            show: true,
            position: 'right' as const,
            color: p.textSecondary,
            fontFamily: 'Geist Mono, monospace',
            fontSize: 11,
            formatter: (x: { value?: unknown }) => abbrNumber(x.value as number)
          }
        }
      ]
    }
  },
  [callsTopN]
)

/* ---- 表格数据 ---- */
const serviceRows = computed(() => overview.value?.services ?? [])
const errorRows = computed(() => overview.value?.topErrors ?? [])

/* ---- 明细/错误两卡严格同高：以左表自然高度为准给右卡封顶，右卡超出内部滚动 ---- */
const detailTableRef = ref<{ $el: HTMLElement } | null>(null)
const alertMaxHeight = ref<number>()
let syncRaf = 0
const syncCardHeight = () => {
  cancelAnimationFrame(syncRaf)
  syncRaf = requestAnimationFrame(() => {
    const h = detailTableRef.value?.$el?.offsetHeight
    if (h) alertMaxHeight.value = h
  })
}
watch(() => serviceRows.value.length, syncCardHeight, { flush: 'post' })
onMounted(syncCardHeight)
onBeforeUnmount(() => cancelAnimationFrame(syncRaf))

function goService(row: { service: string }) {
  router.push(`/monitor/service/${encodeURIComponent(row.service)}`)
}

/* 实例状态/环境 → StatusBadge 自定义模式（§4.5 徽章语义，状态不只靠颜色） */
function statusBadge(s: InstanceMetrics['status']) {
  return s === 'ONLINE'
    ? { text: '在线', kind: 'success' as const, dot: true }
    : s === 'DISABLED'
      ? { text: '已禁用', kind: 'neutral-outline' as const, dot: true }
      : { text: '离线', kind: 'danger' as const, dot: true }
}
function envKind(env?: string) {
  return env === 'PROD' ? ('danger' as const) : env === 'TEST' ? ('success' as const) : ('neutral' as const)
}
</script>

<template>
  <div class="page">
    <PageHeader title="仪表盘" desc="网关集群实时运行指标总览">
      <template #actions>
        <span class="refresh-chip" :class="{ paused }">
          <span class="chip-dot"></span>
          <span class="mono">{{ paused ? '自动刷新已暂停' : lastRefresh ? `最近刷新 ${timeText(lastRefresh)}` : '加载中…' }}</span>
        </span>
        <el-button :icon="Refresh" :loading="refreshing" @click="onRefresh">刷新</el-button>
        <el-tooltip :content="paused ? '暂停中，点击恢复 10s 自动刷新' : '暂停 10s 自动刷新'" placement="bottom">
          <el-button text :icon="paused ? VideoPlay : VideoPause" @click="paused = !paused">
            {{ paused ? '继续' : '暂停' }}
          </el-button>
        </el-tooltip>
        <el-switch
          :model-value="app.tableDensity === 'compact'"
          active-text="紧凑档"
          @update:model-value="(v: boolean | string | number) => app.setTableDensity(v ? 'compact' : 'comfortable')"
        />
      </template>
    </PageHeader>

    <!-- 浅色杂志式 hero：纯白面板 + 顶部品牌渐变条，头部状态文案，下发丝线隔开的 6 格大数字统计带 -->
    <div v-if="overview" class="hero-panel" :class="`hero-mood-${heroMood}`">
      <div class="hero-head">
        <div class="hero-intro">
          <p class="hero-eyebrow">实时概览 · 10s 采样</p>
          <h2 class="hero-title">{{ heroTitle }}</h2>
          <p class="hero-desc">{{ heroDesc }}</p>
          <div v-if="heroIssues.length" class="hero-issues">
            <template v-for="(it, i) in heroIssues" :key="i">
              <router-link v-if="it.to" :to="it.to" class="hero-issue" :class="`issue-${it.tone}`">
                <i class="issue-dot"></i><span class="issue-text">{{ it.text }}</span>
              </router-link>
              <span v-else class="hero-issue" :class="`issue-${it.tone}`">
                <i class="issue-dot"></i><span class="issue-text">{{ it.text }}</span>
              </span>
            </template>
          </div>
        </div>
        <div class="hero-pills">
          <span class="hero-pill" :class="`pill-${rateTone}`">
            <i class="pill-dot"></i>成功率 {{ dRate.toFixed(1) }}%
          </span>
          <span class="hero-pill">
            <i class="pill-dot"></i>平均耗时 {{ latencyText(overview.avgLatencyMs) }}
          </span>
          <span class="hero-pill" :class="instancesSubTone === 'danger' ? 'pill-danger' : 'pill-success'">
            <i class="pill-dot"></i>实例在线 {{ Math.round(dInstances) }}/{{ instancesTotal }}
          </span>
        </div>
      </div>
      <div class="hero-stats">
        <div class="hero-stat stagger-item" style="--stagger-index: 0">
          <p class="stat-label">服务总数</p>
          <p class="stat-value mono">{{ formatNumber(Math.round(dServices)) }}</p>
          <p class="stat-sub">{{ servicesSub || ' ' }}</p>
        </div>
        <div class="hero-stat stagger-item" style="--stagger-index: 1">
          <p class="stat-label">工具总数</p>
          <p class="stat-value mono">{{ formatNumber(Math.round(dTools)) }}</p>
          <p class="stat-sub">&nbsp;</p>
        </div>
        <div class="hero-stat t-accent stagger-item" style="--stagger-index: 2">
          <p class="stat-label"><i class="stat-dot"></i>1h 调用量</p>
          <p class="stat-value mono">{{ abbrNumber(Math.round(dCalls)) }}</p>
          <p class="stat-sub">
            {{ callsSub }}
            <span v-if="callsDelta !== null" class="stat-delta" :class="callsDelta >= 0 ? 'up' : 'down'">
              {{ callsDelta >= 0 ? '▲' : '▼' }} {{ callsDelta >= 0 ? '+' : '' }}{{ callsDelta.toFixed(1) }}%
            </span>
          </p>
        </div>
        <div class="hero-stat stagger-item" style="--stagger-index: 3">
          <p class="stat-label">累计调用量</p>
          <p class="stat-value mono">{{ abbrNumber(Math.round(dTotalCalls)) }}</p>
          <p class="stat-sub">{{ totalCallsSub }}</p>
        </div>
        <div class="hero-stat stagger-item" :class="`t-${rateTone}`" style="--stagger-index: 4">
          <p class="stat-label"><i class="stat-dot"></i>成功率</p>
          <p class="stat-value mono">{{ dRate.toFixed(1) }}%</p>
          <p class="stat-sub">
            {{ rateSub }}
            <span v-if="rateDelta !== null" class="stat-delta" :class="rateDelta >= 0 ? 'up' : 'down'">
              {{ rateDelta >= 0 ? '▲' : '▼' }} {{ rateDelta >= 0 ? '+' : '' }}{{ rateDelta.toFixed(1) }}%
            </span>
          </p>
        </div>
        <div class="hero-stat stagger-item" :class="instancesTone === 'danger' ? 't-danger' : ''" style="--stagger-index: 5">
          <p class="stat-label">实例在线</p>
          <p class="stat-value mono">{{ Math.round(dInstances) }}/{{ instancesTotal }}</p>
          <p class="stat-sub">{{ instancesSub }}</p>
        </div>
      </div>
    </div>
    <!-- 首屏骨架屏（§4.7：不用全屏 loading 遮罩），结构对齐 hero -->
    <div v-else class="hero-panel hero-skeleton" aria-busy="true">
      <div class="hero-head">
        <div class="hero-intro">
          <div class="sk-line" style="width: 120px; height: 13px"></div>
          <div class="sk-line" style="width: 220px; height: 28px; margin-top: 12px"></div>
          <div class="sk-line" style="width: 320px; height: 13px; margin-top: 14px"></div>
        </div>
      </div>
      <div class="hero-stats">
        <div v-for="i in 6" :key="i" class="hero-stat">
          <div class="sk-line" style="width: 46%; height: 12px"></div>
          <div class="sk-line" style="width: 62%; height: 24px; margin-top: 10px"></div>
          <div class="sk-line" style="width: 52%; height: 11px; margin-top: 9px"></div>
        </div>
      </div>
    </div>

    <!-- QPS 通栏主视觉（首屏焦点图表） -->
    <el-card shadow="never" class="chart-card hero-card" style="--tone-color: var(--accent)">
      <template #header>
        <div class="card-header-row">
          <span>QPS &amp; 成功率</span>
          <span class="card-hint">近 1 小时 · 10s 采样</span>
        </div>
      </template>
      <div class="chart-wrap">
        <div ref="qpsHost" class="chart chart-lg"></div>
        <div v-if="loading && !series.length" class="chart-mask">
          <div class="sk-line sk-chart" style="width: 92%"></div>
          <div class="sk-line sk-chart" style="width: 66%"></div>
          <div class="sk-line sk-chart" style="width: 80%"></div>
        </div>
        <EmptyState
          v-else-if="!series.length"
          class="chart-empty"
          title="暂无流量"
          desc="近一小时没有调用，曲线将在首次调用后出现。"
        />
      </div>
    </el-card>

    <!-- 三列榜单：健康环图（窄） | 耗时 TopN | 调用量 TopN -->
    <div class="chart-grid three">
      <el-card shadow="never" class="chart-card" style="--tone-color: var(--success)">
        <template #header>
          <div class="card-header-row">
            <span>服务健康度</span>
            <span class="card-hint">近 1 小时按成功率分桶</span>
          </div>
        </template>
        <div class="chart-wrap">
          <div ref="healthHost" class="chart chart-sm"></div>
          <div v-if="healthTotal" class="donut-center">
            <p class="donut-num mono">{{ abbrNumber(healthTotal) }}</p>
            <p class="donut-label">服务总数</p>
          </div>
          <div v-if="loading && !healthTotal" class="chart-mask">
            <div class="sk-line sk-chart" style="width: 70%"></div>
            <div class="sk-line sk-chart" style="width: 85%"></div>
            <div class="sk-line sk-chart" style="width: 60%"></div>
          </div>
          <EmptyState
            v-else-if="!healthTotal"
            class="chart-empty"
            title="暂无服务流量"
            desc="近一小时没有服务调用，健康度将在产生流量后出现。"
          />
        </div>
      </el-card>
      <el-card shadow="never" class="chart-card" style="--tone-color: var(--warning)">
        <template #header>
          <div class="card-header-row">
            <span>耗时 TopN 工具</span>
            <span class="card-hint">按平均耗时排序 · 前 10</span>
          </div>
        </template>
        <div class="chart-wrap">
          <div ref="topNHost" class="chart chart-sm"></div>
          <div v-if="loading && !topN.length" class="chart-mask">
            <div class="sk-line sk-chart" style="width: 78%"></div>
            <div class="sk-line sk-chart" style="width: 90%"></div>
            <div class="sk-line sk-chart" style="width: 58%"></div>
          </div>
          <EmptyState v-else-if="!topN.length" class="chart-empty" title="暂无耗时数据" desc="近一小时没有工具被调用。" />
        </div>
      </el-card>
      <el-card shadow="never" class="chart-card" style="--tone-color: var(--accent)">
        <template #header>
          <div class="card-header-row">
            <span>调用量 TopN 工具</span>
            <span class="card-hint">按近 1 小时累计调用 · 前 10</span>
          </div>
        </template>
        <div class="chart-wrap">
          <div ref="callsHost" class="chart chart-sm"></div>
          <div v-if="loading && !callsTopN.length" class="chart-mask">
            <div class="sk-line sk-chart" style="width: 84%"></div>
            <div class="sk-line sk-chart" style="width: 62%"></div>
            <div class="sk-line sk-chart" style="width: 74%"></div>
          </div>
          <EmptyState v-else-if="!callsTopN.length" class="chart-empty" title="暂无调用数据" desc="近一小时没有工具被调用。" />
        </div>
      </el-card>
    </div>

    <!-- 明细与错误 -->
    <div class="table-grid">
      <el-card shadow="never" class="panel-card" style="--tone-color: var(--accent)">
        <template #header>服务/工具实时明细</template>
        <el-table ref="detailTableRef" :data="serviceRows" v-loading="loading" @row-click="goService">
          <el-table-column label="服务" prop="service" min-width="150">
            <template #default="{ row }"><a class="mono">{{ row.service }}</a></template>
          </el-table-column>
          <el-table-column label="调用量" width="84" align="right">
            <template #default="{ row }"><span class="mono">{{ abbrNumber(row.calls) }}</span></template>
          </el-table-column>
          <el-table-column label="失败" width="70" align="right">
            <template #default="{ row }">
              <span class="mono" :class="row.fail ? 'text-danger' : 'text-tertiary'">{{ row.fail }}</span>
            </template>
          </el-table-column>
          <el-table-column label="成功率" width="96" align="right">
            <template #default="{ row }">
              <span class="mono" :class="row.successRate >= 99 ? 'text-success' : 'text-danger'">{{ percent(row.successRate) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="耗时(均/峰)" width="140" align="right">
            <template #default="{ row }">
              <span class="mono">{{ latencyText(row.avgLatencyMs) }}&thinsp;/&thinsp;{{ latencyText(row.maxLatencyMs) }}</span>
            </template>
          </el-table-column>
          <template #empty>
            <EmptyState v-if="!loading" compact title="暂无流量" />
          </template>
        </el-table>
      </el-card>

      <el-card shadow="never" class="panel-card" style="--tone-color: var(--danger)">
        <template #header>
          <div class="card-header-row">
            <span>最近错误</span>
            <span class="card-hint">近 1 小时 · 按失败数排序</span>
          </div>
        </template>
        <div v-loading="loading" class="alert-body" :style="alertMaxHeight ? { maxHeight: `${alertMaxHeight}px` } : undefined">
          <ul v-if="errorRows.length" class="alert-list">
            <li v-for="e in errorRows" :key="e.service" class="alert-item">
              <div class="alert-head">
                <span class="mono alert-service">{{ e.service }}</span>
                <span class="mono alert-count">{{ e.failCount }} 次失败</span>
              </div>
              <p class="alert-msg" :title="e.lastError">{{ e.lastError }}</p>
            </li>
          </ul>
          <div v-else-if="!loading" class="alert-ok">
            <span class="ok-dot"></span>
            <span>全部正常 · 近一小时内没有调用失败</span>
          </div>
        </div>
      </el-card>
    </div>

    <!-- 实例列表 -->
    <el-card shadow="never" class="panel-card" style="margin-top: var(--space-6); --tone-color: var(--accent)">
      <template #header>网关实例</template>
      <el-table :data="instances" v-loading="loading">
        <el-table-column label="实例名" prop="name" min-width="150" />
        <el-table-column label="地址" prop="baseUrl" min-width="220">
          <template #default="{ row }"><span class="mono text-secondary">{{ row.baseUrl }}</span></template>
        </el-table-column>
        <el-table-column label="环境" width="100">
          <template #default="{ row }">
            <StatusBadge :text="row.envTag || '--'" :kind="envKind(row.envTag)" />
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <StatusBadge v-bind="statusBadge(row.status)" />
          </template>
        </el-table-column>
        <el-table-column label="连续失败" width="96" align="right">
          <template #default="{ row }">
            <span v-if="row.consecutiveFailures" class="mono text-danger">{{ row.consecutiveFailures }}</span>
            <span v-else class="mono text-tertiary">0</span>
          </template>
        </el-table-column>
        <el-table-column label="已生效服务清单" min-width="260" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.serviceList?.length" class="mono text-secondary" style="font-size: var(--text-xs)">
              {{ row.serviceList.join(', ') }}
            </span>
            <span v-else class="text-tertiary" style="font-size: var(--text-sm)">--</span>
          </template>
        </el-table-column>
        <el-table-column label="最近错误" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.lastError" class="text-danger">{{ row.lastError }}</span>
            <span v-else class="text-tertiary" style="font-size: var(--text-sm)">--</span>
          </template>
        </el-table-column>
        <el-table-column label="最近轮询" width="180">
          <template #default="{ row }">
            <span class="text-tertiary" style="font-size: var(--text-xs)">{{ timeText(row.lastSuccessTime) }}</span>
          </template>
        </el-table-column>
        <template #empty>
          <EmptyState v-if="!loading" title="未配置网关实例" desc="请在「系统管理 → 网关实例」中添加。" />
        </template>
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
/* ===== 浅色杂志式 hero：顶部品牌渐变条 + 头部文案 + 发丝线分割的大数字统计带 ===== */
.hero-panel {
  margin-bottom: var(--space-6);
  border-radius: var(--radius-card);
  overflow: hidden;
  background: var(--bg-elevated);
  border: 1px solid var(--border-default);
  box-shadow: var(--shadow-card);
}
/* 顶部 3px 渐变条：随系统状态换色（良好=品牌靛、告警=琥珀、异常=红） */
.hero-panel::before {
  content: '';
  display: block;
  height: 3px;
  background: linear-gradient(90deg, var(--accent), color-mix(in oklch, var(--accent) 58%, #fff));
}
.hero-panel.hero-mood-warn::before {
  background: linear-gradient(90deg, var(--warning), color-mix(in oklch, var(--warning) 58%, #fff));
}
.hero-panel.hero-mood-bad::before {
  background: linear-gradient(90deg, var(--danger), color-mix(in oklch, var(--danger) 58%, #fff));
}
.hero-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-8);
  padding: 24px var(--space-8) 22px;
}
.hero-intro {
  min-width: 0;
  flex: 1;
}
.hero-eyebrow {
  margin: 0;
  font-size: var(--text-xs);
  letter-spacing: 0.12em;
  color: var(--text-tertiary);
}
.hero-title {
  margin: 8px 0 0;
  font-size: var(--text-2xl);
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--text-primary);
}
.hero-desc {
  margin: 10px 0 0;
  max-width: 560px;
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
/* 具体异常芯片：病灶点名（实例离线/禁用、服务健康、失败异常文案），可点项悬停微加深 */
.hero-issues {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
}
.hero-issue {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  max-width: 420px;
  padding: 5px 12px 5px 9px;
  font-size: var(--text-xs);
  line-height: 1.5;
  border-radius: 999px;
  border: 1px solid transparent;
  text-decoration: none;
  transition: filter var(--duration-hover) var(--ease-out-expo);
}
a.hero-issue:hover {
  filter: brightness(0.93);
}
.issue-dot {
  flex: 0 0 auto;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.issue-text {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.issue-danger {
  color: var(--danger);
  background: color-mix(in oklch, var(--danger) 8%, transparent);
  border-color: color-mix(in oklch, var(--danger) 22%, transparent);
}
.issue-warning {
  color: var(--warning);
  background: color-mix(in oklch, var(--warning) 9%, transparent);
  border-color: color-mix(in oklch, var(--warning) 26%, transparent);
}
.hero-pills {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: var(--space-2);
  flex: 0 0 auto;
  padding-top: 2px;
}
.hero-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 13px;
  border-radius: var(--radius-pill);
  background: var(--bg-subtle);
  border: 1px solid var(--border-default);
  font-size: var(--text-xs);
  color: var(--text-secondary);
}
.pill-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--text-tertiary);
}
.pill-success .pill-dot {
  background: var(--success);
  box-shadow: 0 0 6px color-mix(in oklch, var(--success) 65%, transparent);
}
.pill-warning .pill-dot {
  background: var(--warning);
  box-shadow: 0 0 6px color-mix(in oklch, var(--warning) 65%, transparent);
}
.pill-danger .pill-dot {
  background: var(--danger);
  box-shadow: 0 0 6px color-mix(in oklch, var(--danger) 65%, transparent);
}
/* 统计带：1px gap + 容器底色透出发丝，得到杂志账页式分割网格（亮暗主题自动适配） */
.hero-stats {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 1px;
  background: var(--border-default);
  border-top: 1px solid var(--border-default);
}
.hero-stat {
  min-width: 0;
  padding: 20px 22px 18px;
  background: var(--bg-elevated);
  transition: background var(--duration-hover) var(--ease-out-expo);
}
.hero-stat:hover {
  background: var(--bg-subtle);
}
.stat-label {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
/* 轮询类指标的脉冲点 */
.stat-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--success);
  animation: pulse 2s infinite;
}
.stat-value {
  margin: 9px 0 0;
  font-size: 26px;
  font-weight: 600;
  line-height: 1.15;
  letter-spacing: -0.01em;
  font-feature-settings: 'tnum';
  color: var(--text-primary);
}
.hero-stat.t-accent .stat-value {
  color: var(--accent);
}
.hero-stat.t-success .stat-value {
  color: var(--success);
}
.hero-stat.t-warning .stat-value {
  color: var(--warning);
}
.hero-stat.t-danger .stat-value {
  color: var(--danger);
}
.stat-sub {
  margin: 7px 0 0;
  font-size: var(--text-xs);
  line-height: 1.4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--text-tertiary);
}
.stat-delta.up {
  color: var(--success);
}
.stat-delta.down {
  color: var(--danger);
}
@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}
.sk-line {
  border-radius: var(--radius-control);
  background: linear-gradient(90deg, var(--bg-subtle) 25%, var(--bg-canvas) 50%, var(--bg-subtle) 75%);
  background-size: 200% 100%;
  animation: shimmer 1.4s linear infinite;
}
.sk-chart {
  height: 22px;
  margin-top: var(--space-8);
}
/* 中等宽度：头部纵向堆叠，统计带两行铺 */
@media (max-width: 1280px) {
  .hero-head {
    flex-direction: column;
    gap: var(--space-4);
  }
  .hero-pills {
    justify-content: flex-start;
  }
  .hero-stats {
    grid-template-columns: repeat(3, 1fr);
  }
}
@media (max-width: 720px) {
  .hero-stats {
    grid-template-columns: repeat(2, 1fr);
  }
}
@keyframes shimmer {
  from {
    background-position: 100% 0;
  }
  to {
    background-position: -100% 0;
  }
}

/* ===== 图表区：通栏主视觉 + 三列榜单 ===== */
.hero-card {
  margin-bottom: var(--space-6);
}
.chart-grid.three {
  display: grid;
  grid-template-columns: 5fr 6fr 6fr;
  gap: var(--space-6);
  margin-bottom: var(--space-6);
}
/* ===== 卡片 hover：边框轻微染色 + 阴影加深（--tone-color 由模板 inline 指定，默认品牌靛） ===== */
.chart-card,
.panel-card {
  --tone-color: var(--accent);
  --el-card-border-color: var(--border-default);
  transition:
    border-color var(--duration-hover) var(--ease-out-expo),
    box-shadow var(--duration-hover) var(--ease-out-expo);
}
.chart-card:hover,
.panel-card:hover {
  --el-card-border-color: color-mix(in oklch, var(--tone-color) 35%, var(--border-default));
  box-shadow: var(--shadow-card-hover);
}
/* 环图中心总计数（pointer-events 穿透保留 hover tooltip） */
.donut-center {
  position: absolute;
  left: 50%;
  top: 42%;
  transform: translate(-50%, -50%);
  text-align: center;
  pointer-events: none;
}
.donut-num {
  margin: 0;
  font-size: 30px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--text-primary);
  font-feature-settings: 'tnum';
}
.donut-label {
  margin: 2px 0 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.chart-wrap {
  position: relative;
}
.chart {
  height: 320px;
}
.chart-lg {
  height: 360px;
}
.chart-sm {
  height: 280px;
}
/* 骨架/空态覆盖在常驻图表容器上（useChart onMounted 需要容器存在） */
.chart-mask,
.chart-empty {
  position: absolute;
  inset: 0;
  background: var(--bg-elevated);
}
.chart-mask {
  padding: 0 var(--space-4);
}
.chart-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-6);
}
.card-header-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.card-hint {
  font-size: var(--text-xs);
  font-weight: 400;
  color: var(--text-tertiary);
}
/* ===== 刷新状态 chip：轮询中绿点脉冲，暂停时置灰 ===== */
.refresh-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  padding: 4px 10px;
  border-radius: var(--radius-pill);
  background: var(--bg-subtle);
  font-size: var(--text-xs);
  color: var(--text-secondary);
  margin-right: var(--space-2);
}
.chip-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--success);
  animation: chip-pulse 2.4s var(--ease-out-expo) infinite;
}
.refresh-chip.paused .chip-dot {
  background: var(--text-tertiary);
  animation: none;
}
@keyframes chip-pulse {
  0% {
    box-shadow: 0 0 0 0 color-mix(in oklch, var(--success) 40%, transparent);
  }
  70%,
  100% {
    box-shadow: 0 0 0 6px transparent;
  }
}

/* ===== 错误告警列表：左红轨 + 浅红底，空态用对勾绿点 ===== */
/* 明细/错误两卡：弹性区负责吸收两侧内容的高度差，右卡不再用硬 min-height 撑高（消除左卡表格下方悬空） */
.table-grid .panel-card :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
}
.alert-body {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0; /* 允许按 max-height（左表实测高）封顶收缩 */
}
.alert-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  flex: 1;
  min-height: 0; /* 超出封顶高度时在列表内部滚动 */
  overflow-y: auto;
}
.alert-item {
  position: relative;
  padding: 10px 12px 10px 16px;
  border: 1px solid color-mix(in oklch, var(--danger) 20%, var(--border-default));
  border-radius: var(--radius-control);
  background: color-mix(in oklch, var(--danger) 4%, transparent);
}
.alert-item::before {
  content: '';
  position: absolute;
  left: 6px;
  top: 10px;
  bottom: 10px;
  width: 2px;
  border-radius: 2px;
  background: var(--danger);
}
.alert-head {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: var(--space-3);
}
.alert-service {
  font-size: var(--text-sm);
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.alert-count {
  font-size: var(--text-xs);
  color: var(--danger);
  white-space: nowrap;
}
.alert-msg {
  margin: 4px 0 0;
  font-size: var(--text-xs);
  color: var(--text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.alert-ok {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--space-2);
  flex: 1; /* 吸收卡片剩余高度，"全部正常"垂直居中 */
  min-height: 72px;
  font-size: var(--text-sm);
  color: var(--text-tertiary);
}
.ok-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--success);
}

.table-grid {
  display: grid;
  grid-template-columns: 55fr 45fr;
  gap: var(--space-6);
  /* 两卡等高（默认 stretch）；左表自然贴内容，右卡由 JS 实测左表高度封顶、超出内部滚动 */
}
/* 明细表数字列不换行（scoped 需穿透进 el-table 内部） */
.table-grid :deep(.el-table .cell) {
  white-space: nowrap;
}

/* ===== 响应式：设计区间下限附近改为单列堆叠 ===== */
@media (max-width: 1200px) {
  .chart-grid.three,
  .table-grid {
    grid-template-columns: 1fr;
  }
}
</style>
