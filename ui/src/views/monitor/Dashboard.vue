<script setup lang="ts">
/**
 * 仪表盘（§3.5 / §4.6 线框）
 * 浅色杂志式 hero 概览（顶部状态渐变条 + 状态文案/药丸 + 发丝线分割的 6 格大数字统计带，count-up 与 stagger 入场）、QPS+成功率双轴折线（10s 轮询）、服务健康度环图、耗时/调用量 TopN 条形（前三名奖牌标记）、错误摘要、实例健康清单
 * MonitorOverview 新形状：instances.{online,total,offline,disabled}、totalTools、serviceCount、totalCalls、hourCallCount、successRate、topTools、topErrors、servicesHealth、services
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Check, CopyDocument, Refresh } from '@/components/icons'
import { ElMessage } from 'element-plus'
import { monitorApi } from '@/api/monitor'
import { aiApi, type AiSuggestionStats } from '@/api/ai'
import { useAppStore } from '@/stores/app'
import { useChart, useCountUp, chartPalette, chartGrid, chartAxis, chartTooltip, hexAlpha } from '@/utils/chart'
import { copyText as copyToClipboard } from '@/utils/clipboard'
import { abbrNumber, formatNumber, latencyText, percent, timeText } from '@/utils/format'
import type { InstanceMetrics, MonitorOverview } from '@/types'

const router = useRouter()
const app = useAppStore()

/** AI 采纳率：低频数据，只在进入页面时取一次，不参与 10s 轮询 */
const aiStats = ref<AiSuggestionStats | null>(null)
async function loadAiStats() {
  if (!app.aiAvailable) return
  try {
    const stats = await aiApi.suggestionStats(30)
    aiStats.value = stats.available && stats.total > 0 ? stats : null
  } catch {
    /* 统计不可用不影响仪表盘 */
  }
}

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
  void loadAiStats()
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
/** 近 1h 失败数与调用量同源（调用明细），失败率必须用同一窗口，不能拿累计失败数去除 1h 调用量 */
const hourFail = computed(() => overview.value?.hourFailCount ?? 0)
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
function sparkOf(vals: number[], h = 18, w = 60) {
  if (vals.length < 2) return ''
  const min = Math.min(...vals)
  const span = Math.max(...vals) - min || 1
  return vals
    .map((v, i) => `${((i / (vals.length - 1)) * w).toFixed(1)},${(h - ((v - min) / span) * h).toFixed(1)}`)
    .join(' ')
}
const rateSpark = computed(() => sparkOf(rateValues.value))
const callsSpark = computed(() => sparkOf(bucketCalls.value))
const latencySpark = computed(() => sparkOf((overview.value?.services ?? []).map((s) => s.avgLatencyMs)))

