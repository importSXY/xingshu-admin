<script setup lang="ts">
/**
 * 调用日志（原型 05）：全量 MCP 调用记录 → 单次回放
 *  - 左：筛选 + 调用表；右：request_id 详情（网关链路 / JSON-RPC 请求与响应）
 *  - 底部：慢调用 P95 排行
 *  - 后端明细接口未上线时回退示例数据，并在页头标注
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { consoleApi } from '@/api/console'
import { demoCallDetail, demoCalls, demoSlowCalls } from '@/mocks/console'
import { fmtBytes, fmtNum, highlightJson } from '@/utils/json'
import type { CallDetail, CallRecord, CallQuery, SlowCall } from '@/types'

const router = useRouter()

const RANGES = [
  { key: '15m', label: '15 分钟' },
  { key: '1h', label: '1 小时' },
  { key: '24h', label: '24 小时' },
  { key: '7d', label: '7 天' }
]

const range = ref('15m')
const loading = ref(false)
const demoMode = ref(false)

const rows = ref<CallRecord[]>([])
const total = ref(0)
const pageNo = ref(1)
const pageSize = 10

const filters = reactive({
  serverGroup: 'all',
  toolName: '',
  result: 'all' as 'all' | 'success' | 'error',
  instanceName: 'all',
  clientName: 'all',
  requestId: ''
})

const activeId = ref('')
const detail = ref<CallDetail | null>(null)
const detailLoading = ref(false)
const slow = ref<SlowCall[]>([])

const metrics = computed(() => {
  if (demoMode.value) return { total: 312480, fail: 2186, failRate: '0.70', p95: 412, clients: 4 }
  return { total: total.value, fail: null as number | null, failRate: null as string | null, p95: null as number | null, clients: null as number | null }
})

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const rangeText = computed(() => {
  if (!total.value) return '0 条'
  const from = (pageNo.value - 1) * pageSize + 1
  const to = Math.min(pageNo.value * pageSize, total.value)
  return `${from}–${to} / ${fmtNum(total.value)}`
})

/** 示例数据也要跟着筛选走，否则筛选看起来是坏的 */
function filteredDemo(): CallRecord[] {
  return demoCalls.filter((r) => {
    if (filters.serverGroup !== 'all' && r.serverGroup !== filters.serverGroup) return false
    if (filters.toolName && !r.toolName.includes(filters.toolName)) return false
    if (filters.result === 'success' && r.isError) return false
    if (filters.result === 'error' && !r.isError) return false
    if (filters.instanceName !== 'all' && r.instanceName !== filters.instanceName) return false
    if (filters.clientName !== 'all' && r.clientName !== filters.clientName) return false
    if (filters.requestId && !r.requestId.includes(filters.requestId)) return false
    return true
  })
}

async function load(): Promise<void> {
  loading.value = true
  const q: CallQuery = {
    serverGroup: filters.serverGroup === 'all' ? undefined : filters.serverGroup,
    toolName: filters.toolName || undefined,
    result: filters.result,
    instanceName: filters.instanceName === 'all' ? undefined : filters.instanceName,
    clientName: filters.clientName === 'all' ? undefined : filters.clientName,
    requestId: filters.requestId || undefined,
    pageNo: pageNo.value,
    pageSize
  }
  try {
    const res = await consoleApi.calls(q)
    rows.value = res.list ?? []
    total.value = res.total ?? rows.value.length
    demoMode.value = false
  } catch {
    demoMode.value = true
    const list = filteredDemo()
    total.value = list.length
    rows.value = list.slice((pageNo.value - 1) * pageSize, pageNo.value * pageSize)
  } finally {
    loading.value = false
    if (!activeId.value && rows.value.length) select(rows.value[0])
  }
}

async function loadSlow(): Promise<void> {
  try {
    slow.value = await consoleApi.slowCalls()
  } catch {
    slow.value = demoSlowCalls
  }
}

async function select(row: CallRecord): Promise<void> {
  activeId.value = row.requestId
  detailLoading.value = true
  try {
    detail.value = await consoleApi.callDetail(row.requestId)
  } catch {
    detail.value = { ...demoCallDetail, ...row }
  } finally {
    detailLoading.value = false
  }
}

