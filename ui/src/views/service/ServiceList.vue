<script setup lang="ts">
/**
 * 服务与工具（原型 03）：按生命周期分栏的看板 + 分组概览 + 客户端接入 + 服务目录
 *  - 看板三栏：已上线 / 已注册未上线 / 需处理（在线且成功率 < 99% 的告警投影，不改变上线归属）
 *  - 成功率与调用量来自 /monitor/overview；接入配置来自 /mcp-services/{name}/connection
 *  - 草稿只存在于导入向导的本地流程，后端无草稿态，因此不虚构「草稿」栏
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { serviceApi } from '@/api/service'
import { monitorApi } from '@/api/monitor'
import { copyText as copyToClipboard } from '@/utils/clipboard'
import { display, formatNumber, nextVersion } from '@/utils/format'
import { confirmByName, showOpResult } from '@/composables/operation'
import type { MonitorOverview, ServiceConnection, ServiceListItem } from '@/types'

const router = useRouter()

const loading = ref(true)
const rows = ref<ServiceListItem[]>([])
const overview = ref<MonitorOverview | null>(null)
const keyword = ref('')
const status = ref<'all' | 'online' | 'offline' | 'issue'>('all')
const loadError = ref('')

/* ---- 指标合并 ---- */
const metricsMap = computed(() => new Map((overview.value?.services ?? []).map((s) => [s.service, s])))
function rateOf(name: string): number | null {
  const m = metricsMap.value.get(name)
  return m ? m.successRate : null
}
function callsOf(name: string): number | null {
  const m = metricsMap.value.get(name)
  return m ? m.calls : null
}
function rateText(name: string): string {
  const r = rateOf(name)
  if (r == null) return '成功率 --'
  return `成功率 ${r >= 100 ? '100' : r.toFixed(1)}%`
}
function rateTone(name: string): string {
  const r = rateOf(name)
  if (r == null) return 'var(--c-dim)'
  return r >= 99 ? 'var(--success)' : r >= 95 ? 'var(--warning)' : 'var(--danger)'
}

/* ---- 分类 ---- */
const onlineRows = computed(() => rows.value.filter((r) => r.status === 'online'))
const registeredRows = computed(() => rows.value.filter((r) => r.status !== 'online'))
const issueRows = computed(() =>
  rows.value.filter((r) => r.status === 'online' && rateOf(r.name) != null && (rateOf(r.name) as number) < 99)
)
const issueNames = computed(() => new Set(issueRows.value.map((r) => r.name)))

const filtered = computed(() =>
  rows.value.filter((r) => {
    const kw = keyword.value.trim().toLowerCase()
    if (kw && !`${r.name} ${r.description ?? ''} ${r.owner ?? ''}`.toLowerCase().includes(kw)) return false
    if (status.value === 'online' && r.status !== 'online') return false
    if (status.value === 'offline' && r.status === 'online') return false
    if (status.value === 'issue' && !issueRows.value.some((i) => i.name === r.name)) return false
    return true
  })
)

/**
 * 看板按同一筛选结果分栏，保持空栏以维持结构。
 * 生命周期（上线/未上线）与健康度（需处理）是两个维度：「需处理」栏是在线服务的告警投影，
 * 不再把服务从「已上线」里摘走，否则服务明明在线却显示「已上线 0」，容易误判。
 */
const lanes = computed(() => {
  const pick = (pred: (r: ServiceListItem) => boolean) => filtered.value.filter(pred)
  return [
    {
      key: 'online',
      title: '已上线',
      color: 'var(--success)',
      hint: '',
      rows: pick((r) => r.status === 'online'),
      tools: 0
    },
    {
      key: 'registered',
      title: '已注册未上线',
      color: 'var(--c-dim)',
      hint: '',
      rows: pick((r) => r.status !== 'online'),
      tools: 0
    },
    {
      key: 'issue',
      title: '需处理',
      color: 'var(--warning)',
      hint: '在线告警视图',
      rows: pick((r) => r.status === 'online' && issueNames.value.has(r.name)),
      tools: 0
    }
  ].map((l) => ({ ...l, tools: l.rows.reduce((n, r) => n + (r.toolCount || 0), 0) }))
})

