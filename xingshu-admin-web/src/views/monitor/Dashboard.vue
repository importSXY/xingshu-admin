<script setup lang="ts">
/**
 * 仪表盘（§3.5 / §4.6 线框）
 * 浅色杂志式 hero 概览（顶部状态渐变条 + 状态文案/药丸 + 发丝线分割的 6 格大数字统计带，count-up 与 stagger 入场）、QPS+成功率双轴折线（10s 轮询）、服务健康度环图、耗时/调用量 TopN 条形（前三名奖牌标记）、错误摘要、实例健康清单
 * MonitorOverview 新形状：instances.{online,total,offline,disabled}、totalTools、serviceCount、totalCalls、hourCallCount、successRate、topTools、topErrors、servicesHealth、services
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Check, CopyDocument, InfoFilled, Refresh } from '@/components/icons'
import { ElMessage } from 'element-plus'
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
const servicesSubTone = computed<'success' | 'warning' | 'danger'>(() => {
  const h = overview.value?.servicesHealth
  if (!h) return 'success'
  return h.unhealthy > 0 ? 'danger' : h.warning > 0 ? 'warning' : 'success'
})
/* 后端 overview 未返回总失败数，用服务明细汇总 */
const totalFail = computed(() => (overview.value?.services ?? []).reduce((s, x) => s + (x.fail ?? 0), 0))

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

/* 成功率迷你走势（放在图表卡头部，替代被移除的第二条 Y 轴） */
const rateValues = computed(() => (overview.value?.qpsSeries ?? []).map((p) => p.successRate))
/** 迷你走势的 polyline 点串（60×18 viewBox） */
const rateSpark = computed(() => {
  const vals = rateValues.value
  if (vals.length < 2) return ''
  const min = Math.min(...vals)
  const span = Math.max(...vals) - min || 1
  return vals
    .map((v, i) => `${((i / (vals.length - 1)) * 60).toFixed(1)},${(18 - ((v - min) / span) * 18).toFixed(1)}`)
    .join(' ')
})

/* ---- 空库态：还没接入任何服务时，用「四步上手清单」替代空图表与空榜单 ---- */
const needsOnboarding = computed(() => {
  const o = overview.value
  return !!o && o.serviceCount === 0 && o.totalCalls === 0
})
/** 三张榜单各自是否有数据：只渲染有数据的卡，全空则合并成一条提示（不再并排三个"空框"） */
const rankedHasData = computed(() => [
  healthTotal.value > 0,
  topN.value.length > 0,
  callsTopN.value.length > 0
])
const cardsEmpty = computed(() => rankedHasData.value.every((has) => !has))
const visibleCards = computed(() => rankedHasData.value.filter(Boolean).length)
interface OnboardStep {
  title: string
  desc: string
  to: string
  done: boolean
}
const onboardSteps = computed<OnboardStep[]>(() => [
  { title: '添加网关实例', desc: '填写网关地址与凭据，星枢会按周期拉取生效服务清单', to: '/system/instance', done: instancesTotal.value > 0 },
  { title: '注册服务实例', desc: '把 MCP 服务纳管到网关，用于生成工具与产出统计', to: '/service/create', done: serviceTotal.value > 0 },
  { title: '发布工具', desc: '从服务端点导入，或按模板手工编写工具定义', to: '/tool', done: toolTotal.value > 0 },
  { title: '调试台试跑一次', desc: '发起一次 tools/call，确认链路、鉴权与日志都通了', to: '/debug', done: totalCalls.value > 0 }
])
const onboardDone = computed(() => onboardSteps.value.filter((s) => s.done).length)
const onboardPercent = computed(() => Math.round((onboardDone.value / onboardSteps.value.length) * 100))

/* 快速验证片段：给可直接复制的客户端配置，比空白图表更能让用户"上手" */
const quickstart = `{
  "mcpServers": {
    "xingshu": {
      "url": "http://<网关地址>/mcp",
      "headers": { "Authorization": "Bearer <API Key>" }
    }
  }
}`
async function copyQuickstart() {
  try {
    await navigator.clipboard.writeText(quickstart)
    ElMessage.success('已复制配置片段')
  } catch {
    ElMessage.warning('浏览器不允许写入剪贴板，请手动选择复制')
  }
}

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

