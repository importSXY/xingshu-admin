<script setup lang="ts">
/**
 * 网关实例（原型 02）：控制面 → 数据面 → 虚拟 Server 分组
 *  - 登记配置走 CRUD /gateway-instances，运行态由 /monitor/instances 每 10s 轮询合并
 *  - 拓扑、指标、巡检、生效校验全部由这两份真实数据推导；后端暂无「清单版本 / 下发记录」，
 *    不伪造版本号与历史记录，只展示可得状态
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus } from '@/components/icons'
import { confirmByName } from '@/composables/operation'
import { systemApi } from '@/api/system'
import { monitorApi } from '@/api/monitor'
import { useAppStore } from '@/stores/app'
import { display, formatNumber, relativeTime, timeText } from '@/utils/format'
import type { ConsumerView, GatewayInstance, InstanceMetrics, MonitorOverview } from '@/types'

const app = useAppStore()
const loading = ref(true)
const refreshing = ref(false)
const paused = ref(false)
const loadError = ref('')
const rows = ref<GatewayInstance[]>([])
const metrics = ref<InstanceMetrics[]>([])
const overview = ref<MonitorOverview | null>(null)
/** 消费端（MCP 客户端）活跃度：由网关采集、经 /monitor/consumers 聚合 */
const consumers = ref<ConsumerView[]>([])
const consumerTotal = ref(0)
/** 运行态接口拉取失败：运行态列降级为 --，避免误报「离线」 */
const runtimeFailed = ref(false)
const lastRefresh = ref('')