/* ---- 分组折叠：目录并入分组后不再分页，靠收起分组控制长度 ---- */
/** 只记「收起」的分组名：默认全部展开，之后新增的分组也自然是展开态 */
const collapsedGroups = ref<string[]>([])
const isOpen = (g: string) => !collapsedGroups.value.includes(g)
function toggleGroup(g: string) {
  collapsedGroups.value = isOpen(g)
    ? [...collapsedGroups.value, g]
    : collapsedGroups.value.filter((x) => x !== g)
}
/** 选中服务时展开它所在分组：看板上点到的服务若落在收起的分组里，会自动展开 */
function expandGroup(g: string) {
  if (!isOpen(g)) collapsedGroups.value = collapsedGroups.value.filter((x) => x !== g)
}
function collapseAll() {
  collapsedGroups.value = groupStats.value.map((g) => g.group)
}
function expandAll() {
  collapsedGroups.value = []
}

/* ---- 加载 ---- */
async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await serviceApi.list({ pageNo: 1, pageSize: 500, search: keyword.value || undefined, searchType: 'blur' })
    rows.value = data?.list ?? []
  } catch {
    loadError.value = '读取 Nacos 服务列表失败'
    rows.value = []
  } finally {
    loading.value = false
  }
  try {
    overview.value = await monitorApi.overview()
  } catch {
    overview.value = null
  }
  if (!selected.value && onlineRows.value.length) selectSvc(onlineRows.value[0])
}

onMounted(load)

function goDetail(row: ServiceListItem) {
  router.push(`/service/${encodeURIComponent(row.name)}`)
}
function goEdit(row: ServiceListItem) {
  router.push(`/service/${encodeURIComponent(row.name)}/edit`)
}

/* ---- 客户端接入 ---- */
const selected = ref<ServiceListItem | null>(null)
const conn = ref<ServiceConnection | null>(null)
const connError = ref('')
const connLoading = ref(false)
/** 选中的网关实例：同分组多实例是同一个虚拟 Server，任选其一即可 */
const candidateIndex = ref(0)
const selectedCandidate = computed(() => {
  const list = conn.value?.candidates ?? []
  return list[candidateIndex.value] ?? list[0] ?? null
})

async function selectSvc(row: ServiceListItem) {
  selected.value = row
  expandGroup(row.serverGroup || 'default')
  conn.value = null
  connError.value = ''
  candidateIndex.value = 0
  if (row.status !== 'online') {
    connError.value = '服务尚未上线，网关暂无接入端点'
    return
  }
  connLoading.value = true
  try {
    conn.value = await serviceApi.connection(row.name, { silent: true })
  } catch {
    connError.value = '读取接入信息失败（网关实例可能离线）'
  } finally {
    connLoading.value = false
  }
}

const configText = computed(() => {
  const target = selectedCandidate.value
  if (!conn.value || !target) return ''
  return JSON.stringify(
    {
      mcpServers: {
        [`xingshu-${conn.value.group || 'default'}`]: {
          url: target.url,
          headers: { Authorization: 'Bearer <your-api-key>' }
        }
      }
    },
    null,
    2
  )
})

async function copyConfig() {
  if (!configText.value) return
  if (await copyToClipboard(configText.value)) {
    ElMessage.success('已复制接入配置')
  } else {
    ElMessage.error('复制失败，请手动选中代码块')
  }
}

/* ---- 分组 + 组内服务：统计与明细同一份数据，避免两处口径不一致 ---- */
const groupStats = computed(() => {
  const map = new Map<
    string,
    { group: string; services: number; tools: number; online: number; rows: ServiceListItem[] }
  >()
  // 用筛选结果而不是全量：搜索 / 状态筛选后，组内条数与组内明细同时收敛
  filtered.value.forEach((r) => {
    const g = r.serverGroup || 'default'
    const cur = map.get(g) ?? { group: g, services: 0, tools: 0, online: 0, rows: [] }
    cur.services += 1
    cur.tools += r.toolCount || 0
    if (r.status === 'online') cur.online += 1
    cur.rows.push(r)
    map.set(g, cur)
  })
  return [...map.values()].sort((a, b) => b.services - a.services)
})