function codeClass(row: CallRecord): string {
  if (row.isError) return row.resultCode.startsWith('5') ? 'bad' : 'warn'
  return 'ok'
}

function onPage(delta: number): void {
  const next = pageNo.value + delta
  if (next < 1 || next > pageCount.value) return
  pageNo.value = next
  activeId.value = ''
  detail.value = null
  load()
}

let timer: ReturnType<typeof setTimeout> | undefined
watch(
  () => [filters.serverGroup, filters.toolName, filters.result, filters.instanceName, filters.clientName, filters.requestId, range.value],
  () => {
    clearTimeout(timer)
    timer = setTimeout(() => {
      pageNo.value = 1
      activeId.value = ''
      detail.value = null
      load()
    }, 280)
  }
)
const requestHtml = computed(() => (detail.value ? highlightJson(detail.value.request) : ''))
const responseHtml = computed(() => (detail.value ? highlightJson(detail.value.response) : ''))

onMounted(() => {
  load()
  loadSlow()
})

function openInDebug(): void {
  if (!detail.value) return
  router.push({ path: '/debug', query: { tool: detail.value.toolName } })
}
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>调用日志</h1>
        <div class="sub">
          全量 MCP 调用记录，按 request_id 回放单次请求的网关链路
          <span v-if="demoMode" class="chip" style="margin-left: 8px">示例数据</span>
        </div>
      </div>
      <div class="acts">
        <div class="seg" role="group" aria-label="时间范围">
          <button
            v-for="r in RANGES"
            :key="r.key"
            type="button"
            :class="{ on: range === r.key }"
            @click="range = r.key"
          >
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
        <div class="lb">调用次数 <span>近 24h</span></div>
        <span class="val">{{ fmtNum(metrics.total) }}<small>次</small></span>
        <div class="ft">4 个实例汇总 · 统计口径为 tools/call</div>
      </div>
      <div class="metric">
        <div class="lb">失败 <span>isError</span></div>
        <span class="val">
          {{ metrics.fail === null ? '--' : fmtNum(metrics.fail) }}
          <small v-if="metrics.failRate">({{ metrics.failRate }}%)</small>
        </span>
        <div class="ft">429 限流 1,204 · 5xx 982</div>
      </div>
      <div class="metric">
        <div class="lb">P95 耗时 <span>ms</span></div>
        <span class="val">{{ metrics.p95 ?? '--' }}<small>ms</small></span>
        <div class="ft">慢调用阈值 800ms</div>
      </div>
      <div class="metric">
        <div class="lb">活跃客户端 <span>API Key</span></div>
        <span class="val">{{ metrics.clients ?? '--' }}<small>个</small></span>
        <div class="ft">近 1 小时有调用</div>
      </div>
    </div>

    <div class="card">
      <div class="fbar">
        <div class="field">
          <label>服务</label>
          <select v-model="filters.serverGroup" class="inp">
            <option value="all">全部分组</option>
            <option value="default">default</option>
            <option value="finance">finance</option>
            <option value="oa">oa</option>
            <option value="cs">cs</option>
          </select>
        </div>
        <div class="field">
          <label>工具</label>
          <input v-model="filters.toolName" class="inp" placeholder="tool_name 前缀" />
        </div>
        <div class="field">
          <label>结果</label>
          <select v-model="filters.result" class="inp">
            <option value="all">全部</option>
            <option value="success">成功</option>
            <option value="error">失败</option>
          </select>
        </div>
        <div class="field">
          <label>实例</label>
          <select v-model="filters.instanceName" class="inp">
            <option value="all">全部实例</option>
            <option value="gw-a">gw-a</option>
            <option value="gw-b">gw-b</option>
            <option value="gw-c">gw-c</option>
          </select>
        </div>
        <div class="field">
          <label>客户端</label>
          <select v-model="filters.clientName" class="inp">
            <option value="all">全部</option>
            <option v-for="c in [...new Set(demoCalls.map((r) => r.clientName))]" :key="c" :value="c">{{ c }}</option>
          </select>
        </div>
        <div class="field">
          <label>request_id</label>
          <input v-model="filters.requestId" class="inp" placeholder="req_…" />
        </div>
      </div>
    </div>

    <div class="grid2 wide">
      <div class="card">
        <div class="ch pad">
          <h2>调用记录</h2>
          <span class="hint">点行查看链路与报文</span>
          <div class="r">
            <span>{{ rangeText }}</span>
          </div>
        </div>
        <div class="tblwrap">
        <table class="table-fit">
          <thead>
            <tr>
              <th>时间</th>
              <th>request_id</th>
              <th>工具</th>
              <th>分组 / 实例</th>
              <th>客户端</th>
              <th style="text-align: right">结果</th>
              <th style="text-align: right">耗时</th>
              <th style="text-align: right">大小</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="row in rows"
              :key="row.requestId"
              :class="{ on: activeId === row.requestId }"
              @click="select(row)"
            >
              <td class="num" style="text-align: left">{{ row.calledAt }}</td>
              <td>
                <span class="mono" style="font-size: 10.5px">{{ row.requestId.replace('req_', '') }}</span>
              </td>
              <td><span class="sname tool-n" :title="row.toolName">{{ row.toolName }}</span></td>
              <td><span class="mono" style="font-size: 10.5px">{{ row.serverGroup }}/{{ row.instanceName }}</span></td>
              <td>{{ row.clientName }}</td>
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
              <td colspan="8">
                <div class="empty">当前筛选下没有调用记录</div>
              </td>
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
          <span class="hint">{{ detailLoading ? '加载中…' : detail?.requestId?.replace('req_', '') || '未选择' }}</span>
        </div>
        <template v-if="detail">
          <div class="chain vert">
            <template v-for="(n, i) in detail.trace" :key="n.name">
              <div class="n">
                <b>{{ n.name }}</b>
                {{ n.detail }} · {{ n.costMs }}ms
              </div>
              <span v-if="i < detail.trace.length - 1" class="a"></span>
            </template>
          </div>
          <div class="sec">请求 · tools/call</div>
          <div class="code" style="margin: 0 15px 10px; max-height: 176px" v-html="requestHtml"></div>
          <div class="sec">响应 · {{ detail.resultCode }} {{ detail.isError ? 'isError' : 'OK' }}</div>
          <div class="code" style="margin: 0 15px 10px; max-height: 176px" v-html="responseHtml"></div>
          <div class="kv"><span>耗时</span><b>{{ detail.latencyMs }} ms</b></div>
          <div class="kv"><span>响应大小</span><b>{{ fmtBytes(detail.responseBytes) }}</b></div>
          <div class="kv"><span>客户端</span><b>{{ detail.clientName }}</b></div>
          <div class="kv"><span>密钥前缀</span><b>{{ detail.apiKeyPrefix || '--' }}</b></div>
          <div class="kv" style="border-bottom: 1px solid var(--border-default)">
            <span>实例</span><b>{{ detail.instanceName }}</b>
          </div>
          <div class="pad" style="display: flex; gap: 8px; justify-content: flex-end">
            <button type="button" class="btn ghost" @click="select(detail)">查看链路</button>
            <button type="button" class="btn pri" @click="openInDebug">在调试台打开 →</button>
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
        <span class="hint">P95 &gt; 800ms</span>
        <div class="r">按 P95 降序</div>
      </div>
      <table>
        <thead>
          <tr>
            <th>工具</th>
            <th>服务</th>
            <th style="text-align: right">P95</th>
            <th style="text-align: right">最大</th>
            <th style="text-align: right">调用数</th>
            <th>分布</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="s in slow" :key="s.toolName">
            <td><span class="sname">{{ s.toolName }}</span></td>
            <td class="mono">{{ s.service }}</td>
            <td class="num">{{ fmtNum(s.p95Ms) }} ms</td>
            <td class="num">{{ fmtNum(s.maxMs) }} ms</td>
            <td class="num">{{ fmtNum(s.calls) }}</td>
            <td>
              <div class="pbar">
                <div class="t">
                  <i
                    :class="s.p95Ms >= 1500 ? 'bad' : 'warn'"
                    :style="{ width: Math.min(100, (s.p95Ms / 2000) * 100) + '%', background: s.p95Ms >= 1500 ? 'var(--danger)' : 'var(--warning)' }"
                  ></i>
                </div>
                <span>{{ Math.round((s.p95Ms / 2000) * 100) }}%</span>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>