/* ---- 10s 轮询（可暂停、可手动刷新） ---- */
let timer: ReturnType<typeof setInterval> | null = null
async function load(silent = false) {
  if (!silent) loading.value = true
  loadError.value = ''
  try {
    rows.value = (await systemApi.instances()) ?? []
  } catch {
    if (!silent) loadError.value = '读取网关实例清单失败'
    rows.value = []
  }
  try {
    runtimeFailed.value = false
    const [ins, ov, cs] = await Promise.all([
      monitorApi.instances(),
      monitorApi.overview(),
      // 旧版网关 / 后端无该接口时静默降级，不影响拓扑主体
      monitorApi.consumers().catch(() => null)
    ])
    metrics.value = ins ?? []
    overview.value = ov
    if (cs) {
      consumers.value = cs.items ?? []
      consumerTotal.value = cs.total ?? (cs.items ?? []).length
    }
    await app.loadInstances(true)
  } catch {
    runtimeFailed.value = true
    metrics.value = []
    overview.value = null
  } finally {
    lastRefresh.value = new Date().toISOString()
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

/* ---- 运行态合并 ---- */
const runtimeMap = computed(() => new Map(metrics.value.map((m) => [m.id, m])))
function runtime(id: number): InstanceMetrics | undefined {
  return runtimeMap.value.get(id)
}

type StatusKey = 'ONLINE' | 'OFFLINE' | 'DISABLED' | 'UNKNOWN'
/** 合并配置态与运行态：DISABLED 优先，其次 ONLINE/OFFLINE，无运行态记录为 UNKNOWN */
function statusOf(row: GatewayInstance): StatusKey {
  if (row.status !== 'ENABLED') return 'DISABLED'
  if (runtimeFailed.value) return 'UNKNOWN'
  const m = runtime(row.id)
  if (!m) return 'UNKNOWN'
  return m.status === 'ONLINE' ? 'ONLINE' : 'OFFLINE'
}
function statusText(row: GatewayInstance): string {
  const s = statusOf(row)
  return s === 'UNKNOWN' ? '--' : s
}
function statusTone(row: GatewayInstance): 'ok' | 'bad' | 'dim' {
  const s = statusOf(row)
  return s === 'ONLINE' ? 'ok' : s === 'OFFLINE' ? 'bad' : 'dim'
}

/* ---- 指标 ---- */
const total = computed(() => rows.value.length)
const enabledCount = computed(() => rows.value.filter((r) => r.status === 'ENABLED').length)
const online = computed(() => metrics.value.filter((m) => m.status === 'ONLINE').length)
/** 待生效：一切未处于 ONLINE 的实例（含被禁用、离线、运行态未知） */
const pendingRows = computed(() =>
  runtimeFailed.value ? [] : rows.value.filter((r) => statusOf(r) !== 'ONLINE')
)
const pending = computed(() => pendingRows.value.length)
const offlineCount = computed(() => rows.value.filter((r) => statusOf(r) === 'OFFLINE').length)
const disabledCount = computed(() => rows.value.filter((r) => r.status !== 'ENABLED').length)
/** 告警条只针对「已启用但拉取失败」的实例，被禁用不算故障 */
const alertInst = computed(
  () => rows.value.find((r) => r.status === 'ENABLED' && runtime(r.id)?.status === 'OFFLINE') ?? null
)
/** 生效服务数：无运行态记录时给 --，避免把「未轮询」显示成 0 个服务 */
function svcCount(row: GatewayInstance): string {
  const n = runtime(row.id)?.serviceList?.length ?? 0
  return n ? `${n} 个` : '--'
}

/** 各实例 serviceList 的并集：反映数据面真实暴露的服务 */
const serviceNames = computed(() => {
  const set = new Set<string>()
  metrics.value.forEach((m) => (m.serviceList ?? []).forEach((s) => set.add(s)))
  return [...set].sort()
})
const totalTools = computed(() => overview.value?.totalTools ?? 0)
const groups = computed(() =>
  [...(overview.value?.services ?? [])].sort((a, b) => b.calls - a.calls).slice(0, 5)
)

/* ---- 拓扑：控制面 → 网关实例 → 实例自有工具分组 → 消费端 ----
 * 每个实例只连自己 serviceList / 已注册工具里的分组，链路按实例着色，
 * 避免把所有实例的工具汇总成一份「公共分组」而看不出归属。 */
type GwTone = 'ok' | 'bad' | 'dim'
interface TopoCard {
  service: string
  toolCount: number
  toolText: string
  toolsText: string
  callsText: string
  rate: number
  rateText: string
  tone: string
  top: number
}
interface TopoSection {
  id: number
  name: string
  label: string
  tone: GwTone
  color: string
  serviceCount: number
  toolCount: number
  toolLabel: string
  toolsTitle: string
  top: number
  height: number
  center: number
  emptyTop: number
  cards: TopoCard[]
}

const TOPO_COLORS = ['var(--topo-1)', 'var(--topo-2)', 'var(--topo-3)', 'var(--topo-4)']
/** 卡片布局常量：与 .grp 的固定高度、.sec 标题高度保持一致 */
const CARD_H = 62
const CARD_GAP = 8
const SEC_HEAD_H = 18
const SEC_HEAD_GAP = 7
const SEC_GAP = 18

function rateTone(rate: number): string {
  return rate >= 99.5 ? 'var(--success)' : rate >= 95 ? 'var(--warning)' : 'var(--danger)'
}

const topoLayout = computed(() => {
  const sections: TopoSection[] = []
  let cursor = 0
  rows.value.forEach((row, i) => {
    const m = runtime(row.id)
    const s = statusOf(row)
    // 优先用实例自己的服务视图；旧后端无 services 字段时退回 serviceList（工具数未知）
    const source = m?.services?.length
      ? m.services
      : (m?.serviceList ?? []).map((name) => ({ service: name, toolCount: 0, tools: [], calls: 0, successRate: 100 }))
    const cards: TopoCard[] = [...source]
      .sort((a, b) => b.calls - a.calls || a.service.localeCompare(b.service))
      .map((svc) => {
        const rateText = svc.successRate >= 100 ? '100' : svc.successRate.toFixed(1)
        // 条形颜色按展示值判定，避免 99.46 显示为 99.5 却仍算作告警
        const shown = Number(rateText)
        return {
          service: svc.service,
          toolCount: svc.toolCount ?? 0,
          toolText: svc.toolCount ? `${svc.toolCount} 工具` : '-- 工具',
          toolsText: svc.tools?.length ? `工具：${svc.tools.join('、')}` : '工具清单未回读（/internal/gateway/tools）',
          callsText: formatNumber(svc.calls ?? 0),
          rate: Math.max(0, Math.min(100, svc.successRate ?? 100)),
          rateText,
          tone: rateTone(shown),
          top: 0
        }
      })
    const top = cursor
    const headTotal = SEC_HEAD_H + SEC_HEAD_GAP
    cards.forEach((card, idx) => {
      card.top = top + headTotal + idx * (CARD_H + CARD_GAP)
    })
    const height = cards.length
      ? headTotal + cards.length * CARD_H + (cards.length - 1) * CARD_GAP
      : headTotal + 34
    const toolCount = cards.reduce((sum, c) => sum + c.toolCount, 0)
    sections.push({
      id: row.id,
      name: row.name,
      label: s === 'UNKNOWN' ? '--' : s,
      tone: s === 'ONLINE' ? 'ok' : s === 'OFFLINE' ? 'bad' : 'dim',
      color: TOPO_COLORS[i % TOPO_COLORS.length],
      serviceCount: cards.length,
      toolCount,
      toolLabel: toolCount ? `${toolCount} 工具` : '工具未回读',
      toolsTitle: cards.length
        ? cards.map((c) => `${c.service}（${c.toolCount} 个工具）`).join('\n')
        : '尚未回读该实例的服务与工具清单',
      top,
      height,
      center: top + height / 2,
      emptyTop: top + headTotal,
      cards
    })
    cursor = top + height + SEC_GAP
  })
  const realH = sections.length ? cursor - SEC_GAP : 0
  const contentH = Math.max(286, realH)
  // 内容不足最小高度时整体居中，避免实例分组贴顶、与控制面/消费端错位
  const offset = (contentH - realH) / 2
  if (offset > 0) {
    sections.forEach((sec) => {
      sec.top += offset
      sec.center += offset
      sec.emptyTop += offset
      sec.cards.forEach((card) => (card.top += offset))
    })
  }
  return { sections, contentH }
})
/** 画布高度：内容高度 + 上下 padding，且不低于原型 318px */
const topoHeight = computed(() => topoLayout.value.contentH + 32)
/** 内容坐标（px）→ SVG 归一化 Y（viewBox 0 0 100 100，非等比拉伸） */
function yPct(px: number): number {
  const h = topoLayout.value.contentH
  return h ? (px / h) * 100 : 0
}

/* ---- 拓扑：动态消费端（右侧） ----
 * 来自 /monitor/consumers：网关以鉴权通过后的密钥为主体聚合（密钥名作展示名），
 * User-Agent / 来源地址作为副信息；未启用鉴权时退回客户端自报特征。
 * 这里取最近活跃的前几个渲染成节点组，其余通过总数体现。 */
const CON_CARD_H = 62
const CON_GAP = 8
/** 最多展示的消费端节点数：4 个仍能塞进最小画布高度（62*4 + 8*3 = 272 ≤ 286） */
const MAX_CONSUMERS_SHOWN = 4

const conNodes = computed(() => {
  const list = consumers.value.slice(0, MAX_CONSUMERS_SHOWN)
  const contentH = topoLayout.value.contentH
  const totalH = list.length ? list.length * CON_CARD_H + (list.length - 1) * CON_GAP : 0
  const start = Math.max(0, (contentH - totalH) / 2)
  return list.map((c, i) => {
    const top = start + i * (CON_CARD_H + CON_GAP)
    const trend = c.trend ?? []
    return {
      key: c.name,
      name: c.name,
      top,
      center: top + CON_CARD_H / 2,
      requestsText: formatNumber(c.requests ?? 0),
      seenText: relativeTime(c.lastSeen),
      active: Boolean(c.active),
      title: [
        c.userAgent ? `User-Agent：${c.userAgent}` : '',
        c.address ? `来源：${c.address}` : '',
        c.instances?.length ? `命中实例：${c.instances.join('、')}` : '',
        c.endpoints?.length ? `端点：${c.endpoints.join('、')}` : '',
        c.failures ? `累计失败：${c.failures}` : '',
        // 趋势表近 7 天（无调用的日期后端补 0）
        trend.length ? `近 7 天请求：${trend.map((p) => p.requests).join(' / ')}` : ''
      ]
        .filter(Boolean)
        .join('\n')
    }
  })
})
const activeConsumerCount = computed(() => consumers.value.filter((c) => c.active).length)
/** 无消费端时占位节点与控制面/消费端同高居中，连线仍落在 50% */
const emptyConTop = computed(() => Math.max(0, topoLayout.value.contentH / 2 - CON_CARD_H / 2))

/* ---- 节点详情：悬停只给概览，点击才展开全量（拓扑本身太窄，塞不下） ---- */
interface DetailRow {
  label: string
  value: string
  /** 地址、工具名这类机器可读的值用等宽字体 */
  mono?: boolean
  tone?: GwTone
}
interface NodeDetail {
  kindText: string
  name: string
  sub: string
  /** 状态词按节点类型说人话：实例说 ONLINE，消费端说活跃/静默 */
  state: string
  tone: GwTone
  rows: DetailRow[]
  listLabel?: string
  list?: string[]
  trend?: Array<{ date: string; requests: number }>
}

const detail = ref<NodeDetail | null>(null)
const detailVisible = ref(false)

function openDetail(d: NodeDetail): void {
  detail.value = d
  detailVisible.value = true
}

function rateToneOf(rate: number): GwTone {
  return rate >= 99.5 ? 'ok' : rate >= 95 ? 'dim' : 'bad'
}

/** 控制面：集群汇总，补上节点上放不下的调用口径与健康度 */
function openControl(): void {
  const ov = overview.value
  const sr = ov?.successRate ?? 0
  openDetail({
    kindText: 'CONTROL PLANE',
    name: '星枢管理平台',
    sub: '/mcp 控制面 · 提供发布 / 上线 / 审计',
    state: '运行中',
    tone: 'ok',
    rows: [
      {
        label: '实例',
        value: `${ov?.instances.total ?? total.value} 个 · 在线 ${ov?.instances.online ?? online.value} · 离线 ${
          ov?.instances.offline ?? offlineCount.value
        } · 禁用 ${ov?.instances.disabled ?? disabledCount.value}`
      },
      {
        label: '服务 / 工具',
        value: `${ov?.serviceCount ?? serviceNames.value.length} 个 · ${ov?.totalTools ?? totalTools.value} 个`
      },
      { label: '累计调用', value: `${formatNumber(ov?.totalCalls ?? 0)} 次` },
      { label: '成功率', value: `${sr.toFixed(1)}%`, tone: rateToneOf(sr) },
      { label: '平均 / 峰值延迟', value: `${ov?.avgLatencyMs ?? 0} ms · ${ov?.maxLatencyMs ?? 0} ms` },
      {
        label: '近 1 小时',
        value: `${formatNumber(ov?.hourCallCount ?? 0)} 次 · 失败 ${formatNumber(ov?.hourFailCount ?? 0)}`,
        tone: ov?.hourFailCount ? 'bad' : undefined
      },
      { label: '虚拟分组', value: `${groups.value.length} 组（按调用量取前 5）` },
      { label: '刷新时间', value: ov?.updatedAt ? timeText(ov.updatedAt) : '--' }
    ],
    listLabel: '已生效服务',
    list: serviceNames.value
  })
}

/** 网关实例：把配置态与运行态合到一起，故障时第一眼能看到原因 */
function openGateway(g: TopoSection): void {
  const row = rows.value.find((r) => r.id === g.id)
  const m = runtime(g.id)
  const st = row ? statusOf(row) : 'UNKNOWN'
  const fails = m?.consecutiveFailures ?? 0
  openDetail({
    kindText: 'GATEWAY INSTANCE',
    name: g.name,
    sub: row?.baseUrl ?? m?.baseUrl ?? '--',
    state: st === 'UNKNOWN' ? '--' : st,
    tone: g.tone,
    rows: [
      { label: '运行状态', value: st === 'UNKNOWN' ? '--' : st, tone: g.tone },
      { label: '环境', value: row?.envTag ?? m?.envTag ?? '--', mono: true },
      { label: '服务 / 工具', value: `${g.serviceCount} 个 · ${g.toolLabel}` },
      { label: '连续失败', value: `${fails} 次`, tone: fails ? 'bad' : 'ok' },
      { label: '最近成功', value: m?.lastSuccessTime ? timeText(m.lastSuccessTime) : '--' },
      { label: '最近错误', value: m?.lastError || '--', tone: m?.lastError ? 'bad' : undefined },
      {
        label: '内部令牌',
        value: row?.hasToken ? `已登记 · 末 4 位 ${row.internalTokenHint ?? ''}` : '未登记',
        mono: true,
        tone: row?.hasToken ? undefined : 'bad'
      },
      {
        label: '创建 / 更新',
        value: `${row?.createdAt ? timeText(row.createdAt) : '--'} / ${row?.updatedAt ? timeText(row.updatedAt) : '--'}`
      },
      { label: '轮询口径', value: '每 10 秒拉取 serviceList 与 tools/list' }
    ],
    listLabel: '服务清单',
    list: m?.serviceList ?? []
  })
}

/** 服务分组：卡片上只有三个数，这里补工具清单与失败量 */
function openService(g: TopoSection, card: TopoCard): void {
  const svc = runtime(g.id)?.services?.find((s) => s.service === card.service)
  const calls = svc?.calls ?? 0
  const fail = svc ? Math.max(0, calls - Math.round((calls * (svc.successRate ?? 0)) / 100)) : null
  openDetail({
    kindText: 'SERVICE GROUP',
    name: card.service,
    sub: `归属实例 · ${g.name}`,
    state: card.rate >= 99.5 ? '健康' : card.rate >= 95 ? '有波动' : '异常',
    tone: card.rate >= 99.5 ? 'ok' : card.rate >= 95 ? 'dim' : 'bad',
    rows: [
      { label: '工具数', value: card.toolText },
      { label: '调用次数', value: `${card.callsText} 次` },
      { label: '成功率', value: `${card.rateText}%`, tone: rateToneOf(card.rate) },
      { label: '失败次数', value: fail == null ? '--' : `${formatNumber(fail)} 次`, tone: fail ? 'bad' : undefined },
      { label: '归属实例', value: `${g.name}（${g.label}）` }
    ],
    listLabel: '工具清单',
    list: svc?.tools ?? []
  })
}

/** 消费端：把 hover 里那几行拆开看，再补最近 7 天的请求走势 */
function openConsumer(key: string): void {
  const c = consumers.value.find((x) => x.name === key)
  if (!c) {
    return
  }
  openDetail({
    kindText: 'DATA CONSUMER',
    name: c.name,
    sub: c.userAgent || '未上报 User-Agent',
    state: c.active ? '活跃' : '静默',
    tone: c.active ? 'ok' : 'dim',
    rows: [
      { label: '活跃', value: c.active ? '近 5 分钟内有请求' : '已静默', tone: c.active ? 'ok' : 'dim' },
      { label: '累计请求', value: `${formatNumber(c.requests ?? 0)} 次` },
      { label: '累计失败', value: `${formatNumber(c.failures ?? 0)} 次`, tone: c.failures ? 'bad' : 'ok' },
      { label: '来源地址', value: c.address || '--', mono: true },
      { label: '命中实例', value: c.instances?.join('、') || '--' },
      {
        label: '首次 / 最近',
        value: `${c.firstSeen ? timeText(c.firstSeen) : '--'} / ${c.lastSeen ? timeText(c.lastSeen) : '--'}`
      }
    ],
    listLabel: 'MCP 端点',
    list: c.endpoints ?? [],
    trend: c.trend ?? []
  })
}

/** 迷你趋势柱高：按 7 天最大值归一，0 值也给 2px 才能看出「那天没有调用」 */
function trendBarH(n: number): string {
  const list = detail.value?.trend ?? []
  const max = Math.max(1, ...list.map((p) => p.requests))
  return `${Math.max(2, Math.round((n / max) * 34))}px`
}

/* 列边界（与 .canvas 的 15/8/12/11/17/19/18% 栅格一一对应） */
const X = { cp: 15, bus1: 19, gwL: 23, gwR: 35, bus2: 40.5, grpL: 46, grpR: 63, bus3: 72.5, con: 82 }
const topoPaths = computed(() => {
  const sections = topoLayout.value.sections
  const out: Array<{ d: string; color?: string }> = []
  const centers = sections.map((s) => yPct(s.center))
  if (centers.length) {
    out.push({ d: `M${X.cp} 50 H${X.bus1}` })
    out.push({ d: `M${X.bus1} ${Math.min(...centers)} V${Math.max(...centers)}` })
    if (Math.min(...centers) > 50) out.push({ d: `M${X.bus1} 50 V${Math.min(...centers)}` })
    if (Math.max(...centers) < 50) out.push({ d: `M${X.bus1} 50 V${Math.max(...centers)}` })
    sections.forEach((sec, i) => {
      const cy = centers[i]
      out.push({ d: `M${X.bus1} ${cy} H${X.gwL}`, color: sec.color })
      if (!sec.cards.length) return
      // 实例 → 自己的分组：在 bus2 上为该实例单独开一段竖线，不与其他实例共用
      const cardYs = sec.cards.map((c) => yPct(c.top + CARD_H / 2))
      out.push({ d: `M${X.gwR} ${cy} H${X.bus2}`, color: sec.color })
      out.push({ d: `M${X.bus2} ${Math.min(cy, ...cardYs)} V${Math.max(cy, ...cardYs)}`, color: sec.color })
      cardYs.forEach((y) => out.push({ d: `M${X.bus2} ${y} H${X.grpL}`, color: sec.color }))
    })
  }
  const cardYs = sections.flatMap((s) => s.cards.map((c) => yPct(c.top + CARD_H / 2)))
  const conYs = conNodes.value.map((c) => yPct(c.center))
  if (cardYs.length) {
    cardYs.forEach((y) => out.push({ d: `M${X.grpR} ${y} H${X.bus3}` }))
    // 汇聚总线的纵向范围要同时覆盖分组卡片与消费端节点，否则右侧连线会悬空
    const busYs = conYs.length ? [...cardYs, ...conYs] : [...cardYs, 50]
    out.push({ d: `M${X.bus3} ${Math.min(...busYs)} V${Math.max(...busYs)}` })
    if (conYs.length) {
      conYs.forEach((y) => out.push({ d: `M${X.bus3} ${y} H${X.con}` }))
    } else {
      out.push({ d: `M${X.bus3} 50 H${X.con}` })
    }
  } else if (!centers.length) {
    out.push({ d: `M${X.cp} 50 H${X.con}` })
  }
  return out
})

/* ---- 导出：把登记配置 + 运行态快照落成 JSON ---- */
function exportManifest() {
  const payload = rows.value.map((r) => {
    const m = runtime(r.id)
    return {
      name: r.name,
      baseUrl: r.baseUrl,
      envTag: r.envTag ?? 'TEST',
      status: r.status ?? 'ENABLED',
      runtime: statusText(r),
      consecutiveFailures: m?.consecutiveFailures ?? 0,
      lastSuccessTime: m?.lastSuccessTime ?? null,
      lastError: m?.lastError ?? null,
      serviceList: m?.serviceList ?? []
    }
  })
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `gateway-instances-${new Date().toISOString().slice(0, 10)}.json`
  a.click()
  URL.revokeObjectURL(url)
  ElMessage.success('已导出实例清单')
}

/* ---- CRUD ---- */
const dialogVisible = ref(false)
const editing = ref<GatewayInstance | null>(null)
const form = ref({
  name: '',
  baseUrl: '',
  envTag: 'TEST' as 'TEST' | 'PROD',
  status: 'ENABLED' as 'ENABLED' | 'DISABLED',
  /** 明文只在提交时使用，编辑态永不回填（后端也只返回末 4 位） */
  internalToken: ''
})
const saving = ref(false)
const testing = ref(false)
const probeMessage = ref('')
const probeOk = ref(false)

/** 编辑态占位文案：告诉用户「已登记哪一把」，避免误以为令牌丢了要重填 */
const tokenPlaceholder = computed(() =>
  editing.value?.hasToken
    ? `已登记 ****${editing.value.internalTokenHint ?? ''}，留空表示不修改`
    : '与网关 xingshu.mcp.gateway.internal-token 一致'
)

function openDialog(row?: GatewayInstance) {
  editing.value = row ?? null
  probeMessage.value = ''
  probeOk.value = false
  form.value = row
    ? {
        name: row.name,
        baseUrl: row.baseUrl,
        envTag: row.envTag ?? 'TEST',
        status: row.status ?? 'ENABLED',
        internalToken: ''
      }
    : { name: '', baseUrl: 'http://', envTag: 'TEST', status: 'ENABLED', internalToken: '' }
  dialogVisible.value = true
}

/** 用当前表单值打一次网关指标端点：令牌填错立刻可见，不必等 10s 轮询变红 */
async function testConnection() {
  probeMessage.value = ''
  const token = form.value.internalToken.trim()
  if (!token && !editing.value?.hasToken) {
    probeOk.value = false
    probeMessage.value = '请先填写内部令牌'
    return
  }
  testing.value = true
  try {
    const result = await systemApi.testInstance({
      baseUrl: form.value.baseUrl,
      internalToken: token || undefined,
      id: editing.value?.id
    })
    probeOk.value = result.ok
    probeMessage.value = result.ok ? `连接成功，耗时 ${result.latencyMs} ms` : result.message
  } catch {
    probeOk.value = false
    probeMessage.value = '探测请求失败，请检查后端服务'
  } finally {
    testing.value = false
  }
}

async function save() {
  if (!editing.value && !form.value.internalToken.trim()) {
    ElMessage.warning('请填写内部令牌')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await systemApi.updateInstance(editing.value.id, { ...form.value })
      ElMessage.success('已保存')
    } else {
      await systemApi.createInstance(form.value)
      ElMessage.success('已创建')
    }
    dialogVisible.value = false
    load(true)
  } finally {
    saving.value = false
  }
}

/** 开关切换：后端 PUT 为全量登记，必须携带 name/baseUrl，缺字段会触发「参数校验失败」 */
async function requestToggle(row: GatewayInstance): Promise<boolean> {
  const next = row.status !== 'ENABLED'
  // 禁用是高影响操作：暂停轮询后运行状态与清单对账停止更新，需二次确认
  if (!next) {
    try {
      await ElMessageBox.confirm(
        `禁用后平台将暂停轮询实例 ${row.name}，其运行状态与已生效服务清单停止更新。`,
        '禁用网关实例',
        { type: 'warning', confirmButtonText: '禁用', cancelButtonText: '取消' }
      )
    } catch {
      return false
    }
  }
  try {
    await systemApi.updateInstance(row.id, {
      name: row.name,
      baseUrl: row.baseUrl,
      envTag: row.envTag,
      status: next ? 'ENABLED' : 'DISABLED'
    })
    row.status = next ? 'ENABLED' : 'DISABLED'
    ElMessage.success(next ? '已启用' : '已禁用，暂停轮询')
    load(true)
    return true
  } catch {
    /* 拦截器已提示；before-change 返回 false，开关保持原态 */
    return false
  }
}

async function remove(row: GatewayInstance) {
  try {
    await confirmByName({
      name: row.name,
      tip: `删除后平台不再轮询该实例。请输入实例名 ${row.name} 确认。`,
      title: '删除网关实例',
      confirmText: '删除实例'
    })
    await systemApi.removeInstance(row.id)
    ElMessage.success('已删除')
    load(true)
  } catch {
    /* 取消 */
  }
}
</script>

<template>
  <div class="console">
    <!-- 告警条：只在有实例不可达 / 清单未生效时出现 -->
    <div v-if="alertInst" class="alert">
      <span class="d"></span>
      <b>{{ alertInst.name }} 未生效最新清单</b>
      <em>
        连续失败 {{ runtime(alertInst.id)?.consecutiveFailures ?? 0 }} 次 · 最近成功
        {{ timeText(runtime(alertInst.id)?.lastSuccessTime) }}<template v-if="runtime(alertInst.id)?.lastError">
          · {{ runtime(alertInst.id)?.lastError }}</template
        >
      </em>
      <button class="btn ghost" type="button" @click="onRefresh">重新对账</button>
    </div>

    <div v-if="loadError" class="alert">
      <span class="d"></span>
      <b>{{ loadError }}</b>
      <em>检查 admin-service 与数据库连通性</em>
      <button class="btn ghost" type="button" @click="load()">重试</button>
    </div>

    <div v-if="runtimeFailed" class="alert">
      <span class="d"></span>
      <b>运行指标不可用</b>
      <em>实例清单已加载，但运行态与 serviceList 拉取失败，相关列降级为 --</em>
      <button class="btn ghost" type="button" @click="onRefresh">重试</button>
    </div>

    <div class="head">
      <div>
        <h1>网关实例</h1>
        <div class="sub">控制面 → 数据面 → 虚拟 Server 分组；每 10 秒拉取一次 serviceList 与 tools/list 校验</div>
      </div>
      <div class="acts">
        <div class="seg">
          <button type="button" :class="{ on: !paused }" @click="paused = false">实时</button>
          <button type="button" :class="{ on: paused }" @click="paused = true">已暂停</button>
        </div>
        <button class="btn" type="button" :disabled="refreshing" @click="onRefresh">
          {{ refreshing ? '刷新中…' : '刷新' }}
        </button>
        <button class="btn" type="button" @click="exportManifest">导出清单</button>
        <button class="btn pri" type="button" @click="openDialog()">添加实例</button>
      </div>
    </div>

    <!-- 指标带 -->
    <div class="metrics">
      <div class="metric">
        <div class="lb">实例在线<span>{{ online }} / {{ total }}</span></div>
        <div class="val">{{ online }}<small>个</small></div>
        <div class="ft">
          <template v-if="pending">
            <span class="delta down">-{{ pending }}</span>{{ pending }} 个实例未在线
          </template>
          <template v-else>{{ total ? '全部在线' : '尚未登记实例' }}</template>
        </div>
      </div>
      <div class="metric">
        <div class="lb">服务清单<span>运行时并集</span></div>
        <div class="val">{{ serviceNames.length }}<small>个服务</small></div>
        <div class="ft">{{ totalTools }} 个工具 · {{ enabledCount }} 个实例在轮询</div>
      </div>
      <div class="metric">
        <div class="lb">虚拟分组<span>已暴露</span></div>
        <div class="val">{{ groups.length }}<small>组</small></div>
        <div class="ft">
          <template v-if="groups.length">{{ groups[0].service }} 等 {{ groups.length }} 个 /mcp 分组</template>
          <template v-else>暂无服务分组</template>
        </div>
      </div>
      <div class="metric">
        <div class="lb">待生效<span>未在线</span></div>
        <div class="val">{{ pending }}<small>实例</small></div>
        <div class="ft">
          <template v-if="pending">离线 {{ offlineCount }} · 禁用 {{ disabledCount }}</template>
          <template v-else>清单已在全部实例生效</template>
        </div>
      </div>
    </div>

    <!-- 实时拓扑 -->
    <div class="plan">
      <div class="ch pad">
        <h2>实时拓扑</h2>
        <span class="hint">按实例拆分的工具分组 · 轮询周期 10s</span>
        <div class="r">
          <span class="st ok"><i></i>在线 {{ online }}</span>
          <span class="st bad"><i></i>未在线 {{ pending }}</span>
          <span class="mono">POST /mcp</span>
        </div>
      </div>
      <div class="canvas" :style="{ height: topoHeight + 'px' }">
        <svg class="links" viewBox="0 0 100 100" preserveAspectRatio="none" fill="none" aria-hidden="true">
          <path
            v-for="(p, i) in topoPaths"
            :key="i"
            :d="p.d"
            :style="p.color ? { stroke: p.color } : undefined"
            stroke-width="1"
            vector-effect="non-scaling-stroke"
          />
        </svg>

        <div class="lane col-cp">
          <div
            class="node cp clickable"
            role="button"
            tabindex="0"
            aria-haspopup="dialog"
            aria-label="查看控制面详情"
            @click="openControl"
            @keydown.enter.prevent="openControl"
            @keydown.space.prevent="openControl"
          >
            <div class="tg">CONTROL PLANE</div>
            <b>星枢管理平台</b>
            <div class="m">admin-service · 发布 / 上线 / 审计</div>
          </div>
        </div>

        <div class="lane col-gw abs">
          <div
            v-for="g in topoLayout.sections"
            :key="g.id"
            class="gw clickable"
            :class="{ bad: g.tone === 'bad' }"
            :style="{ top: g.center - 22 + 'px', borderLeftColor: g.color }"
            role="button"
            tabindex="0"
            aria-haspopup="dialog"
            :aria-label="`查看实例 ${g.name} 详情`"
            v-tip="g.toolsTitle"
            @click="openGateway(g)"
            @keydown.enter.prevent="openGateway(g)"
            @keydown.space.prevent="openGateway(g)"
          >
            <div class="r1">
              <i
                :style="{
                  background: g.tone === 'ok' ? 'var(--success)' : g.tone === 'bad' ? 'var(--danger)' : 'var(--c-dim)'
                }"
              ></i>
              <span v-tip="g.name">{{ g.name }}</span>
              <em :class="g.tone">{{ g.label }}</em>
            </div>
            <div class="r2">{{ g.serviceCount }} 服务 · {{ g.toolLabel }}</div>
          </div>
          <div v-if="!topoLayout.sections.length" class="empty abs-hint">暂未登记实例</div>
        </div>

        <div class="lane col-grp abs">
          <template v-for="g in topoLayout.sections" :key="g.id">
            <div class="sec-tag" :style="{ top: g.top + 'px', '--sec-color': g.color }" v-tip="g.toolsTitle">
              <i></i>
              <span>{{ g.name }}</span>
              <em>{{ g.toolLabel }}</em>
            </div>
            <div
              v-for="c in g.cards"
              :key="c.service"
              class="grp clickable"
              :style="{ top: c.top + 'px', borderLeftColor: g.color }"
              role="button"
              tabindex="0"
              aria-haspopup="dialog"
              :aria-label="`查看服务 ${c.service} 详情`"
              v-tip="c.toolsText"
              @click="openService(g, c)"
              @keydown.enter.prevent="openService(g, c)"
              @keydown.space.prevent="openService(g, c)"
            >
              <div class="t">
                <b v-tip="c.service">{{ c.service }}</b>
                <em>{{ c.toolText }}</em>
              </div>
              <div class="d">{{ c.callsText }} 次 · 成功率 {{ c.rateText }}%</div>
              <div class="ln">
                <i :style="{ width: c.rate + '%', background: c.tone }"></i>
              </div>
            </div>
            <div
              v-if="!g.cards.length"
              class="grp empty"
              :style="{ top: g.emptyTop + 'px', borderLeftColor: g.color }"
            >
              尚未回读该实例的工具清单
            </div>
          </template>
          <div v-if="!topoLayout.sections.length" class="empty abs-hint">暂无服务清单</div>
        </div>

        <div class="lane col-con abs">
          <div
            v-for="(c, i) in conNodes"
            :key="c.key"
            class="node data con clickable"
            :class="{ dim: !c.active }"
            :style="{ top: c.top + 'px' }"
            role="button"
            tabindex="0"
            aria-haspopup="dialog"
            :aria-label="`查看消费端 ${c.name} 详情`"
            v-tip="c.title"
            @click="openConsumer(c.key)"
            @keydown.enter.prevent="openConsumer(c.key)"
            @keydown.space.prevent="openConsumer(c.key)"
          >
            <div class="tg">{{ i === 0 ? `DATA CONSUMERS · ${consumerTotal}` : 'MCP CLIENT' }}</div>
            <b v-tip="c.name">{{ c.name }}</b>
            <div class="m">累计 {{ c.requestsText }} 次 · {{ c.seenText }}</div>
          </div>
          <div v-if="!conNodes.length" class="node data con empty-con" :style="{ top: emptyConTop + 'px' }">
            <div class="tg">DATA CONSUMERS</div>
            <b>暂无消费端调用</b>
            <div class="m">等待 MCP 客户端接入 · {{ lastRefresh ? relativeTime(lastRefresh) : '--' }}</div>
          </div>
        </div>
      </div>
      <div class="legend">
        <span><i class="lg-dot ok"></i>在线实例</span>
        <span><i class="lg-dot bad"></i>未在线（离线 / 禁用）</span>
        <span class="lg-byi">链路按实例着色</span>
        <span class="lg-byi">消费端 {{ consumerTotal }} 个 · 活跃 {{ activeConsumerCount }}</span>
        <span v-for="g in topoLayout.sections" :key="g.id" class="lg-inst">
          <i class="lg-dot" :style="{ background: g.color }"></i>{{ g.name }}
          <span class="mono">{{ g.toolLabel }}</span>
        </span>
        <span class="mono" style="margin-left: auto">
          实例 {{ total }} · 服务 {{ serviceNames.length }} · 工具 {{ totalTools }}
        </span>
      </div>
    </div>

    <!-- two-col：同排两卡等高。左卡固定 3 步 + 说明，右卡行数由实例数决定，
         用 start 对齐时右卡会短一截，在页面下方留出缺口。 -->
    <div class="grid two-col" style="grid-template-columns: 1fr 1.45fr">
      <!-- 生效校验：由在线数 / serviceList 回读情况推导 -->
      <div class="card col">
        <div class="ch">
          <h2>发布与生效</h2>
          <span class="hint">运行时推导</span>
          <div class="r"><span>{{ enabledCount }} 个实例启用轮询</span></div>
        </div>
        <div class="steps">
          <div class="step" :class="{ done: total > 0 }">
            <div class="sdot">1</div>
            <div>
              <div class="b">登记网关实例</div>
              <div class="d">
                {{ total ? `已登记 ${total} 个实例 · ${enabledCount} 个启用` : '尚未登记任何实例' }}
              </div>
              <div class="df"><span class="dim">轮询周期 10s</span></div>
            </div>
          </div>
          <div class="step" :class="{ done: serviceNames.length > 0 }">
            <div class="sdot">2</div>
            <div>
              <div class="b">回读服务清单</div>
              <div class="d">
                {{
                  serviceNames.length
                    ? `在线实例共返回 ${serviceNames.length} 个服务名`
                    : '等待实例首次成功轮询'
                }}
              </div>
              <div class="df">
                <span :class="serviceNames.length ? 'ok' : 'dim'">serviceList {{ serviceNames.length }}</span>
              </div>
            </div>
          </div>
          <div class="step" :class="pending ? 'cur' : total ? 'done' : ''">
            <div class="sdot">3</div>
            <div>
              <div class="b">逐实例生效校验</div>
              <div class="d">{{ online }} / {{ total }} 在线 · 离线 {{ offlineCount }} · 禁用 {{ disabledCount }}</div>
              <div class="df">
                <span class="ok">ONLINE {{ online }}</span>
                <span :class="offlineCount ? 'bad' : 'dim'">OFFLINE {{ offlineCount }}</span>
                <span :class="disabledCount ? 'warn' : 'dim'">DISABLED {{ disabledCount }}</span>
              </div>
            </div>
          </div>
        </div>
        <div class="note">
          清单对账：每 10s 拉取 /internal/gateway/metrics 与 /service-list，连续失败 3 次转 OFFLINE，保留最后已知数据。
        </div>
      </div>

      <!-- 实例巡检 -->
      <div class="card col">
        <div class="ch">
          <h2>实例巡检</h2>
          <span class="hint">连续失败 3 次转 OFFLINE</span>
          <div class="r"><span>{{ total }} 个实例</span></div>
        </div>
        <table>
          <thead>
            <tr>
              <th>实例</th>
              <th>环境</th>
              <th>运行态</th>
              <th style="text-align: right">生效服务</th>
              <th style="text-align: right">连续失败</th>
              <th>最近成功</th>
              <th>最近错误</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.id">
              <td class="sname">{{ row.name }}</td>
              <td>
                <span class="st" :class="row.envTag === 'PROD' ? 'ok' : ''">
                  <i :style="{ background: row.envTag === 'PROD' ? 'var(--success)' : 'var(--accent)' }"></i>
                  {{ row.envTag || 'TEST' }}
                </span>
              </td>
              <td>
                <span class="st" :class="statusTone(row)">{{ statusText(row) }}</span>
              </td>
              <td class="num">{{ svcCount(row) }}</td>
              <td class="num" :style="{ color: (runtime(row.id)?.consecutiveFailures ?? 0) > 0 ? 'var(--danger-text)' : undefined }">
                {{ runtime(row.id)?.consecutiveFailures ?? 0 }}
              </td>
              <td class="num" v-tip="timeText(runtime(row.id)?.lastSuccessTime)">
                {{ relativeTime(runtime(row.id)?.lastSuccessTime) }}
              </td>
              <td :style="{ color: runtime(row.id)?.lastError ? 'var(--danger-text)' : undefined }">
                {{ display(runtime(row.id)?.lastError) }}
              </td>
            </tr>
            <tr v-if="!rows.length && !loading">
              <td colspan="7">
                <div class="empty">未配置网关实例，登记后即可做清单对账与在线调试</div>
              </td>
            </tr>
          </tbody>
        </table>
        <!-- 收口条：钉在卡片底部，行数少时空白留在表格与这条之间，不堆在卡尾 -->
        <div class="foot">
          <span>覆盖 {{ total }} 个实例 · 在线 {{ online }}</span>
          <span>待生效 {{ pending }}</span>
        </div>
      </div>
    </div>

    <!-- 实例登记与配置（CRUD） -->
    <div class="card">
      <div class="ch pad">
        <h2>实例登记与配置</h2>
        <span class="hint">CRUD /gateway-instances · 仅 admin 可写</span>
        <div class="r">
          <button class="btn" type="button" @click="openDialog()">添加实例</button>
        </div>
      </div>
      <table>
        <thead>
          <tr>
            <th>实例</th>
            <th>地址</th>
            <th>环境</th>
            <th>内部令牌</th>
            <th>轮询</th>
            <th style="text-align: right">已生效服务</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td class="sname">{{ row.name }}</td>
            <td class="mono dim">{{ row.baseUrl }}</td>
            <td>
              <span class="st" :class="row.envTag === 'PROD' ? 'ok' : ''">
                <i :style="{ background: row.envTag === 'PROD' ? 'var(--success)' : 'var(--accent)' }"></i>
                {{ row.envTag || 'TEST' }}
              </span>
            </td>
            <td>
              <!-- 只展示末 4 位：能看出「换没换」，也泄露不了令牌本身 -->
              <span
                v-if="row.hasToken"
                class="mono dim"
                v-tip="`已登记，末 4 位 ${row.internalTokenHint ?? ''}`"
              >****{{ row.internalTokenHint }}</span>
              <span v-else class="mono dim">未登记</span>
            </td>
            <td>
              <div style="display: flex; align-items: center; gap: 8px">
                <button
                  class="sw"
                  type="button"
                  role="switch"
                  :aria-checked="row.status === 'ENABLED'"
                  :class="{ on: row.status === 'ENABLED' }"
                  v-tip="row.status === 'ENABLED' ? '点击禁用（暂停轮询）' : '点击启用'"
                  @click="requestToggle(row)"
                ></button>
                <span class="dim">{{ row.status === 'ENABLED' ? '启用' : '禁用' }}</span>
              </div>
            </td>
            <td class="num">{{ svcCount(row) }}</td>
            <td>
              <div class="row-act">
                <button type="button" v-tip="'编辑'" aria-label="编辑" @click="openDialog(row)">
                  <Edit />
                </button>
                <button class="danger" type="button" v-tip="'删除'" aria-label="删除" @click="remove(row)">
                  <Delete />
                </button>
              </div>
            </td>
          </tr>
          <tr v-if="!rows.length && !loading">
            <td colspan="7">
              <div class="empty">还没有登记网关实例</div>
            </td>
          </tr>
        </tbody>
      </table>
      <div class="foot">
        <span>最近刷新 {{ lastRefresh ? timeText(lastRefresh) : '--' }}</span>
        <span v-if="paused">已暂停自动刷新</span>
        <span v-else>每 10 秒自动刷新</span>
      </div>
    </div>

    <el-dialog v-model="dialogVisible" :title="editing ? '编辑实例' : '添加网关实例'" width="520px">
      <el-form label-position="top">
        <el-form-item label="实例名" required>
          <el-input v-model="form.name" placeholder="gateway-sh01" />
        </el-form-item>
        <el-form-item label="地址" required>
          <el-input v-model="form.baseUrl" placeholder="http://10.0.0.1:8090" class="mono-input" />
        </el-form-item>
        <el-form-item label="环境" required>
          <el-radio-group v-model="form.envTag">
            <el-radio value="TEST">TEST</el-radio>
            <el-radio value="PROD">PROD</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="内部令牌" :required="!editing">
          <el-input
            v-model="form.internalToken"
            type="password"
            show-password
            autocomplete="new-password"
            class="mono-input"
            :placeholder="tokenPlaceholder"
          />
          <div class="field-tip">
            各网关在自身配置里定义 xingshu.mcp.gateway.internal-token，这里登记同一个值即可；
            保存后只显示末 4 位，不会回显明文。
          </div>
          <div class="probe">
            <el-button size="small" :loading="testing" @click="testConnection">测试连接</el-button>
            <span v-if="probeMessage" class="probe-msg" :class="probeOk ? 'ok' : 'bad'">{{ probeMessage }}</span>
          </div>
        </el-form-item>
        <el-form-item label="初始状态">
          <el-radio-group v-model="form.status">
            <el-radio value="ENABLED">启用（开始轮询）</el-radio>
            <el-radio value="DISABLED">禁用（暂停轮询）</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存修改' : '添加实例' }}</el-button>
      </template>
    </el-dialog>

    <!-- 拓扑节点详情：点节点展开，避免长清单挤在窄列里 -->
    <el-dialog v-model="detailVisible" class="node-detail" width="560px">
      <template #header>
        <div v-if="detail" class="nd-head">
          <div class="nd-meta">
            <span class="nd-kind mono">{{ detail.kindText }}</span>
            <i class="nd-dot" :class="detail.tone"></i>
            <span class="nd-state" :class="detail.tone">{{ detail.state }}</span>
          </div>
          <h3>{{ detail.name }}</h3>
          <p class="nd-sub mono">{{ detail.sub }}</p>
        </div>
      </template>
      <div v-if="detail" class="nd-body">
        <dl class="nd-rows">
          <div v-for="r in detail.rows" :key="r.label" class="nd-row">
            <dt>{{ r.label }}</dt>
            <dd :class="[{ mono: r.mono }, r.tone ? 't-' + r.tone : '']">{{ r.value }}</dd>
          </div>
        </dl>
        <section v-if="detail.list?.length" class="nd-block">
          <h4>{{ detail.listLabel }}<span class="nd-count">{{ detail.list.length }}</span></h4>
          <div class="nd-chips">
            <span v-for="t in detail.list ?? []" :key="t" class="nd-chip mono">{{ t }}</span>
          </div>
        </section>
        <section v-if="detail.trend?.length" class="nd-block">
          <h4>近 7 天请求<span class="nd-count">{{ detail.trend.length }} 天</span></h4>
          <div class="nd-trend">
            <div
              v-for="p in detail.trend ?? []"
              :key="p.date"
              class="nd-bar"
              :style="{ height: trendBarH(p.requests) }"
              v-tip="`${p.date} · ${p.requests} 次`"
            ></div>
          </div>
        </section>
        <p v-if="!detail.list?.length && !detail.trend?.length" class="nd-empty">没有更多可展开的信息</p>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 同排两卡等高：左侧「发布与生效」固定 3 步 + 说明，右侧「实例巡检」行数随实例数变化。
 * console.scss 里 .grid 是 align-items: start，右侧行数少时会短一截，下方露出页面缺口。
 * 这里改为 stretch，两卡底边齐平。
 * 选择器带 .grid 是为了在权重上压过 .console .grid 的 align-items: start——
 * scoped 样式与全局样式的注入顺序不保证，同级权重会互相覆盖。 */
