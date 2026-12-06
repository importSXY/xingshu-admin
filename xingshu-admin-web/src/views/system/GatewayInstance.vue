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
import type { GatewayInstance, InstanceMetrics, MonitorOverview } from '@/types'

const app = useAppStore()
const loading = ref(true)
const refreshing = ref(false)
const paused = ref(false)
const loadError = ref('')
const rows = ref<GatewayInstance[]>([])
const metrics = ref<InstanceMetrics[]>([])
const overview = ref<MonitorOverview | null>(null)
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
    const [ins, ov] = await Promise.all([monitorApi.instances(), monitorApi.overview()])
    metrics.value = ins ?? []
    overview.value = ov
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

/* ---- 拓扑：控制面 → 网关 → 分组 → 消费端 ---- */
const gwNodes = computed(() =>
  rows.value.map((r) => {
    const s = statusOf(r)
    return {
      id: r.id,
      name: r.name,
      label: s === 'UNKNOWN' ? '--' : s,
      tone: s === 'ONLINE' ? 'ok' : s === 'OFFLINE' ? 'bad' : 'dim'
    }
  })
)
const grpNodes = computed(() =>
  groups.value.map((g) => {
    const rateText = g.successRate >= 100 ? '100' : g.successRate.toFixed(1)
    // 条形颜色按展示值判定，避免 99.46 显示为 99.5 却仍算作告警
    const shown = Number(rateText)
    return {
      name: g.service,
      calls: formatNumber(g.calls),
      rate: Math.max(0, Math.min(100, g.successRate)),
      rateText,
      tone: shown >= 99.5 ? 'var(--success)' : shown >= 95 ? 'var(--warning)' : 'var(--danger)'
    }
  })
)
const gwYs = computed(() =>
  gwNodes.value.length ? gwNodes.value.map((_, i) => ((i + 0.5) / gwNodes.value.length) * 100) : []
)
const grpYs = computed(() =>
  grpNodes.value.length ? grpNodes.value.map((_, i) => ((i + 0.5) / grpNodes.value.length) * 100) : []
)
/** 画布高度：装得下最多的一列，同时不低于原型 318px */
const topoHeight = computed(() =>
  Math.max(318, gwNodes.value.length * 45 + 40, grpNodes.value.length * 72 + 40)
)

