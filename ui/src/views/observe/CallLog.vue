<script setup lang="ts">
/**
 * 调用日志（PRD：调用明细）。
 *
 * 数据源：管理端 `/api/v1/call-logs`，由网关批量异步上报（保留 90 天）。
 * 网关只上报 tools/call 与失败请求，且不落报文；详情展示链路与拒绝原因。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { consoleApi } from '@/api/console'
import { fmtBytes, fmtNum } from '@/utils/json'
import type { CallDetail, CallQuery, CallRecord, CallStats, GroupInfo, SlowCall, Tenant } from '@/types'

const RANGES = [
  { key: '15m', label: '15 分钟', minutes: 15 },
  { key: '1h', label: '1 小时', minutes: 60 },
  { key: '24h', label: '24 小时', minutes: 60 * 24 },
  { key: '7d', label: '7 天', minutes: 60 * 24 * 7 }
]

const loading = ref(false)
const range = ref('15m')

const tenants = ref<Tenant[]>([])
const groups = ref<GroupInfo[]>([])
const rows = ref<CallRecord[]>([])
const total = ref(0)
const pageNo = ref(1)
const pageSize = 20
const stats = ref<CallStats>({ total: 0, blocked: 0, throttled: 0 })

const filters = reactive({
  requestId: '',
  tenantId: 'all' as 'all' | number,
  serverGroup: 'all',
  toolName: '',
  keyPrefix: '',
  clientName: '',
  result: 'all'
})

const activeId = ref<number | null>(null)
const detail = ref<CallDetail | null>(null)
const detailLoading = ref(false)
const slow = ref<SlowCall[]>([])

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const rangeText = computed(() => {
  if (!total.value) return '0 条'
  const from = (pageNo.value - 1) * pageSize + 1
  const to = Math.min(pageNo.value * pageSize, total.value)
  return `${from}–${to} / ${fmtNum(total.value)}`
})
/** 当前时间范围的分钟数：明细 from 与指标卡窗口共用，避免两处各算一套 */
const rangeMinutes = computed(() => RANGES.find((r) => r.key === range.value)?.minutes ?? 15)
const rangeLabel = computed(() => RANGES.find((r) => r.key === range.value)?.label ?? '15 分钟')

/** 当前页统计：后端未提供按页聚合，页内均值只作为快速感知 */
const pageAvg = computed(() => {
  if (!rows.value.length) return null
  return Math.round(rows.value.reduce((s, r) => s + r.latencyMs, 0) / rows.value.length)
})