.grid.two-col {
  align-items: stretch;
}
.card.col {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
/* 说明条 / 统计条钉在卡片底部：内容不足时空白留在主内容区，
 * 而不是堆在卡片末尾形成一块没有边界的空洞。 */
.card.col > .note,
.card.col > .foot {
  margin-top: auto;
}

/* 令牌说明与探测结果：放在输入框下方，避免占用弹窗宽度或挤掉「测试连接」 */
.field-tip {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-tertiary);
}
.probe {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
}
.probe-msg {
  font-size: 12px;
}
.probe-msg.ok {
  color: var(--success-text);
}
.probe-msg.bad {
  color: var(--danger-text);
}

/* ---- 拓扑节点：可点击的视觉与键盘焦点 ----
 * 悬停只提亮边框、不做位移：节点是绝对定位的，位移会让连线落点看起来错位。 */
.clickable {
  cursor: pointer;
  transition:
    border-color var(--duration-hover) var(--ease-out-expo),
    box-shadow var(--duration-hover) var(--ease-out-expo);
}
.clickable:hover {
  border-color: color-mix(in oklab, var(--accent) 55%, var(--border-default));
  box-shadow: var(--shadow-card-hover);
}
.clickable:active {
  box-shadow: none;
}
.clickable:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

/* ---- 节点详情弹框 ---- */
.nd-head {
  padding-right: 8px;
}
.nd-meta {
  display: flex;
  align-items: center;
  gap: 8px;
}
.nd-kind {
  font-size: var(--fs-2xs);
  letter-spacing: 0.09em;
  color: var(--text-tertiary);
}
.nd-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--text-tertiary);
}
.nd-dot.ok {
  background: var(--success);
}
.nd-dot.bad {
  background: var(--danger);
}
.nd-state {
  font-size: var(--fs-2xs);
  color: var(--text-tertiary);
}
.nd-state.ok {
  color: var(--success-text);
}
.nd-state.bad {
  color: var(--danger-text);
}
.nd-head h3 {
  margin: 6px 0 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--text-primary);
  word-break: break-all;
}
.nd-sub {
  margin: 3px 0 0;
  font-size: var(--fs-2xs);
  color: var(--text-tertiary);
  word-break: break-all;
}
.nd-rows {
  margin: 0;
}
.nd-row {
  display: grid;
  grid-template-columns: 88px minmax(0, 1fr);
  gap: 12px;
  padding: 7px 0;
  border-bottom: 1px solid var(--border-default);
  font-size: var(--fs-xs);
  line-height: 1.6;
}
.nd-row:last-child {
  border-bottom: 0;
}
.nd-row dt {
  color: var(--text-tertiary);
}
.nd-row dd {
  margin: 0;
  color: var(--text-primary);
  overflow-wrap: anywhere;
}
.nd-row dd.mono {
  font-family: var(--font-mono);
}
.t-ok {
  color: var(--success-text);
}
.t-bad {
  color: var(--danger-text);
}
.t-dim {
  color: var(--text-tertiary);
}
.nd-block {
  margin-top: 14px;
}
.nd-block h4 {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 8px;
  font-size: var(--fs-2xs);
  font-weight: 500;
  letter-spacing: 0.06em;
  color: var(--text-tertiary);
}
.nd-count {
  font-family: var(--font-mono);
  letter-spacing: 0;
}
.nd-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 176px;
  overflow: auto;
}
.nd-chip {
  padding: 2px 7px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  background: var(--bg-subtle);
  color: var(--text-secondary);
  font-size: var(--fs-2xs);
  line-height: 1.7;
  word-break: break-all;
}
.nd-trend {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  height: 40px;
  padding-bottom: 1px;
  border-bottom: 1px solid var(--border-default);
}
.nd-bar {
  flex: 1;
  min-width: 6px;
  border-radius: 2px 2px 0 0;
  background: color-mix(in oklab, var(--accent) 62%, transparent);
}
.nd-empty {
  margin: 14px 0 0;
  font-size: var(--fs-2xs);
  color: var(--text-tertiary);
}
</style>