const dInstances = useCountUp(instancesOnline)
const dServices = useCountUp(serviceTotal)
const dTools = useCountUp(toolTotal)
const dCalls = useCountUp(callCount1h)
const dTotalCalls = useCountUp(totalCalls)
const dRate = useCountUp(successRate)

/* ---- 调用量 & 成功率折线 ---- */
const series = computed(() => overview.value?.qpsSeries ?? [])
/**
 * 每个 5 分钟桶的调用次数。
 * 不能用 qps 判断空态：后端 qps = round2(calls / 300)，1 次调用算出 0.0033 → 0.00，
 * "有调用"会被判成"没调用"（空态面板 + 图表整块消失）。calls 是原始次数，才有分辨力。
 */
const bucketCalls = computed(() => series.value.map((p) => p.calls ?? Math.round((p.qps ?? 0) * 300)))
const trafficPeak = computed(() => bucketCalls.value.reduce((max, v) => Math.max(max, v), 0))
/** 有流量 = 桶里有调用 或 近一小时调用量 > 0（快照差分口径，两边互为兜底） */
const hasTraffic = computed(() => trafficPeak.value > 0 || callCount1h.value > 0)
/* 有效桶数：5 分钟粒度共 12 桶。只有零星几个桶有数时，折线没有形状，
 * 画出来是一张"贴着底的网格 + 三根尖刺"，比不画更误导 —— 降级为文字说明。 */
const activeBuckets = computed(() => bucketCalls.value.filter((v) => v > 0).length)
const sparseSeries = computed(() => hasTraffic.value && activeBuckets.value < 4)

interface TipParam {
  seriesName?: string
  name?: string
  value?: number | string
  marker?: string
  dataIndex?: number
}
/** 单轴 tooltip：主行调用次数，副行补成功率（成功率不再单独占一条 Y 轴） */
function axisTip(params: unknown): string {
  const list = (Array.isArray(params) ? params : [params]) as TipParam[]
  const first = list[0]
  if (!first) return ''
  const i = first.dataIndex ?? 0
  const point = series.value[i]
  const head = first.name
    ? `<div style="color:${chartPalette().textTertiary};margin-bottom:2px">${first.name}</div>`
    : ''
  const callRow = `${first.marker ?? ''}调用&nbsp;&nbsp;<b style="font-family:var(--font-mono)">${formatNumber(Number(first.value))}</b> 次`
  const rateRow = point
    ? `<span style="color:${chartPalette().textTertiary}">成功率&nbsp;&nbsp;<b style="font-family:var(--font-mono);color:${chartPalette().success}">${point.successRate.toFixed(2)}%</b></span>`
    : ''
  return [head, callRow, rateRow].filter(Boolean).join('<br/>')
}

const { host: qpsHost } = useChart(
  () => {
    const p = chartPalette()
    return {
      grid: { ...chartGrid, left: 4, right: 8, top: 16, bottom: 4, containLabel: true },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'line', lineStyle: { color: p.border } },
        formatter: axisTip,
        ...chartTooltip()
      },
      /* 单轴单序列：成功率的百分比轴会把百分数压成一条贴底的直线，读数不可信；
         它改为卡片头部的大数字 + 迷你走势显示 */
      legend: { show: false },
      xAxis: {
        type: 'category',
        data: series.value.map((x) => x.time),
        ...chartAxis(),
        splitLine: { show: false },
        boundaryGap: false
      },
      yAxis: {
        type: 'value',
        /* 调用次数是整数，别再出现 0.5 次这种刻度 */
        minInterval: 1,
        ...chartAxis(),
        splitLine: { lineStyle: { color: p.bgSubtle, type: 'dashed' } }
      },
      series: [
        {
          name: '调用量',
          type: 'line',
          /* 计数数据不做平滑：贝塞尔会在 0 附近画出不存在的起伏 */
          smooth: false,
          symbol: 'none',
          data: bucketCalls.value,
          lineStyle: { color: p.accent, width: 2 },
          areaStyle: {
            color: {
              type: 'linear' as const,
              x: 0,
              y: 0,
              x2: 0,
              y2: 1,
              colorStops: [
                { offset: 0, color: hexAlpha(p.accent, 0.22) },
                { offset: 1, color: hexAlpha(p.accent, 0.02) }
              ]
            }
          }
        }
      ]
    }
  },
  [series]
)