/* 列边界（与 .canvas 的 15/8/12/11/17/19/18% 栅格一一对应） */
const X = { cp: 15, bus1: 19, gwL: 23, gwR: 35, bus2: 40.5, grpL: 46, grpR: 63, bus3: 72.5, con: 82 }
const topoPaths = computed(() => {
  const gys = gwYs.value
  const rys = grpYs.value
  const out: string[] = []
  if (gys.length) {
    out.push(`M${X.cp} 50 H${X.bus1}`)
    out.push(`M${X.bus1} ${gys[0]} V${gys[gys.length - 1]}`)
    if (gys[0] > 50) out.push(`M${X.bus1} 50 V${gys[0]}`)
    if (gys[gys.length - 1] < 50) out.push(`M${X.bus1} 50 V${gys[gys.length - 1]}`)
    gys.forEach((y) => out.push(`M${X.bus1} ${y} H${X.gwL}`))
  }
  if (rys.length) {
    if (gys.length) {
      gys.forEach((y) => out.push(`M${X.gwR} ${y} H${X.bus2}`))
      out.push(`M${X.bus2} ${Math.min(gys[0], rys[0])} V${Math.max(gys[gys.length - 1], rys[rys.length - 1])}`)
    } else {
      out.push(`M${X.cp} 50 H${X.bus2}`)
      out.push(`M${X.bus2} ${Math.min(50, rys[0])} V${rys[rys.length - 1]}`)
    }
    rys.forEach((y) => out.push(`M${X.bus2} ${y} H${X.grpL}`))
    out.push(`M${X.grpR} 50 H${X.con}`)
    out.push(`M${X.bus3} ${rys[0]} V${rys[rys.length - 1]}`)
    if (rys[0] > 50) out.push(`M${X.bus3} 50 V${rys[0]}`)
    if (rys[rys.length - 1] < 50) out.push(`M${X.bus3} 50 V${rys[rys.length - 1]}`)
  } else if (gys.length) {
    out.push(`M${X.gwR} 50 H${X.con}`)
  } else {
    out.push(`M${X.cp} 50 H${X.con}`)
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
  status: 'ENABLED' as 'ENABLED' | 'DISABLED'
})
const saving = ref(false)

function openDialog(row?: GatewayInstance) {
  editing.value = row ?? null
  form.value = row
    ? { name: row.name, baseUrl: row.baseUrl, envTag: row.envTag ?? 'TEST', status: row.status ?? 'ENABLED' }
    : { name: '', baseUrl: 'http://', envTag: 'TEST', status: 'ENABLED' }
  dialogVisible.value = true
}

async function save() {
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
        <span class="hint">由运行时 serviceList 生成 · 轮询周期 10s</span>
        <div class="r">
          <span class="st ok"><i></i>在线 {{ online }}</span>
          <span class="st bad"><i></i>未在线 {{ pending }}</span>
          <span class="mono">POST /mcp</span>
        </div>
      </div>
      <div class="canvas" :style="{ height: topoHeight + 'px' }">
        <svg class="links" viewBox="0 0 100 100" preserveAspectRatio="none" fill="none" aria-hidden="true">
          <path v-for="(d, i) in topoPaths" :key="i" :d="d" stroke-width="1" vector-effect="non-scaling-stroke" />
        </svg>

        <div class="lane col-cp">
          <div class="node cp">
            <div class="tg">CONTROL PLANE</div>
            <b>星枢管理平台</b>
            <div class="m">admin-service · 发布 / 上线 / 审计</div>
          </div>
        </div>

        <div class="lane col-gw">
          <div v-for="g in gwNodes" :key="g.id" class="gw" :class="{ bad: g.tone === 'bad' }">
            <i
              :style="{
                background: g.tone === 'ok' ? 'var(--success)' : g.tone === 'bad' ? 'var(--danger)' : 'var(--c-dim)'
              }"
            ></i>
            <span :title="g.name">{{ g.name }}</span>
            <em :class="g.tone">{{ g.label }}</em>
          </div>
          <div v-if="!gwNodes.length" class="empty">暂未登记实例</div>
        </div>

        <div class="lane col-grp">
          <div v-for="g in grpNodes" :key="g.name" class="grp">
            <div class="t">
              <b :title="g.name">{{ g.name }}</b>
              <em>{{ g.calls }} 次</em>
            </div>
            <div class="d">成功率 {{ g.rateText }}%</div>
            <div class="ln">
              <i :style="{ width: g.rate + '%', background: g.tone }"></i>
            </div>
          </div>
          <div v-if="!grpNodes.length" class="empty">暂无服务清单</div>
        </div>

        <div class="lane col-con">
          <div class="node data">
            <div class="tg">DATA CONSUMERS</div>
            <b>Agent 客户端</b>
            <div class="m">
              Streamable HTTP<br />
              最近刷新 {{ lastRefresh ? timeText(lastRefresh) : '--' }}
            </div>
          </div>
        </div>
      </div>
      <div class="legend">
        <span><i class="lg-dot ok"></i>在线实例</span>
        <span><i class="lg-dot bad"></i>未在线（离线 / 禁用）</span>
        <span><span class="ln"></span>控制面下发 / 数据面暴露</span>
        <span class="mono" style="margin-left: auto">
          实例 {{ total }} · 服务 {{ serviceNames.length }} · 工具 {{ totalTools }}
        </span>
      </div>
    </div>

    <div class="grid" style="grid-template-columns: 1fr 1.45fr">
      <!-- 生效校验：由在线数 / serviceList 回读情况推导 -->
      <div class="card">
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
      <div class="card">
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
              <td class="num" :title="timeText(runtime(row.id)?.lastSuccessTime)">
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
              <div style="display: flex; align-items: center; gap: 8px">
                <button
                  class="sw"
                  type="button"
                  role="switch"
                  :aria-checked="row.status === 'ENABLED'"
                  :class="{ on: row.status === 'ENABLED' }"
                  :title="row.status === 'ENABLED' ? '点击禁用（暂停轮询）' : '点击启用'"
                  @click="requestToggle(row)"
                ></button>
                <span class="dim">{{ row.status === 'ENABLED' ? '启用' : '禁用' }}</span>
              </div>
            </td>
            <td class="num">{{ svcCount(row) }}</td>
            <td>
              <div class="row-act">
                <button type="button" title="编辑" aria-label="编辑" @click="openDialog(row)">
                  <Edit />
                </button>
                <button class="danger" type="button" title="删除" aria-label="删除" @click="remove(row)">
                  <Delete />
                </button>
              </div>
            </td>
          </tr>
          <tr v-if="!rows.length && !loading">
            <td colspan="6">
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
  </div>
</template>