/** 组内合计：卡底统计条用，和组头一样跟着筛选结果走 */
const summary = computed(() => {
  const tools = groupStats.value.reduce((n, g) => n + g.tools, 0)
  const online = groupStats.value.reduce((n, g) => n + g.online, 0)
  const services = filtered.value.length
  return {
    tools,
    online,
    services,
    rate: services ? Math.round((online / services) * 100) : 0
  }
})

/* ---- 生命周期操作（沿用原有确认流） ---- */
async function onOffline(row: ServiceListItem) {
  try {
    await confirmByName({
      name: row.name,
      tip: `下线后 Agent 不再可见该服务，进行中的调用不受影响。请输入服务名 ${row.name} 确认。`
    })
    const r = await serviceApi.offline(row.name)
    showOpResult(r, '已提交下线')
    pollEffective(row.name, 'registered')
  } catch {
    /* 用户取消 */
  }
}

async function onOnline(row: ServiceListItem) {
  try {
    await ElMessageBox.confirm(`上线后 Agent 将可见该服务 ${row.name}。`, '确认上线', {
      confirmButtonText: '上线服务',
      cancelButtonText: '取消'
    })
    const r = await serviceApi.online(row.name)
    showOpResult(r, '已提交上线')
    pollEffective(row.name, 'online')
  } catch {
    /* 取消 */
  }
}

function toggleStatus(row: ServiceListItem) {
  if (row.status === 'online') onOffline(row)
  else onOnline(row)
}

async function onPublish(row: ServiceListItem) {
  try {
    const { value } = await ElMessageBox.prompt(
      `发布将写入 Nacos 新版本（当前 ${display(row.version)}）。请输入新版本号，只填数字与点（如 1.0.1），Nacos 会自动加 v 前缀。`,
      '发布新版本',
      {
        confirmButtonText: '发布新版本',
        cancelButtonText: '取消',
        inputValue: nextVersion(row.version),
        inputPattern: /^\d+\.\d+\.\d+$/,
        inputErrorMessage: '版本号格式如 1.0.1（只填数字与点，无需 v 前缀）'
      }
    )
    await serviceApi.publish(row.name, value)
    ElMessage.success('已发布新版本，正在等待网关生效…')
    pollEffective()
  } catch {
    /* 取消 */
  }
}

async function onDelete(row: ServiceListItem) {
  try {
    await confirmByName({
      name: row.name,
      tip: `删除将移除该服务及其工具配置，不可恢复。请输入服务名 ${row.name} 确认。`
    })
    await serviceApi.remove(row.name)
    ElMessage.success('已删除')
    load()
  } catch {
    /* 取消 */
  }
}

/** 生效反馈：轮询后端生效状态，≤30s 收尾 */
let pollTimer: ReturnType<typeof setInterval> | undefined
function pollEffective(expectName?: string, expectStatus?: ServiceListItem['status']) {
  if (pollTimer) clearInterval(pollTimer)
  let n = 0
  pollTimer = setInterval(async () => {
    n += 1
    await load()
    const row = expectName ? rows.value.find((r) => r.name === expectName) : undefined
    const reached = !expectName || !row || row.status === expectStatus
    if (n >= 6 || reached) {
      clearInterval(pollTimer)
      pollTimer = undefined
    }
  }, 5000)
}
onBeforeUnmount(() => {
  if (pollTimer) clearInterval(pollTimer)
})
</script>