/* 运行时注册名 {service}_tools_{tool} 前缀折叠，图表轴标签用短名 */
const shortToolName = (n: string) => (n.includes('_tools_') ? n.split('_tools_')[1] : n)
/* 榜单轴标签保持纯文本：奖牌 emoji 在不同系统上字重/基线不一致，反而破坏对齐 */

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
        axisLabel: { ...chartAxis().axisLabel, width: 120, overflow: 'truncate' as const }
      },
      series: [
        {
          type: 'bar',
          data: topN.value.map((t) => t.avgLatencyMs),
          barWidth: 14,
          /* 耗时条用主色的浅调：耗时是"次要读数"，不是告警；
             上一版用琥珀黄，与调用量图的墨蓝并列时会被误读成"黄的这批有问题" */
          itemStyle: { borderRadius: [0, 4, 4, 0], color: hexAlpha(p.accent, 0.55) },
          label: {
            show: true,
            position: 'right' as const,
            color: p.textSecondary,
            fontFamily: 'Geist Mono, monospace',
            fontSize: 12,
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
/** 环的"主情绪"：决定卡片 hover 描边色，与环内占比最多的那一类对齐 */
const healthMood = computed<'success' | 'warning' | 'danger'>(() => {
  const h = health.value
  if (!h) return 'success'
  if (h.unhealthy > 0) return 'danger'
  if (h.warning > 0) return 'warning'
  return 'success'
})
/* 环心数字必须与环同语义：有异常就报异常数，全健康才退回服务总数。
 * 否则"全红环 + 中心 1 服务总数"会被读成"只有 1 个问题"，或反过来读成"1 个服务都异常"。 */
const donutFocus = computed<{ num: number; label: string; tone: 'success' | 'warning' | 'danger' }>(() => {
  const h = health.value
  if (!h) return { num: 0, label: '服务总数', tone: 'success' }
  if (h.unhealthy > 0) return { num: h.unhealthy, label: '个服务异常', tone: 'danger' }
  if (h.warning > 0) return { num: h.warning, label: '个服务告警', tone: 'warning' }
  return { num: healthTotal.value, label: '个服务运行正常', tone: 'success' }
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
        axisLabel: { ...chartAxis().axisLabel, width: 120, overflow: 'truncate' as const }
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
            fontSize: 12,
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
        <el-button type="primary" :icon="Refresh" :loading="refreshing" @click="onRefresh">刷新</el-button>
        <span class="header-switches">
          <el-switch
            :model-value="!paused"
            size="small"
            active-text="自动刷新"
            :aria-label="paused ? '自动刷新已关闭，打开后每 10 秒刷新' : '自动刷新已开启，关闭后停止轮询'"
            @update:model-value="(v: boolean | string | number) => (paused = !v)"
          />
        </span>
      </template>
    </PageHeader>

    <!-- 异常提示条：只在真有异常时出现，一行收口。红色留给真故障，不再用整块红面板 -->
    <div v-if="overview && heroIssues.length" class="status-note" :class="`is-${heroMood}`">
      <el-icon class="status-note-icon"><InfoFilled /></el-icon>
      <strong class="status-note-title">{{ heroTitle }}</strong>
      <span class="status-note-items">
        {{ heroIssues.slice(0, 2).map((i) => i.text).join(' · ') }}
        <template v-if="heroIssues.length > 2"> · 等 {{ heroIssues.length }} 项</template>
      </span>
      <router-link to="/system/instance" class="status-note-link">查看实例</router-link>
    </div>

    <!-- 指标带：3 个主指标（回答"现在健康吗 / 多少量"）+ 3 个次级元信息。
         副文案只在异常时出现，正常态不重复"全部在线""无失败调用"这类零信息 -->
    <section v-if="overview" class="stat-band">
      <div class="stat-primary">
        <div class="stat-cell">
          <span class="stat-label">实例在线</span>
          <span class="stat-value mono" :class="instancesTone === 'danger' ? 'is-danger' : ''">
            {{ Math.round(dInstances) }}<i class="stat-of">/{{ instancesTotal }}</i>
          </span>
          <span v-if="instancesTone === 'danger'" class="stat-sub is-danger">{{ instancesSub }}</span>
        </div>
        <div class="stat-cell">
          <span class="stat-label">成功率</span>
          <span class="stat-value mono" :class="rateTone === 'success' ? '' : `is-${rateTone}`">
            {{ dRate.toFixed(1) }}<i class="stat-of">%</i>
          </span>
          <span class="stat-sub">平均耗时 {{ latencyText(overview.avgLatencyMs) }}</span>
        </div>
        <div class="stat-cell">
          <span class="stat-label">1h 调用量</span>
          <span class="stat-value mono">{{ abbrNumber(Math.round(dCalls)) }}</span>
          <span v-if="totalFail" class="stat-sub is-danger">失败 {{ formatNumber(totalFail) }} 次</span>
        </div>
      </div>
      <div class="stat-secondary">
        <div class="meta-row"><span class="meta-label">服务</span><b class="meta-value mono">{{ formatNumber(Math.round(dServices)) }}</b></div>
        <div class="meta-row"><span class="meta-label">工具</span><b class="meta-value mono">{{ formatNumber(Math.round(dTools)) }}</b></div>
        <div class="meta-row"><span class="meta-label">累计调用</span><b class="meta-value mono">{{ abbrNumber(Math.round(dTotalCalls)) }}</b></div>
      </div>
    </section>
    <!-- 首屏骨架：结构对齐指标带，避免数据到达时跳高（§4.7 不用全屏遮罩） -->
    <section v-if="!overview" class="stat-band" aria-busy="true">
      <div class="stat-primary">
        <div v-for="i in 3" :key="i" class="stat-cell">
          <div class="sk-line" style="width: 52px; height: 12px"></div>
          <div class="sk-line" style="width: 78px; height: 24px; margin-top: 12px"></div>
        </div>
      </div>
      <div class="stat-secondary">
        <div v-for="i in 3" :key="`m${i}`" class="meta-row">
          <div class="sk-line" style="width: 40px; height: 12px"></div>
          <div class="sk-line" style="width: 44px; height: 12px"></div>
        </div>
      </div>
    </section>

    <!-- 空库态：没有服务也没有调用时，用「四步上手 + 可复制配置」替代空图表与三张空卡 -->
    <section v-if="needsOnboarding" class="onboard">
      <div class="onboard-main">
        <header class="onboard-head">
          <h2 class="onboard-title">开始使用星枢</h2>
          <p class="onboard-sub">完成下面 4 步，这里会显示实时调用量、延迟与健康度</p>
        </header>
        <div class="onboard-progress" role="img" :aria-label="`已完成 ${onboardDone} / ${onboardSteps.length} 步`">
          <span class="onboard-progress-bar" :style="{ width: `${onboardPercent}%` }"></span>
        </div>
        <p class="onboard-count">已完成 {{ onboardDone }} / {{ onboardSteps.length }} 步</p>
        <ol class="onboard-steps">
          <li v-for="(s, i) in onboardSteps" :key="s.title" class="onboard-step" :class="{ done: s.done }">
            <span class="step-index" aria-hidden="true">
              <el-icon v-if="s.done"><Check /></el-icon>
              <template v-else>{{ i + 1 }}</template>
            </span>
            <div class="step-body">
              <p class="step-title">{{ s.title }}</p>
              <p class="step-desc">{{ s.desc }}</p>
            </div>
            <router-link :to="s.to" class="step-action">{{ s.done ? '已完成' : '去处理' }}</router-link>
          </li>
        </ol>
      </div>
      <aside class="onboard-side">
        <h3 class="side-title">快速验证</h3>
        <p class="side-desc">把实例地址填进任意 MCP 客户端，即可看到工具列表。</p>
        <pre class="side-code mono">{{ quickstart }}</pre>
        <el-button :icon="CopyDocument" @click="copyQuickstart">复制配置</el-button>
      </aside>
    </section>

    <template v-else>
    <!-- 有流量：QPS 主图；加载中：骨架。零流量走下面的"下一步"面板，不再挂一张空图表卡 -->
    <el-card
      v-if="hasTraffic || loading"
      shadow="never"
      class="chart-card hero-card"
      style="--tone-color: var(--accent)"
    >
      <template #header>
        <div class="card-header-row">
          <div class="card-title-group">
            <h3 class="card-title">调用量</h3>
            <p class="card-hint">近 1 小时 · 5 分钟粒度</p>
          </div>
          <!-- 成功率从第二条 Y 轴搬到这里：大数字给结论，迷你走势给趋势 -->
          <div v-if="hasTraffic" class="chart-kpi">
            <span class="kpi-label">成功率</span>
            <strong class="kpi-value mono">{{ dRate.toFixed(1) }}%</strong>
            <svg v-if="rateSpark" class="kpi-spark" viewBox="0 0 60 18" width="60" height="18" aria-hidden="true">
              <polyline :points="rateSpark" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
            </svg>
          </div>
        </div>
      </template>
      <div class="chart-wrap">
        <!-- 稀疏时保留容器尺寸（ECharts 已按此初始化），只把图形淡出，避免 resize 拿到 0 宽高 -->
        <div :class="{ 'is-dimmed': sparseSeries }" ref="qpsHost" class="chart chart-lg"></div>
        <div v-if="!hasTraffic" class="chart-mask">
          <div class="sk-line sk-chart" style="width: 92%"></div>
          <div class="sk-line sk-chart" style="width: 66%"></div>
          <div class="sk-line sk-chart" style="width: 80%"></div>
        </div>
        <div v-else-if="sparseSeries" class="chart-note">
          <p class="note-title">样本太少，画不出曲线</p>
          <p class="note-desc">近 1 小时只有 {{ activeBuckets }} / {{ series.length }} 个时段有调用，满 4 个时段后恢复趋势图</p>
        </div>
      </div>
    </el-card>

    <!-- 已配置但零流量：这是页面唯一缺的"下一步"，给动作而不是四个空框 -->
    <section v-else class="idle-panel">
      <div class="idle-lead">
        <p class="idle-eyebrow">已就绪 · 暂无流量</p>
        <h3 class="idle-title">等第一次工具调用</h3>
        <p class="idle-desc">
          {{ serviceTotal }} 个服务、{{ toolTotal }} 个工具、{{ instancesOnline }}/{{ instancesTotal }} 个实例在线，近 1
          小时没有任何调用。产生流量后，QPS 曲线、服务健康度与耗时排行会出现在这里。
        </p>
      </div>
      <div class="idle-actions">
        <el-button type="primary" @click="router.push('/debug')">去调试台试跑</el-button>
        <el-button :icon="CopyDocument" @click="copyQuickstart">复制 MCP 配置</el-button>
      </div>
    </section>

    <!-- 榜单：只渲染有数据的卡（3 张时 5:6:6，缺项时自动等分，不留空格子） -->
    <div v-if="!cardsEmpty" class="chart-grid" :class="`cols-${visibleCards}`">
      <el-card v-if="healthTotal" shadow="never" class="chart-card" :style="{ '--tone-color': `var(--${healthMood})` }">
        <template #header>
          <div class="card-header-row">
            <span>服务健康度</span>
            <span class="card-hint">近 1 小时按成功率分桶</span>
          </div>
        </template>
        <div class="chart-wrap">
          <div ref="healthHost" class="chart chart-sm"></div>
          <div class="donut-center">
            <p class="donut-num mono" :class="`is-${donutFocus.tone}`">{{ donutFocus.num }}</p>
            <p class="donut-label">{{ donutFocus.label }}</p>
          </div>
        </div>
      </el-card>
      <el-card v-if="topN.length" shadow="never" class="chart-card" style="--tone-color: var(--accent)">
        <template #header>
          <div class="card-header-row">
            <span>耗时 TopN 工具</span>
            <span class="card-hint">按平均耗时排序 · 前 10</span>
          </div>
        </template>
        <div class="chart-wrap">
          <div ref="topNHost" class="chart chart-sm"></div>
        </div>
      </el-card>
      <el-card v-if="callsTopN.length" shadow="never" class="chart-card" style="--tone-color: var(--accent)">
        <template #header>
          <div class="card-header-row">
            <span>调用量 TopN 工具</span>
            <span class="card-hint">按近 1 小时累计调用 · 前 10</span>
          </div>
        </template>
        <div class="chart-wrap">
          <div ref="callsHost" class="chart chart-sm"></div>
        </div>
      </el-card>
    </div>

    <!-- 明细与错误 -->
    <div class="table-grid">
      <el-card shadow="never" class="panel-card" style="--tone-color: var(--accent)">
        <template #header>
          <div class="card-header-row">
            <span>服务/工具实时明细</span>
            <!-- 紧凑档只影响表格行高，放回它真正作用的表头，不再占用页面级工具条 -->
            <el-switch
              :model-value="app.tableDensity === 'compact'"
              size="small"
              active-text="紧凑"
              @update:model-value="(v: boolean | string | number) => app.setTableDensity(v ? 'compact' : 'comfortable')"
            />
          </div>
        </template>
        <el-table ref="detailTableRef" :data="serviceRows" v-loading="loading" @row-click="goService">
          <!-- 首列吸收容器剩余宽度：单行数据时右侧不再空出一块 -->
          <el-table-column label="服务" prop="service" min-width="220">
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
    </template>
  </div>
</template>

<style scoped>
/* ===== 状态提示条：只在异常时出现，一行收口（整块红色面板留给真故障） ===== */
.status-note {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-4);
  padding: 9px var(--space-4);
  border-radius: var(--radius-control);
  border: 1px solid var(--border-default);
  background: var(--bg-elevated);
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
.status-note.is-warn {
  border-color: color-mix(in oklch, var(--warning) 34%, var(--border-default));
}
.status-note.is-bad {
  border-color: color-mix(in oklch, var(--danger) 34%, var(--border-default));
}
.status-note-icon {
  flex: 0 0 auto;
  font-size: 15px;
}
.is-warn .status-note-icon {
  color: var(--warning-text);
}
.is-bad .status-note-icon {
  color: var(--danger-text);
}
.status-note-title {
  flex: 0 0 auto;
  font-weight: 600;
  color: var(--text-primary);
}
.status-note-items {
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.status-note-link {
  flex: 0 0 auto;
  margin-left: auto;
  font-size: var(--text-xs);
  color: var(--accent-text);
  text-decoration: none;
}
.status-note-link:hover {
  text-decoration: underline;
}

/* ===== 指标带：3 主 + 3 次，发丝线分组，主次靠字号拉开 ===== */
.stat-band {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--space-6);
  align-items: center;
  margin-bottom: var(--space-6);
  padding: var(--space-5) var(--space-6);
  border-radius: var(--radius-card);
  border: 1px solid var(--border-default);
  background: var(--bg-elevated);
}
.stat-primary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-5);
  min-width: 0;
}
.stat-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}
/* 三个主指标之间立发丝竖线：从"三个孤立的数字"变成"一块仪表读板" */
.stat-cell + .stat-cell {
  padding-left: var(--space-5);
  border-left: 1px solid var(--border-default);
}
.stat-of {
  margin-left: 1px;
  font-size: 15px;
  font-style: normal;
  font-weight: 500;
  color: var(--text-tertiary);
}
/* 次级元信息：三行之间给足行距，标签用 12px 灰、数值用 13px 深，
 * 让"服务 / 工具 / 累计调用"读成一张小表，而不是三行贴在一起的字 */
.stat-secondary {
  display: flex;
  flex-direction: column;
  gap: 7px;
  min-width: 156px;
  padding-left: var(--space-5);
  border-left: 1px solid var(--border-default);
}
.meta-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-4);
}
.meta-label {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.meta-value {
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--text-primary);
}