/* ---- 空库态：还没接入任何服务时，用「四步上手清单」替代空图表与空榜单 ---- */
const needsOnboarding = computed(() => {
  const o = overview.value
  return !!o && o.serviceCount === 0 && o.totalCalls === 0
})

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
  if (await copyToClipboard(quickstart)) {
    ElMessage.success('已复制配置片段')
  } else {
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
/** 有流量 = 桶里有调用 或 近一小时调用量 > 0（明细与快照差分口径，两边互为兜底） */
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

/* 环形图用纯 SVG（原型是圆环 + 右侧分桶条），比例自己算，不引 echarts */
const healthPct = computed(() =>
  healthTotal.value ? Math.round(((health.value?.healthy ?? 0) / healthTotal.value) * 100) : 0
)
const healthRows = computed(() => {
  const h = health.value
  const total = healthTotal.value || 1
  return [
    { label: '健康', n: h?.healthy ?? 0, pct: ((h?.healthy ?? 0) / total) * 100, cls: 'ok' },
    { label: '告警', n: h?.warning ?? 0, pct: ((h?.warning ?? 0) / total) * 100, cls: 'warn' },
    { label: '异常', n: h?.unhealthy ?? 0, pct: ((h?.unhealthy ?? 0) / total) * 100, cls: 'bad' }
  ]
})
/* 环：C = 2πr，r=52 → 326.7；健康段与告警段依次接续 */
const RING_C = 2 * Math.PI * 52
const ringHealthy = computed(() => ((health.value?.healthy ?? 0) / (healthTotal.value || 1)) * RING_C)
const ringWarning = computed(() => ((health.value?.warning ?? 0) / (healthTotal.value || 1)) * RING_C)

/* ---- 调用量 TopN 工具（topTools 按 total 排序，右卡条形列表用） ---- */

/* 右卡条形列表：Top5 + 以最大值为基准的宽度 */
const callsTop = computed(() => {
  const list = [...(overview.value?.topTools ?? [])].sort((a, b) => b.total - a.total).slice(0, 5)
  const max = list[0]?.total || 1
  return list.map((t) => ({ name: shortToolName(t.toolName), full: t.toolName, total: t.total, pct: (t.total / max) * 100 }))
})
/** 峰值耗时归属哪个工具：给「峰值耗时」格补上下文 */
const slowestTool = computed(() => {
  const t = [...(overview.value?.topTools ?? [])].sort((a, b) => b.avgLatencyMs - a.avgLatencyMs)[0]
  return t ? shortToolName(t.toolName) : '--'
})

/* ---- 表格数据 ---- */
const serviceRows = computed(() => [...(overview.value?.services ?? [])].sort((a, b) => b.calls - a.calls))
const errorRows = computed(() => overview.value?.topErrors ?? [])

/* ---- 顶部异常条：第一个不可达实例 + 连续失败次数（原型形态） ---- */
const offlineIns = computed(() => instances.value.filter((i) => i.status !== 'ONLINE'))
const alertInst = computed(() => offlineIns.value[0])
const instanceList = computed(() => instances.value)

/** 成功率条的颜色分档：≥99.9 绿，≥98 琥珀，其余红 */
function sbarTone(rate: number) {
  return rate >= 99.9 ? 'ok' : rate >= 98 ? 'warn' : 'bad'
}

function goService(row: { service: string }) {
  router.push(`/monitor/service/${encodeURIComponent(row.service)}`)
}
</script>

<template>
  <div class="console">
    <!-- 异常条：只在真有实例不可达时出现，点名词条 + 连续失败 + 最近错误 -->
    <div v-if="alertInst" class="alert">
      <span class="d"></span>
      <b>{{ alertInst.name }} 不可达</b>
      <em>
        连续失败 {{ alertInst.consecutiveFailures ?? 0 }} 次 · 最近轮询 {{ timeText(alertInst.lastSuccessTime) }}
        <template v-if="alertInst.lastError"> · {{ alertInst.lastError }}</template>
      </em>
      <router-link to="/system/instance">查看实例 →</router-link>
    </div>

    <div class="head">
      <div>
        <h1>仪表盘</h1>
        <div class="sub">
          网关集群实时运行指标 · {{ instancesTotal }} 个实例聚合，10 秒轮询<template v-if="lastRefresh">
            · 最近刷新 {{ timeText(lastRefresh) }}</template
          >
        </div>
      </div>
      <div class="acts">
        <div class="seg">
          <button type="button" :class="{ on: !paused }" @click="paused = false">自动刷新</button>
          <button type="button" :class="{ on: paused }" @click="paused = true">已暂停</button>
        </div>
        <button class="btn" type="button" :disabled="refreshing" @click="onRefresh">
          {{ refreshing ? '刷新中…' : '刷新' }}
        </button>
        <button class="btn pri" type="button" @click="router.push('/service/create')">新建服务</button>
      </div>
    </div>

    <!-- AI 建议采纳带：只在真有建议且 AI 可用时出现，避免空态占位 -->
    <div v-if="aiStats" class="ai-strip">
      <span class="k">AI 建议</span>
      <span class="v">{{ aiStats.applied }} / {{ aiStats.total }}</span>
      <span class="dim">已采纳 · 近 {{ aiStats.days }} 天采纳率 {{ Math.round(aiStats.adoptionRate * 100) }}%</span>
      <span v-if="aiStats.pending" class="dim">· {{ aiStats.pending }} 条待处理</span>
    </div>

    <!-- 指标带：4 格，单位紧跟数值，副文案给上下文 -->
    <div v-if="overview" class="metrics">
      <div class="metric">
        <div class="lb">实例在线<span>{{ instancesOnline }} / {{ instancesTotal }}</span></div>
        <div class="val">{{ instancesOnline }}<small>个</small></div>
        <div class="ft">{{ instancesSub }}</div>
        <div class="spark">
          <i v-for="ins in instanceList" :key="ins.id" :class="ins.status === 'ONLINE' ? 'ok' : 'bad'"></i>
          <i v-if="!instanceList.length"></i>
        </div>
      </div>
      <div class="metric">
        <div class="lb">成功率<span>近 1h</span></div>
        <div class="val">{{ dRate.toFixed(1) }}<small>%</small></div>
        <div class="ft">
          平均耗时 {{ latencyText(overview.avgLatencyMs) }}
          <span class="delta" :class="rateTone === 'success' ? 'up' : 'down'">{{ rateTone === 'success' ? '达标' : '注意' }}</span>
        </div>
        <div class="spark">
          <svg viewBox="0 0 60 18" preserveAspectRatio="none" aria-hidden="true">
            <polyline v-if="rateSpark" :points="rateSpark" fill="none" stroke="var(--accent)" stroke-width="1.4" stroke-linejoin="round" />
          </svg>
        </div>
      </div>
      <div class="metric">
        <div class="lb">1h 调用量<span>工具调用</span></div>
        <div class="val">{{ abbrNumber(Math.round(dCalls)) }}<small>次</small></div>
        <div class="ft">
          失败 {{ formatNumber(hourFail) }} 次<template v-if="callCount1h">
            · 失败率 {{ ((hourFail / Math.max(callCount1h, 1)) * 100).toFixed(1) }}%</template
          >
        </div>
        <div class="spark">
          <svg viewBox="0 0 60 18" preserveAspectRatio="none" aria-hidden="true">
            <polyline v-if="callsSpark" :points="callsSpark" fill="var(--accent-subtle)" stroke="var(--accent)" stroke-width="1.2" stroke-linejoin="round" />
          </svg>
        </div>
      </div>
      <div class="metric">
        <div class="lb">峰值耗时<span>全工具</span></div>
        <div class="val">{{ Math.round(overview.maxLatencyMs) }}<small>ms</small></div>
        <div class="ft">最慢 {{ slowestTool }} · 平均 {{ latencyText(overview.avgLatencyMs) }}</div>
        <div class="spark">
          <svg viewBox="0 0 60 18" preserveAspectRatio="none" aria-hidden="true">
            <polyline v-if="latencySpark" :points="latencySpark" fill="none" stroke="var(--c-dim)" stroke-width="1.2" stroke-linejoin="round" />
          </svg>
        </div>
      </div>
    </div>
    <div v-else class="card"><div class="empty" style="border: 0">正在加载运行指标…</div></div>

    <!-- 空库态：四步上手 + 可复制配置 -->
    <template v-if="overview && needsOnboarding">
      <div class="grid g13">
        <div class="card">
          <div class="ch"><h2>开始使用星枢</h2><span class="hint">完成下面 4 步，这里会显示实时调用量与健康度</span></div>
          <ol class="onboard">
            <li v-for="(s, i) in onboardSteps" :key="s.title" :class="{ done: s.done }">
              <span class="ix">
                <el-icon v-if="s.done"><Check /></el-icon>
                <template v-else>{{ i + 1 }}</template>
              </span>
              <div class="obody">
                <p class="ot">{{ s.title }}</p>
                <p class="od">{{ s.desc }}</p>
              </div>
              <router-link :to="s.to">{{ s.done ? '已完成' : '去处理' }}</router-link>
            </li>
          </ol>
        </div>
        <div class="card">
          <div class="ch"><h2>快速验证</h2><span class="hint">填进任意 MCP 客户端</span></div>
          <div class="code" style="margin: 10px 15px 0">{{ quickstart }}</div>
          <div style="padding: 12px 15px 14px"><button class="btn" type="button" @click="copyQuickstart">复制配置</button></div>
        </div>
      </div>
    </template>

    <template v-else-if="overview">
      <div class="grid">
        <div class="card">
          <div class="ch">
            <h2>调用量</h2>
            <span class="hint">近 1 小时 · 5 分钟粒度 · 来源：调用明细</span>
            <div class="r">
              <span class="lg"><i class="ok"></i>调用次数 {{ abbrNumber(callCount1h) }}</span>
              <span class="lg"><i class="bad"></i>失败 {{ formatNumber(hourFail) }}</span>
            </div>
          </div>
          <div class="chart-wrap">
            <div ref="qpsHost" class="chart"></div>
            <div v-if="!hasTraffic" class="chart-empty">近 1 小时暂无调用</div>
          </div>
        </div>
        <div class="card">
          <div class="ch"><h2>服务健康度</h2><span class="hint">按成功率分桶</span></div>
          <div class="donut">
            <div class="ring">
              <svg width="128" height="128" viewBox="0 0 128 128">
                <circle cx="64" cy="64" r="52" fill="none" stroke="var(--c-soft)" stroke-width="13" />
                <circle
                  cx="64"
                  cy="64"
                  r="52"
                  fill="none"
                  stroke="var(--success)"
                  stroke-width="13"
                  :stroke-dasharray="`${ringHealthy} ${RING_C}`"
                />
                <circle
                  cx="64"
                  cy="64"
                  r="52"
                  fill="none"
                  stroke="var(--warning)"
                  stroke-width="13"
                  :stroke-dasharray="`${ringWarning} ${RING_C}`"
                  :stroke-dashoffset="-ringHealthy"
                />
              </svg>
              <div class="c">
                <b>{{ healthPct }}<span>%</span></b>
                <span>{{ health?.healthy ?? 0 }} / {{ healthTotal }} 健康</span>
              </div>
            </div>
            <div class="hl">
              <div v-for="h in healthRows" :key="h.label" class="hrow">
                <div class="k"><i :class="h.cls"></i>{{ h.label }}<b>{{ h.n }}</b></div>
                <div class="ln"><i :class="h.cls" :style="{ width: `${h.pct}%` }"></i></div>
              </div>
            </div>
          </div>
          <div class="dfoot">
            <span>共 {{ healthTotal }} 个服务 · 近 1 小时</span>
            <router-link to="/service">详情 →</router-link>
          </div>
        </div>
      </div>

      <div class="grid g13">
        <div class="card">
          <div class="ch">
            <h2>服务 / 工具实时明细</h2>
            <div class="r"><span>按调用量排序</span><span>{{ serviceRows.length }} 个服务</span></div>
          </div>
          <table>
            <thead>
              <tr>
                <th>服务</th>
                <th style="text-align: right">调用量</th>
                <th style="text-align: right">失败</th>
                <th>成功率</th>
                <th style="text-align: right">耗时 均/峰</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in serviceRows" :key="row.service" @click="goService(row)">
                <td class="sname">{{ row.service }}</td>
                <td class="num">{{ formatNumber(row.calls) }}</td>
                <td class="num" :style="{ color: row.fail ? 'var(--danger-text)' : 'var(--c-dim)' }">{{ formatNumber(row.fail) }}</td>
                <td>
                  <div class="sbar">
                    <div class="track"><i :class="sbarTone(row.successRate)" :style="{ width: `${Math.min(row.successRate, 100)}%` }"></i></div>
                    <span>{{ percent(row.successRate) }}</span>
                  </div>
                </td>
                <td class="num">{{ latencyText(row.avgLatencyMs) }} / {{ latencyText(row.maxLatencyMs) }}</td>
              </tr>
              <tr v-if="!serviceRows.length">
                <td colspan="5"><div class="empty" style="border: 0">近 1 小时没有服务调用</div></td>
              </tr>
            </tbody>
          </table>
        </div>

        <div class="stack">
          <div class="card">
            <div class="ch"><h2>调用量 Top 工具</h2><div class="r"><span>近 1 小时</span></div></div>
            <div v-for="t in callsTop" :key="t.full" class="tt">
              <span class="n" :title="t.full">{{ t.name }}</span>
              <span class="v">{{ abbrNumber(t.total) }}</span>
              <div class="tr"><i :style="{ width: `${t.pct}%` }"></i></div>
            </div>
            <div v-if="!callsTop.length" class="empty" style="margin: 10px 15px 12px">暂无调用</div>
          </div>
          <div class="card">
            <div class="ch"><h2>最近错误</h2><div class="r"><span>按失败数排序</span></div></div>
            <div class="err">
              <div v-for="e in errorRows" :key="e.service" class="erow">
                <div class="t"><b>{{ e.service }}</b><em>{{ e.failCount }} 次</em></div>
                <div class="m" :title="e.lastError">{{ e.lastError || '调用失败' }}</div>
              </div>
              <div v-if="!errorRows.length" class="empty" style="border: 0; margin-top: 6px">近 1 小时没有调用失败</div>
            </div>
          </div>
        </div>
      </div>

      <div class="inst">
        <div class="inst-row">
          <span class="it">网关实例 · {{ instancesOnline }} / {{ instancesTotal }} 在线</span>
          <span v-for="i in instanceList" :key="i.id" class="ic">
            <i :class="i.status === 'ONLINE' ? 'ok' : 'bad'"></i>{{ i.name }} · {{ i.baseUrl }}
            <template v-if="i.status !== 'ONLINE'"> · {{ i.lastError || '不可达' }}</template>
          </span>
          <span class="ic" style="margin-left: auto"><router-link to="/system/instance">实例详情 →</router-link></span>
        </div>
      </div>
    </template>
  </div>
</template>
<style scoped>
/* 同排卡片等高：内容少的一侧不再提前收尾，避免右侧/左侧露出画布背景的空白 */
.grid {
  align-items: stretch;
}
/* 等高后让卡片内部的「可伸缩区」吃掉多余高度，内容不被顶到上沿 */
.grid > .card {
  display: flex;
  flex-direction: column;
}
.grid > .card > .donut {
  flex: 1;
}
/* 右侧两卡堆叠：末卡吃掉剩余高度，表格变长时底边仍与左卡齐平 */
.grid > .stack > .card:last-child {
  flex: 1;
  min-height: 0;
}

.console .chart-wrap .chart-empty {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--fs-xs);
  color: var(--c-dim);
}