<template>
  <div class="console">
    <div v-if="loadError" class="alert">
      <span class="d"></span>
      <b>{{ loadError }}</b>
      <em>确认 Nacos 注册中心可访问后重试</em>
      <button class="btn ghost" type="button" @click="load">重试</button>
    </div>

    <div class="head">
      <div>
        <h1>服务与工具</h1>
        <div class="sub">Nacos 注册 → 工具配置 → 上线发布；按生命周期分栏归集，点击卡片查看客户端接入</div>
      </div>
      <div class="acts">
        <input v-model="keyword" class="inp" placeholder="搜索服务 / 描述 / 负责人" style="width: 190px" />
        <div class="seg">
          <button type="button" :class="{ on: status === 'all' }" @click="status = 'all'">全部 {{ rows.length }}</button>
          <button type="button" :class="{ on: status === 'online' }" @click="status = 'online'">
            已上线 {{ onlineRows.length }}
          </button>
          <button type="button" :class="{ on: status === 'offline' }" @click="status = 'offline'">
            未上线 {{ registeredRows.length }}
          </button>
          <button type="button" :class="{ on: status === 'issue' }" @click="status = 'issue'">
            需处理 {{ issueRows.length }}
          </button>
        </div>
        <button class="btn" type="button" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
        <button v-perm="'developer'" class="btn" type="button" @click="router.push('/apidoc')">导入接口文档</button>
        <button v-perm="'developer'" class="btn pri" type="button" @click="router.push('/service/create')">
          新建服务
        </button>
      </div>
    </div>

    <!-- 生命周期看板 -->
    <div class="board">
      <div v-for="lane in lanes" :key="lane.key" class="klane">
        <div class="klane-h">
          <i :style="{ background: lane.color }"></i>
          {{ lane.title }}
          <span class="n">{{ lane.rows.length }}</span>
          <span v-if="lane.hint" class="n">{{ lane.hint }}</span>
          <span class="lead">{{ lane.tools }} 工具</span>
        </div>
        <div class="klane-b">
          <div
            v-for="row in lane.rows"
            :key="row.name"
            class="svc"
            :class="{ sel: selected?.name === row.name, warn: issueNames.has(row.name) }"
            @click="selectSvc(row)"
          >
            <div class="nm" :title="row.name">{{ row.name }}</div>
            <div class="ds">{{ row.description || '暂无描述' }}</div>
            <div class="mid">
              <div class="big">{{ row.toolCount }}<span>工具</span></div>
              <div class="sr">
                <i :style="{ width: (rateOf(row.name) ?? 0) + '%', background: rateTone(row.name) }"></i>
              </div>
            </div>
            <div class="ft">
              <span>{{ row.serverGroup || 'default' }}</span>
              <span>{{ rateText(row.name) }}</span>
              <span class="t" @click.stop="goDetail(row)">详情 →</span>
            </div>
          </div>
          <div v-if="!lane.rows.length" class="empty">暂无服务</div>
        </div>
      </div>
    </div>

    <div class="grid g13">
      <!-- 分组 + 组内服务：目录并进分组，点分组头展开 / 折叠 -->
      <div class="card groups">
        <div class="ch">
          <h2>服务分组</h2>
          <span class="hint">分组名 = Agent 侧虚拟 Server 名 · 点分组展开服务</span>
          <div class="r"><span>{{ groupStats.length }} 组 · {{ filtered.length }} 服务</span></div>
        </div>
        <div class="sg-list">
          <div v-for="g in groupStats" :key="g.group" class="sg">
            <button class="sg-h" type="button" :aria-expanded="isOpen(g.group)" @click="toggleGroup(g.group)">
              <span class="sg-arrow" :class="{ open: isOpen(g.group) }"></span>
              <span class="sg-name">{{ g.group }}</span>
              <span class="sg-meta">
                <span>{{ g.services }} 服务</span>
                <span>{{ g.tools }} 工具</span>
                <span>已上线 {{ g.online }} / {{ g.services }}</span>
              </span>
            </button>
            <div v-show="isOpen(g.group)" class="sg-body">
              <table>
                <thead>
                  <tr>
                    <th>服务</th>
                    <th style="width: 40px; text-align: right">工具</th>
                    <th style="width: 60px; text-align: right" title="近 1 分钟调用量">调用</th>
                    <th style="width: 66px; text-align: right">成功率</th>
                    <th style="width: 64px">状态</th>
                    <th style="width: 148px">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="row in g.rows"
                    :key="row.name"
                    class="row-click"
                    :class="{ 'row-sel': selected?.name === row.name }"
                    @click="selectSvc(row)"
                  >
                    <td>
                      <div
                        class="sname sg-svc-name"
                        :title="row.owner ? '负责人：' + row.owner : ''"
                      >
                        {{ row.name }}
                      </div>
                      <div class="dim sg-svc-desc" :title="row.description || ''">
                        {{ row.version ? 'v' + row.version : '--' }} · {{ row.description || '暂无描述' }}
                      </div>
                    </td>
                    <td class="num">{{ row.toolCount }}</td>
                    <td class="num">
                      {{ callsOf(row.name) == null ? '--' : formatNumber(callsOf(row.name) as number) }}
                    </td>
                    <td class="num" :style="{ color: rateTone(row.name) }">
                      {{ rateOf(row.name) == null ? '--' : (rateOf(row.name) as number).toFixed(1) + '%' }}
                    </td>
                    <td>
                      <span class="st" :class="row.status === 'online' ? 'ok' : 'dim'">
                        <i></i>{{ row.status === 'online' ? '已上线' : '未上线' }}
                      </span>
                    </td>
                    <td @click.stop>
                      <div class="row-act txt">
                        <button v-perm="'developer'" type="button" @click="goEdit(row)">编辑</button>
                        <button v-perm="'developer'" type="button" @click="toggleStatus(row)">
                          {{ row.status === 'online' ? '下线' : '上线' }}
                        </button>
                        <button v-perm="'developer'" type="button" @click="onPublish(row)">发布</button>
                        <button v-perm="'developer'" class="danger" type="button" @click="onDelete(row)">
                          删除
                        </button>
                      </div>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
          <div v-if="!groupStats.length" class="empty">
            {{ loading ? '正在读取 Nacos 服务列表…' : '没有匹配的服务' }}
          </div>
        </div>
        <div class="sg-foot">
          <span>工具 {{ summary.tools }}</span>
          <span>在线 {{ summary.online }} / {{ summary.services }}</span>
          <span>在线率 {{ summary.rate }}%</span>
          <div class="r">
            <button class="btn sm" type="button" @click="expandAll">全部展开</button>
            <button class="btn sm" type="button" @click="collapseAll">全部收起</button>
          </div>
        </div>
      </div>

      <!-- 客户端接入：左卡展开分组后会很长，这块跟着滚动吸顶，始终可见 -->
      <div class="card side">
        <div class="ch">
          <h2>客户端接入</h2>
          <span class="hint">{{ selected?.name || '选择左侧服务' }}</span>
          <div class="r">
            <button class="btn sm" type="button" :disabled="!configText" @click="copyConfig">复制配置</button>
          </div>
        </div>
        <div class="pad" style="padding-top: 10px">
          <div v-if="connLoading" class="empty">正在读取接入信息…</div>
          <div v-else-if="connError" class="empty">{{ connError }}</div>
          <template v-else-if="conn">
            <div v-if="!selectedCandidate" class="empty">
              未登记启用的网关实例，客户端无可用地址；请先在「网关实例」页登记实例地址
            </div>
            <template v-else>
              <div class="kv" style="padding-left: 0; padding-right: 0">
                <span>接入地址</span><b style="word-break: break-all">{{ selectedCandidate.url }}</b>
              </div>
              <div
                v-if="conn.candidates.length > 1"
                style="display: flex; flex-wrap: wrap; gap: 6px; margin: 8px 0 0"
              >
                <button
                  v-for="(c, i) in conn.candidates"
                  :key="c.instanceId"
                  class="btn sm"
                  :class="{ pri: i === candidateIndex }"
                  type="button"
                  :title="c.url"
                  @click="candidateIndex = i"
                >
                  {{ c.name }}<template v-if="c.envTag"> · {{ c.envTag }}</template>
                </button>
              </div>
              <div class="code wrap" style="margin-top: 10px">
                <span class="c">// {{ conn.transport }} · {{ conn.toolPrefix }}* · {{ conn.tools.length }} 个工具</span>
                <pre class="raw">{{ configText }}</pre>
              </div>
              <div class="note" style="margin: 10px 0 0">
                url = 网关实例登记地址 + 分组端点；同分组多实例任选其一，生产环境建议前置负载均衡。
              </div>
              <div class="note" style="margin: 6px 0 0">
                Authorization 填「租户与密钥」签发的 API Key（前缀 xs_live_），与登录 JWT 不同；网关未开鉴权时可不填。
              </div>
              <div class="note" style="margin: 6px 0 0">
                端点按分组聚合：{{ conn.hint || '同一分组内的工具共享一个 /mcp 端点，工具名带服务前缀避免冲突。' }}
              </div>
            </template>
          </template>
          <div v-else class="empty">选择左侧服务查看接入配置</div>
        </div>
      </div>
    </div>

  </div>