/* ===== 空库态：四步上手清单 + 可复制配置 ===== */
.onboard {
  display: grid;
  grid-template-columns: minmax(0, 1.55fr) minmax(0, 1fr);
  gap: var(--space-6);
  margin-bottom: var(--space-6);
}
.onboard-main,
.onboard-side {
  padding: var(--space-6);
  border-radius: var(--radius-card);
  border: 1px solid var(--border-default);
  background: var(--bg-elevated);
}
.onboard-head {
  margin-bottom: var(--space-4);
}
.onboard-title {
  margin: 0;
  font-size: var(--text-lg);
  font-weight: 600;
  color: var(--text-primary);
}
.onboard-sub {
  margin: 6px 0 0;
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
.onboard-progress {
  height: 4px;
  border-radius: 999px;
  background: var(--bg-subtle);
  overflow: hidden;
}
.onboard-progress-bar {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--accent);
  transition: width var(--duration-page) var(--ease-out-expo);
}
.onboard-count {
  margin: 8px 0 var(--space-4);
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.onboard-steps {
  display: flex;
  flex-direction: column;
  margin: 0;
  padding: 0;
  list-style: none;
}
.onboard-step {
  display: flex;
  align-items: flex-start;
  gap: var(--space-3);
  padding: var(--space-4) 0;
  border-top: 1px solid var(--border-default);
}
.onboard-step:first-child {
  padding-top: 0;
  border-top: 0;
}
.step-index {
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  border: 1px solid var(--border-default);
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--text-tertiary);
}
.onboard-step.done .step-index {
  border-color: transparent;
  background: color-mix(in oklch, var(--success) 16%, transparent);
  color: var(--success-text);
}
.step-body {
  flex: 1 1 auto;
  min-width: 0;
}
.step-title {
  margin: 0;
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--text-primary);
}
.step-desc {
  margin: 3px 0 0;
  font-size: var(--text-xs);
  line-height: 1.5;
  color: var(--text-tertiary);
}
.step-action {
  flex: 0 0 auto;
  align-self: center;
  font-size: var(--text-xs);
  color: var(--accent-text);
  text-decoration: none;
}
.onboard-step.done .step-action {
  color: var(--text-tertiary);
}
.step-action:hover {
  text-decoration: underline;
}
.side-title {
  margin: 0;
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--text-primary);
}
.side-desc {
  margin: 6px 0 var(--space-3);
  font-size: var(--text-xs);
  line-height: 1.5;
  color: var(--text-tertiary);
}
.side-code {
  margin: 0 0 var(--space-4);
  padding: var(--space-3);
  border-radius: var(--radius-control);
  background: var(--bg-subtle);
  font-size: var(--text-xs);
  line-height: 1.6;
  color: var(--text-secondary);
  overflow-x: auto;
  white-space: pre;
}