/** 本地无时区的 ISO 秒级时间，后端按 LocalDateTime 解析 */
function localIso(date: Date): string {
  const pad = (n: number): string => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(
    date.getMinutes()
  )}:${pad(date.getSeconds())}`
}

function rangeFrom(): string {
  return localIso(new Date(Date.now() - rangeMinutes.value * 60_000))
}

function fmtTime(value?: string | null): string {
  return value ? value.replace('T', ' ').slice(0, 19) : '--'
}

function buildQuery(): CallQuery {
  return {
    requestId: filters.requestId.trim() || undefined,
    tenantId: filters.tenantId === 'all' ? undefined : filters.tenantId,
    serverGroup: filters.serverGroup === 'all' ? undefined : filters.serverGroup,
    toolName: filters.toolName.trim() || undefined,
    keyPrefix: filters.keyPrefix.trim() || undefined,
    clientName: filters.clientName.trim() || undefined,
    result: filters.result,
    from: rangeFrom(),
    pageNo: pageNo.value,
    pageSize
  }
}

async function load(): Promise<void> {
  loading.value = true
  try {
    const res = await consoleApi.calls(buildQuery())
    rows.value = res.list ?? []
    total.value = res.total ?? rows.value.length
  } catch {
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
  if (!rows.value.length) {
    activeId.value = null
    detail.value = null
  } else if (!activeId.value || !rows.value.some((r) => r.id === activeId.value)) {
    await select(rows.value[0])
  }
}

async function loadSlow(): Promise<void> {
  try {
    slow.value = await consoleApi.slowCalls(rangeMinutes.value, 5)
  } catch {
    slow.value = []
  }
}

async function loadStats(): Promise<void> {
  try {
    stats.value = await consoleApi.callStats(rangeMinutes.value)
  } catch {
    stats.value = { total: 0, blocked: 0, throttled: 0 }
  }
}

async function select(row: CallRecord): Promise<void> {
  activeId.value = row.id
  detailLoading.value = true
  try {
    detail.value = await consoleApi.callDetail(row.id)
  } catch {
    detail.value = null
  } finally {
    detailLoading.value = false
  }
}

function codeClass(row: CallRecord): string {
  if (!row.error) return 'ok'
  return row.resultCode.startsWith('5') ? 'bad' : 'warn'
}

function onPage(delta: number): void {
  const next = pageNo.value + delta
  if (next < 1 || next > pageCount.value) return
  pageNo.value = next
  activeId.value = null
  detail.value = null
  load()
}

let timer: ReturnType<typeof setTimeout> | undefined
watch(
  () => [
    filters.requestId,
    filters.tenantId,
    filters.serverGroup,
    filters.toolName,
    filters.keyPrefix,
    filters.clientName,
    filters.result,
    range.value
  ],
  () => {
    clearTimeout(timer)
    timer = setTimeout(() => {
      pageNo.value = 1
      activeId.value = null
      detail.value = null
      load()
      loadStats()
      loadSlow()
    }, 280)
  }
)

onMounted(async () => {
  try {
    const [t, g] = await Promise.all([consoleApi.tenants(), consoleApi.groups()])
    tenants.value = t
    groups.value = g
  } catch {
    // 筛选项加载失败不阻塞明细查询
  }
  await Promise.all([load(), loadSlow(), loadStats()])
})
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>调用日志</h1>
        <div class="sub">tools/call 与失败请求全量落库，按主键回放链路与拒绝原因</div>
      </div>
      <div class="acts">
        <div class="seg" role="group" aria-label="时间范围">
          <button v-for="r in RANGES" :key="r.key" type="button" :class="{ on: range === r.key }" @click="range = r.key">
            {{ r.label }}
          </button>
        </div>
        <button type="button" class="btn" :disabled="loading" @click="load()">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">窗口调用 <span>TOTAL</span></div>
        <span class="val">{{ fmtNum(stats.total) }}<small>条</small></span>
        <div class="ft">近 {{ rangeLabel }} · 按时间倒序</div>
      </div>
      <div class="metric">
        <div class="lb">被拦截 <span>BLOCKED</span></div>
        <span class="val">{{ fmtNum(stats.blocked) }}<small>条</small></span>
        <div class="ft">401 / 403 鉴权拒绝</div>
      </div>
      <div class="metric">
        <div class="lb">限流 <span>429</span></div>
        <span class="val">{{ fmtNum(stats.throttled) }}<small>条</small></span>
        <div class="ft">密钥或分组 rpm 超限</div>
      </div>
      <div class="metric">
        <div class="lb">当前页均值 <span>LATENCY</span></div>
        <span class="val">{{ pageAvg ?? '--' }}<small>ms</small></span>
        <div class="ft">页内 {{ rows.length }} 条</div>
      </div>
    </div>

    <div class="card">
      <div class="fbar">
        <div class="field">
          <label>request_id</label>
          <input v-model="filters.requestId" class="inp" placeholder="精确匹配" />
        </div>
        <div class="field">
          <label>租户</label>
          <el-select v-model="filters.tenantId" style="width: 100%">
            <el-option label="全部租户" value="all" />
            <el-option v-for="t in tenants" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
        </div>
        <div class="field">
          <label>分组</label>
          <el-select v-model="filters.serverGroup" style="width: 100%">
            <el-option label="全部分组" value="all" />
            <el-option v-for="g in groups" :key="g.name" :label="g.name" :value="g.name" />
          </el-select>
        </div>
        <div class="field">
          <label>工具</label>
          <input v-model="filters.toolName" class="inp" placeholder="工具名精确匹配" />
        </div>
        <div class="field">
          <label>密钥前缀</label>
          <input v-model="filters.keyPrefix" class="inp" placeholder="xs_live_…" />
        </div>
        <div class="field">
          <label>客户端</label>
          <input v-model="filters.clientName" class="inp" placeholder="模糊匹配" />
        </div>
        <div class="field">
          <label>结果</label>
          <el-select v-model="filters.result" style="width: 100%">
            <el-option label="全部" value="all" />
            <el-option label="成功" value="success" />
            <el-option label="失败" value="error" />
            <el-option label="限流 429" value="429" />
          </el-select>
        </div>
      </div>
    </div>

    <div class="grid2 wide">
      <div class="card">
        <div class="ch pad">
          <h2>调用记录</h2>
          <span class="hint">点行查看链路与拒绝原因</span>
          <div class="r">{{ rangeText }}</div>
        </div>
        <div class="tblwrap">
          <table class="table-fit">
            <thead>
              <tr>
                <th>时间</th>
                <th>request_id</th>
                <th>工具</th>
                <th>分组</th>
                <th>租户</th>
                <th>客户端</th>
                <th style="text-align: right">结果</th>
                <th style="text-align: right">耗时</th>
                <th style="text-align: right">大小</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in rows"
                :key="row.id"
                :class="{ on: activeId === row.id }"
                @click="select(row)"
              >
                <td class="num" style="text-align: left">{{ fmtTime(row.calledAt) }}</td>
                <td>
                  <span class="mono" style="font-size: var(--fs-xs)">{{ row.requestId }}</span>
                </td>
                <td><span class="sname tool-n" :title="row.toolName">{{ row.toolName || row.method || '--' }}</span></td>
                <td class="mono">{{ row.serverGroup || '--' }}</td>
                <td>{{ row.tenantName || '--' }}</td>
                <td>{{ row.clientName || '--' }}</td>
                <td style="text-align: right">
                  <span class="st" :class="codeClass(row)"><i></i>{{ row.resultCode }}</span>
                </td>
                <td class="num">
                  <span
                    :style="{
                      color:
                        row.latencyMs >= 1500
                          ? 'var(--danger-text)'
                          : row.latencyMs >= 800
                            ? 'var(--warning-text)'
                            : undefined
                    }"
                    >{{ row.latencyMs }}</span
                  >
                </td>
                <td class="num">{{ fmtBytes(row.responseBytes) }}</td>
              </tr>
              <tr v-if="!rows.length && !loading">
                <td colspan="9"><div class="empty">当前筛选下没有调用记录</div></td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="foot">
          <span>{{ rangeText }}</span>
          <span style="display: flex; gap: 6px">
            <button type="button" class="btn ghost" :disabled="pageNo <= 1" @click="onPage(-1)">上一页</button>
            <button type="button" class="btn ghost" :disabled="pageNo >= pageCount" @click="onPage(1)">下一页</button>
          </span>
        </div>
      </div>

      <div class="card">
        <div class="ch pad">
          <h2>调用详情</h2>
          <span class="hint">{{ detailLoading ? '加载中…' : detail?.log.requestId || '未选择' }}</span>
        </div>
        <template v-if="detail">
          <div class="chain vert">
            <template v-for="(n, i) in detail.chain" :key="n.name">
              <div class="n">
                <b>{{ n.name }}</b>
                {{ n.detail }}<template v-if="n.costMs"> · {{ n.costMs }}ms</template>
              </div>
              <span v-if="i < detail.chain.length - 1" class="a"></span>
            </template>
          </div>
          <div class="kv"><span>方法</span><b>{{ detail.log.method || '--' }}</b></div>
          <div class="kv"><span>工具</span><b>{{ detail.log.toolName || '--' }}</b></div>
          <div class="kv"><span>分组</span><b>{{ detail.log.serverGroup || '--' }}</b></div>
          <div class="kv"><span>服务</span><b>{{ detail.log.service || '--' }}</b></div>
          <div class="kv"><span>租户</span><b>{{ detail.log.tenantName || '--' }}</b></div>
          <div class="kv"><span>密钥前缀</span><b>{{ detail.log.keyPrefix || '--' }}</b></div>
          <div class="kv"><span>客户端</span><b>{{ detail.log.clientName || '--' }}</b></div>
          <div class="kv"><span>来源地址</span><b>{{ detail.log.remoteAddr || '--' }}</b></div>
          <div class="kv"><span>实例</span><b>{{ detail.log.instanceId || '--' }}</b></div>
          <div class="kv"><span>结果</span><b>{{ detail.log.resultCode }} · {{ detail.log.error ? '失败' : '成功' }}</b></div>
          <div v-if="detail.log.rejectReason" class="kv">
            <span>拒绝原因</span><b>{{ detail.log.rejectReason }}</b>
          </div>
          <div class="kv"><span>耗时</span><b>{{ detail.log.latencyMs }} ms</b></div>
          <div class="kv"><span>响应大小</span><b>{{ fmtBytes(detail.log.responseBytes) }}</b></div>
          <div class="kv" style="border-bottom: 1px solid var(--border-default)">
            <span>时间</span><b>{{ fmtTime(detail.log.calledAt) }}</b>
          </div>
          <div class="pad" style="display: flex; gap: 8px; justify-content: flex-end">
            <button type="button" class="btn ghost" @click="select(detail.log)">重新加载</button>
          </div>
        </template>
        <div v-else class="pad">
          <div class="empty">选择左侧任意一行查看请求链路</div>
        </div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>慢调用 Top 5</h2>
        <span class="hint">近 {{ rangeLabel }} · 按平均耗时降序</span>
        <div class="r">平均 / 最大 / 次数</div>
      </div>
      <table>
        <thead>
          <tr>
            <th>工具</th>
            <th>分组</th>
            <th style="text-align: right">平均</th>
            <th style="text-align: right">最大</th>
            <th style="text-align: right">调用数</th>
            <th>分布</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="s in slow" :key="`${s.serverGroup}/${s.toolName}`">
            <td><span class="sname">{{ s.toolName }}</span></td>
            <td class="mono">{{ s.serverGroup || '--' }}</td>
            <td class="num">{{ fmtNum(s.avgMs) }} ms</td>
            <td class="num">{{ fmtNum(s.maxMs) }} ms</td>
            <td class="num">{{ fmtNum(s.calls) }}</td>
            <td>
              <div class="pbar">
                <div class="t">
                  <i
                    :style="{
                      width: Math.min(100, (s.avgMs / 2000) * 100) + '%',
                      background: s.avgMs >= 1500 ? 'var(--danger)' : 'var(--warning)'
                    }"
                  ></i>
                </div>
                <span>{{ Math.round(Math.min(100, (s.avgMs / 2000) * 100)) }}%</span>
              </div>
            </td>
          </tr>
          <tr v-if="!slow.length">
            <td colspan="6"><div class="empty">近 {{ rangeLabel }} 没有慢调用记录</div></td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
/* 「调用记录」固定 20 行，通常比右侧「调用详情」高一截；
 * console.scss 的 .grid2 是 align-items: start（各按内容高度收口），
 * 于是详情卡下方空出一条页面级空洞——翻页换到行数少的一位还会上下跳。
 * 改成 stretch：两卡底边对齐，差值收进卡内不放逐到页面上。
 *   左卡：表格区吃满剩余高度，分页条自然留在底部；
 *   右卡：多出来的高度停在按钮行上方（按钮吸底），有边框收口。 */
.console .grid2.wide {
  align-items: stretch;
}
.grid2.wide > .card {
  display: flex;
  flex-direction: column;
}
.grid2.wide > .card > .tblwrap {
  flex: 1;
}
.grid2.wide > .card > .foot,
.grid2.wide > .card > .pad:last-child:has(.btn) {
  margin-top: auto;
}
</style>