</template>

<style scoped>
/* 同一行的两张卡必须同高。
 * 只让卡片按内容高度收口的话，短的那张会在页面下方留出实心空白（左右底边错位，
 * 看上去像少加载了一块）。这里让左卡通栏高，多出来的高度由卡内列表 + 底部统计条吃掉，
 * 右卡保持自身高度并吸顶——它比左卡长时就跟着滚动，不会把整行撑成空框。 */
.console .grid.g13 {
  align-items: stretch;
}
.card.groups {
  display: flex;
  flex-direction: column;
}
.sg-list {
  flex: 1 1 auto;
  margin-top: 8px;
}
.sg-foot {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 8px;
  padding: 8px 13px;
  border-top: 1px solid var(--c-soft);
  color: var(--c-dim);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
}
.sg-foot .r {
  display: flex;
  gap: 6px;
  margin-left: auto;
}
.card.side {
  position: sticky;
  top: 0;
  align-self: start;
}

/* 分组手风琴。类名统一加 sg- 前缀，这是必要的隔离：
 * console.scss 里已有 .grp（代码块风格面板：height 62px + 灰底 + 内边距），
 * 之前直接叫 .grp，分组被压成 62px 高导致内容溢出重叠，同时铺上了代码块灰底。 */
.sg-h {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 13px;
  border: 0;
  border-top: 1px solid var(--c-soft);
  background: transparent;
  color: var(--c-text);
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.sg-h:hover {
  background: var(--c-hover);
}
/* 三角箭头用边框画，不依赖字体里的 ▸：旋转 90° 表示展开 */
.sg-arrow {
  flex: 0 0 auto;
  width: 0;
  height: 0;
  border-left: 5px solid var(--c-dim);
  border-top: 4px solid transparent;
  border-bottom: 4px solid transparent;
  transition: transform 0.15s ease;
}
.sg-arrow.open {
  transform: rotate(90deg);
}
.sg-h:hover .sg-arrow {
  border-left-color: var(--accent);
}
.sg-name {
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
}
.sg-meta {
  display: flex;
  gap: 10px;
  margin-left: auto;
  color: var(--c-dim);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
}
/* 组内表格：左栏只有约 600px，列宽固定 + 长文本省略号，
 * 否则 td 的 nowrap 会把服务描述摊开、把右边的列挤到互相重叠。
 * 列宽按当前字号实算（不是估的），改字号时同步复核：
 *   操作 148 = 4 个双字按钮(4×26) + 间距(3×7) + 单元格内边距 18
 *   成功率 66 = 「100.0%」6 字符等宽(≈44) + 内边距 18
 * 字号一旦上调，这两列最先生效（内容宽度是硬需求，服列能靠省略号收缩）。 */
.sg-body table {
  table-layout: fixed;
}
.sg-body td,
.sg-body th {
  padding-left: 9px;
  padding-right: 9px;
}
.sg-svc-name,
.sg-svc-desc {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.sg-body .row-act.txt {
  gap: 7px;
}
</style>