/* ===== 图表卡头部：标题组 + 成功率 KPI（原第二条 Y 轴） ===== */
.card-title-group {
  display: flex;
  align-items: baseline;
  gap: var(--space-3);
  min-width: 0;
}
.card-title {
  margin: 0;
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--text-primary);
}
.chart-kpi {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.kpi-label {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.kpi-value {
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--text-primary);
}
.kpi-spark {
  color: var(--accent-text);
  opacity: 0.85;
}

/* ===== 已配置但零流量：一条"下一步"，代替整排空图表卡 ===== */
.idle-panel {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-6);
  margin-bottom: var(--space-6);
  padding: var(--space-5) var(--space-6);
  background: var(--bg-elevated);
  border: 1px solid var(--border-default);
  /* 左缘一道品牌色：整页唯一的彩色锚点，指向"下一步" */
  border-left: 2px solid var(--accent);
  border-radius: var(--radius-card);
}
.idle-lead {
  min-width: 0;
}
.idle-eyebrow {
  margin: 0 0 4px;
  font-size: var(--text-xs);
  letter-spacing: 0.02em;
  color: var(--text-tertiary);
}
.idle-title {
  margin: 0;
  font-size: var(--text-base);
  font-weight: 600;
  color: var(--text-primary);
}
.idle-desc {
  margin: 6px 0 0;
  max-width: 62ch;
  font-size: var(--text-sm);
  line-height: 1.65;
  color: var(--text-secondary);
}
.idle-actions {
  display: flex;
  flex: 0 0 auto;
  gap: var(--space-3);
}
.header-switches {
  display: inline-flex;
  align-items: center;
  gap: var(--space-4);
}
.header-switches :deep(.el-switch__label) {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
/* 指标文字：标签 12px 中级灰，数值 28px 等宽数字，副文案只在有信息时出现 */
.stat-label {
  font-size: var(--text-xs);
  line-height: 1.2;
  letter-spacing: 0.02em;
  color: var(--text-tertiary);
}
.stat-value {
  font-size: 28px;
  font-weight: 600;
  line-height: 1.05;
  letter-spacing: -0.015em;
  font-feature-settings: 'tnum';
  color: var(--text-primary);
}
.stat-value.is-danger {
  color: var(--danger-text);
}
.stat-value.is-warning {
  color: var(--warning-text);
}
.stat-sub {
  font-size: var(--text-xs);
  line-height: 1.4;
  color: var(--text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.stat-sub.is-danger {
  color: var(--danger-text);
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
/* 窄屏：指标带的次级信息换行成横排，上手清单改单列 */
@media (max-width: 1024px) {
  .stat-band {
    grid-template-columns: minmax(0, 1fr);
    align-items: stretch;
  }
  .stat-secondary {
    flex-direction: row;
    gap: var(--space-6);
    padding: var(--space-4) 0 0;
    border-top: 1px solid var(--border-default);
    border-left: 0;
  }
  .meta-row {
    flex: 1 1 0;
  }
  .onboard {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 720px) {
  .stat-primary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: var(--space-4);
  }
  /* 第 3 格换行到行首，去掉会悬在左边缘的竖线 */
  .stat-primary .stat-cell:nth-child(3) {
    padding-left: 0;
    border-left: 0;
  }
  /* 极窄时提示条只留结论，病灶明细让位给"查看实例" */
  .status-note-items {
    display: none;
  }
  .idle-panel {
    flex-direction: column;
    align-items: stretch;
  }
  .idle-actions {
    flex-wrap: wrap;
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
.chart-grid {
  display: grid;
  gap: var(--space-6);
  margin-bottom: var(--space-6);
}
/* 3 张时环图窄一档；缺项时改等分，不留空格子 */
.chart-grid.cols-3 {
  grid-template-columns: 5fr 6fr 6fr;
}
.chart-grid.cols-2 {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.chart-grid.cols-1 {
  grid-template-columns: minmax(0, 1fr);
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
/* 环心数字随环的情绪上色：异常红、告警黄，正常态保持中性（不抢视觉） */
.donut-num.is-danger {
  color: var(--danger-text);
}
.donut-num.is-warning {
  color: var(--warning-text);
}
.donut-label {
  margin: 2px 0 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.chart-wrap {
  position: relative;
  /* 空态覆盖层是 absolute，容器塌成 0 高就会什么都看不到 */
  min-height: 200px;
}
.chart {
  height: 280px;
}
.chart-lg {
  height: 200px;
}
/* 稀疏数据的文字降级：盖在淡出的图表上，保持卡片高度不塌 */
.chart.is-dimmed {
  opacity: 0;
  pointer-events: none;
}
.chart-note {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  text-align: center;
}
.note-title {
  margin: 0;
  font-size: var(--text-sm);
  font-weight: 500;
  color: var(--text-secondary);
}
.note-desc {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.chart-sm {
  height: 220px;
}
/* 骨架覆盖在常驻图表容器上（useChart onMounted 需要容器存在） */
.chart-mask {
  position: absolute;
  inset: 0;
  padding: 0 var(--space-4);
  background: var(--bg-elevated);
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
/* 刷新状态不再是第三个"色块"：去掉药片底色，退成刷新按钮左侧的一行旁注，
 * 让"17:22 · 刷新 · 自动"在视觉上读成一条控制线而不是三件并排的东西 */
.refresh-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
  white-space: nowrap;
}
.refresh-chip .mono {
  font-size: var(--text-xs);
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
  flex: 1;
  min-height: 0; /* 超出封顶高度时在列表内部滚动 */
  overflow-y: auto;
}
/* 每条错误是一行"病灶"，不是一张红色告警卡：
 * 浅红底 + 红边框堆起来会把一张普通列表变成一面红旗，信息密度反而很低。 */
.alert-item {
  position: relative;
  padding: var(--space-3) 0 var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--border-default);
}
.alert-item:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}
.alert-item::before {
  content: '';
  position: absolute;
  left: 0;
  top: 17px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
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
  color: var(--danger-text);
  white-space: nowrap;
}
.alert-msg {
  margin: 4px 0 0;
  font-size: var(--text-xs);
  color: var(--text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 1;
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