.onboard {
  list-style: none;
  margin: 0;
  padding: 4px 15px 10px;
}
.onboard li {
  display: flex;
  align-items: flex-start;
  gap: 11px;
  padding: 11px 0;
  border-bottom: 1px solid var(--c-soft);
}
.onboard li:last-child {
  border-bottom: 0;
}
.onboard .ix {
  width: 20px;
  height: 20px;
  flex: 0 0 auto;
  border: 1px solid var(--c-line);
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--c-muted);
}
.onboard li.done .ix {
  border-color: color-mix(in oklab, var(--success) 45%, transparent);
  color: var(--success);
  background: color-mix(in oklab, var(--success) 12%, transparent);
}
.onboard .obody {
  flex: 1;
  min-width: 0;
}
.onboard .ot {
  margin: 0;
  font-size: var(--fs-xs);
  color: var(--c-text);
}
.onboard .od {
  margin: 3px 0 0;
  font-size: var(--fs-xs);
  color: var(--c-dim);
  line-height: 1.5;
}
.onboard li a {
  font-size: var(--fs-xs);
  color: var(--accent-text);
  text-decoration: none;
  flex: 0 0 auto;
}
.onboard li.done a {
  color: var(--c-dim);
}
/* AI 建议采纳率：一行弱信息，不抢指标带的视觉重心 */
.ai-strip {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 14px 0 0;
  font-size: var(--fs-xs);
  color: var(--c-dim);
}
.ai-strip .k {
  color: var(--c-muted);
}
.ai-strip .v {
  font-family: var(--font-mono);
  color: var(--c-text);
}
</style>

