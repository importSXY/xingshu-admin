<script setup lang="ts">
/**
 * 服务详情（原型 03 的展开视图）
 * 结构：状态与操作 → 四指标 → 服务信息 / 客户端接入 → 工具清单 → 版本历史
 * 保留：发布新版本、上下线（含各实例生效检测）、接入配置复制
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { serviceApi } from '@/api/service'
import { debugApi } from '@/api/debug'
import { monitorApi } from '@/api/monitor'
import { copyText as copyToClipboard } from '@/utils/clipboard'
import { display, formatNumber, latencyText, nextVersion, timeText, versionText } from '@/utils/format'
import { confirmByName, showOpResult } from '@/composables/operation'
import type { DebugTool, McpServiceDetail, ServiceConnection, ServiceMetrics } from '@/types'

const route = useRoute()
const router = useRouter()
const name = computed(() => String(route.params.name ?? ''))

const loading = ref(true)
const detail = ref<McpServiceDetail | null>(null)
const loadError = ref('')

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    detail.value = await serviceApi.detail(name.value)
  } catch {
    loadError.value = '读取服务详情失败（来源：Nacos）'
    detail.value = null
  } finally {
    loading.value = false
  }
}

/* ================= 生效检测：轮询网关运行时，替代盲等 ================= */
type TrackState = 'idle' | 'polling' | 'done' | 'timeout'
const trackState = ref<TrackState>('idle')
const trackLabel = ref('')
const trackAttempt = ref(0)
const TRACK_MAX = 15
let trackTimer: number | undefined

function stopTrack() {
  if (trackTimer !== undefined) {
    window.clearTimeout(trackTimer)
    trackTimer = undefined
  }
}

function startTrack(label: string, checker: () => Promise<boolean | null>) {
  stopTrack()
  trackLabel.value = label
  trackState.value = 'polling'
  trackAttempt.value = 0
  const tick = async () => {
    trackAttempt.value += 1
    if ((await checker()) === true) {
      trackState.value = 'done'
      ElMessage.success(`${label}已在全部在线网关实例生效`)
      load()
      return
    }
    if (trackAttempt.value >= TRACK_MAX) {
      trackState.value = 'timeout'
      return
    }
    trackTimer = window.setTimeout(tick, 4000)
  }
  trackTimer = window.setTimeout(tick, 4000)
}

async function checkServiceEffect(expected: 'online' | 'offline'): Promise<boolean | null> {
  try {
    const list = await monitorApi.instances()
    const online = (list ?? []).filter((i) => i.status === 'ONLINE')
    if (!online.length) return null
    const hit = online.filter((i) => i.serviceList?.includes(name.value)).length
    return expected === 'online' ? hit === online.length : hit === 0
  } catch {
    return null
  }
}

async function checkToolEffect(tool: string): Promise<boolean | null> {
  const runtimeName = `${name.value}_tools_${tool}`
  try {
    const list = await monitorApi.instances()
    const online = (list ?? []).filter((i) => i.status === 'ONLINE')
    if (!online.length) return null
    const results = await Promise.all(
      online.map(async (i) => {
        try {
          const data = await debugApi.tools(i.id)
          const arr = Array.isArray(data) ? data : ((data as { tools?: DebugTool[] }).tools ?? [])
          return arr.some((t) => t.name === runtimeName)
        } catch {
          return null
        }
      })
    )
    if (results.some((r) => r === null)) return null
    return results.every(Boolean)
  } catch {
    return null
  }
}

function startServiceTrack(expected: 'online' | 'offline') {
  startTrack(expected === 'online' ? '服务上线' : '服务下线', () => checkServiceEffect(expected))
}
function startToolTrack(tool: string) {
  startTrack(`工具 ${tool}`, () => checkToolEffect(tool))
}

onBeforeUnmount(stopTrack)

onMounted(async () => {
  await load()
  void loadMetrics()
  void loadConnection()
  const t = route.query.trackTool
  if (typeof t === 'string' && t) startToolTrack(t)
})

const isOnline = computed(() => detail.value?.status === 'online')
const currentVersion = computed(() => versionText(detail.value?.versionDetail))

const versionRows = computed<Array<{ version: string; releaseDate?: string }>>(() => {
  const details = detail.value?.allVersionDetails
  if (details?.length) return details
  return (detail.value?.allVersions ?? []).map((v) => ({ version: v }))
})

const tools = computed(() => {
  const spec = detail.value?.toolSpec
  if (!spec?.tools) return []
  return spec.tools.map((t) => ({
    name: t.name,
    description: t.description,
    enabled: spec.toolsMeta?.[t.name]?.enabled !== false
  }))
})
const enabledCount = computed(() => tools.value.filter((t) => t.enabled).length)

/* ================= 指标 ================= */
const metrics = ref<ServiceMetrics | null>(null)
async function loadMetrics() {
  try {
    metrics.value = await monitorApi.service(name.value)
  } catch {
    metrics.value = null
  }
}
function statOf(toolName: string) {
  const list = metrics.value?.tools ?? []
  return list.find((t) => t.toolName === toolName || t.toolName.endsWith(`_tools_${toolName}`))
}
function toolRate(row: { name: string }): string {
  const s = statOf(row.name)
  return s ? `${s.successRate.toFixed(1)}%` : '--'
}
function toolRateTone(row: { name: string }): string {
  const s = statOf(row.name)
  if (!s) return 'var(--c-dim)'
  return s.successRate >= 99 ? 'var(--success)' : s.successRate >= 95 ? 'var(--warning)' : 'var(--danger)'
}

const endpointText = computed(() => {
  const ep = detail.value?.endpointSpec
  if (!ep) return '--'
  if (ep.type === 'REF') {
    return `REF · ${ep.data?.namespaceId || 'public'} / ${ep.data?.groupName} / ${ep.data?.serviceName}`
  }
  return `DIRECT · ${ep.data?.address}:${ep.data?.port}`
})
const endpointTransport = computed(() => {
  const tp = detail.value?.endpointSpec?.data?.transportProtocol
  if (tp) return tp
  const p = detail.value?.protocol
  return p === 'http' || p === 'https' ? p : ''
})

/* ================= 生命周期操作 ================= */
async function onToggleOnline() {
  if (!detail.value) return
  const wasOnline = isOnline.value
  try {
    if (wasOnline) {
      await confirmByName({
        name: name.value,
        tip: `下线后 Agent 不再可见该服务，进行中的调用不受影响。请输入服务名 ${name.value} 确认。`,
        title: '确认下线',
        confirmText: '下线服务'
      })
      const r = await serviceApi.offline(name.value)
      showOpResult(r, '已提交下线')
    } else {
      await ElMessageBox.confirm('上线后 Agent 将可见该服务。', '确认上线', {
        confirmButtonText: '上线服务',
        cancelButtonText: '取消'
      })
      const r = await serviceApi.online(name.value)
      showOpResult(r, '已提交上线')
    }
    startServiceTrack(wasOnline ? 'offline' : 'online')
  } catch {
    /* 取消 */
  }
}

async function onPublish() {
  if (!detail.value) return
  try {
    const { value } = await ElMessageBox.prompt(
      `发布将写入 Nacos 新版本（当前 ${currentVersion.value}）。请输入新版本号，只填数字与点（如 1.0.1），Nacos 会自动加 v 前缀。`,
      '发布新版本',
      {
        confirmButtonText: '发布新版本',
        cancelButtonText: '取消',
        inputValue: nextVersion(currentVersion.value),
        inputPattern: /^\d+\.\d+\.\d+$/,
        inputErrorMessage: '版本号格式如 1.0.1（只填数字与点，无需 v 前缀）'
      }
    )
    await serviceApi.publish(name.value, value)
    ElMessage.success('已发布，正在等待网关生效…')
    startServiceTrack('online')
  } catch {
    /* 取消 */
  }
}

function goTool(row: { name: string }) {
  router.push(`/service/${encodeURIComponent(name.value)}/tool/${encodeURIComponent(row.name)}`)
}
function goEdit() {
  router.push(`/service/${encodeURIComponent(name.value)}/edit`)
}

/* ================= 客户端接入 ================= */
const connection = ref<ServiceConnection | null>(null)
const connectionFailed = ref(false)
/** 选中的网关实例下标：同分组多实例是同一个虚拟 Server，任选其一即可 */
const candidateIndex = ref(0)

const selectedCandidate = computed(() => {
  const list = connection.value?.candidates ?? []
  return list[candidateIndex.value] ?? list[0] ?? null
})

async function loadConnection() {
  try {
    connection.value = await serviceApi.connection(name.value, { silent: true })
    candidateIndex.value = 0
  } catch {
    connection.value = null
    connectionFailed.value = true
  }
}

/** 复制出去的是完整地址：网关实例登记的 baseUrl + 分组端点，不能只给相对路径 */
const clientConfig = computed(() =>
  JSON.stringify(
    {
      mcpServers: {
        [`xingshu-${connection.value?.group ?? 'default'}`]: {
          url: selectedCandidate.value?.url ?? '',
          headers: { Authorization: 'Bearer <your-api-key>' }
        }
      }
    },
    null,
    2
  )
)

async function copyText(text: string, label: string) {
  // 走统一封装：http + IP 部署下 navigator.clipboard 不可用，会自动降级
  if (await copyToClipboard(text)) {
    ElMessage.success(`${label}已复制`)
  } else {
    ElMessage.warning('复制失败，请手动选择文本')
  }
}
</script>

<template>
  <div class="console">
    <!-- 读取失败 -->
    <div v-if="!loading && loadError" class="alert">
      <span class="d"></span>
      <b>{{ loadError }}</b>
      <em>服务可能已从 Nacos 删除，或注册中心不可访问</em>
      <button class="btn" type="button" @click="load">重试</button>
      <button class="btn" type="button" @click="router.push('/service')">返回列表</button>
    </div>

    <template v-if="detail">
      <div class="head">
        <div>
          <div class="crumb-line" style="font-family: var(--font-mono); font-size: var(--fs-2xs); color: var(--c-dim)">
            <a style="cursor: pointer" @click="router.push('/service')">服务管理</a> / {{ detail.name }}
          </div>
          <h1 class="mono">{{ detail.name }}</h1>
          <div class="sub">{{ detail.description || '暂无描述' }}</div>
        </div>
        <div class="acts">
          <span class="st" :class="isOnline ? 'ok' : 'dim'"><i></i>{{ isOnline ? '已上线' : '已注册未上线' }}</span>
          <span class="chip">{{ detail.frontProtocol || 'mcp' }}</span>
          <span class="chip">{{ currentVersion }}</span>
          <button class="btn" type="button" @click="load">刷新</button>
          <button v-perm="'developer'" class="btn" type="button" @click="goEdit">编辑</button>
          <button v-perm="'developer'" class="btn" type="button" @click="onPublish">发布新版本</button>
          <button
            v-perm="'developer'"
            class="btn"
            :class="{ pri: !isOnline }"
            type="button"
            @click="onToggleOnline"
          >
            {{ isOnline ? '下线服务' : '上线服务' }}
          </button>
        </div>
      </div>

      <!-- 生效检测 -->
      <div v-if="trackState === 'polling'" class="alert info">
        <span class="d"></span>
        <b>正在检测「{{ trackLabel }}」的生效情况</b>
        <em>{{ trackAttempt }} / {{ TRACK_MAX }} 次 · 轮询各在线实例运行时</em>
      </div>
      <div v-else-if="trackState === 'timeout'" class="alert">
        <span class="d"></span>
        <b>「{{ trackLabel }}」等待生效超时</b>
        <em>部分网关实例尚未同步，请到网关实例页查看最近错误</em>
        <button class="btn" type="button" @click="router.push('/system/instance')">查看网关实例</button>
        <button class="btn" type="button" @click="load">刷新</button>
      </div>

      <div class="metrics">
        <div class="metric">
          <div class="lb">工具<span>已配置</span></div>
          <div class="val">{{ tools.length }}<small>个</small></div>
          <div class="ft">{{ enabledCount }} 个已启用 · {{ tools.length - enabledCount }} 个停用</div>
        </div>
        <div class="metric">
          <div class="lb">近 1h 调用<span>网关统计</span></div>
          <div class="val">
            {{ metrics ? formatNumber(metrics.total) : '--' }}<small>次</small>
          </div>
          <div class="ft">{{ metrics ? `失败 ${formatNumber(metrics.fail)} 次` : '指标接口未就绪' }}</div>
        </div>
        <div class="metric">
          <div class="lb">成功率<span>近 1h</span></div>
          <div class="val">
            {{ metrics ? metrics.successRate.toFixed(1) : '--' }}<small>%</small>
          </div>
          <div class="ft">健康线 99%</div>
        </div>
        <div class="metric">
          <div class="lb">P95 耗时<span>近 1h</span></div>
          <div class="val">{{ metrics ? latencyText(metrics.maxLatencyMs) : '--' }}</div>
          <div class="ft">{{ metrics ? `均值 ${latencyText(metrics.avgLatencyMs)}` : '暂无样本' }}</div>
        </div>
      </div>

      <div class="grid g13 detail-top">
        <!-- 服务信息 -->
        <div class="card kv-fill">
          <div class="ch">
            <h2>服务信息</h2>
            <span class="hint">Nacos 注册元数据</span>
          </div>
          <div class="kv">
            <span>协议类型</span><b>{{ display(detail.frontProtocol) }}</b>
          </div>
          <div class="kv">
            <span>当前版本</span><b>{{ currentVersion }}</b>
          </div>
          <div class="kv">
            <span>负责人</span><b>{{ display(detail.binding?.owner) }}</b>
          </div>
          <div class="kv">
            <span>网关分组</span><b>{{ detail.binding?.serverGroup || 'default' }}</b>
          </div>
          <div class="kv">
            <span>导出路径</span><b>{{ detail.remoteServerConfig?.exportPath || '/mcp' }}</b>
          </div>
          <div class="kv">
            <span>传输协议</span><b>{{ endpointTransport ? endpointTransport.toUpperCase() : '--' }}</b>
          </div>
          <div class="kv">
            <span>端点</span><b style="word-break: break-all">{{ endpointText }}</b>
          </div>
          <div class="kv">
            <span>业务说明</span><b>{{ display(detail.binding?.bizDesc) }}</b>
          </div>
        </div>

        <!-- 客户端接入 -->
        <div class="card">
          <div class="ch">
            <h2>客户端接入</h2>
            <span class="hint">{{ connection?.group || 'default' }} 分组 · 同分组服务共用一份配置</span>
            <div class="r">
              <button class="btn sm" type="button" :disabled="!selectedCandidate" @click="copyText(clientConfig, '配置')">
                复制配置
              </button>
            </div>
            </div>
            <div class="pad" style="padding-top: 10px">
            <div v-if="connectionFailed" class="empty">读取接入信息失败（网关实例可能离线）</div>
            <template v-else-if="connection">
              <div class="st" :class="connection.online ? 'ok' : 'dim'" style="margin-bottom: 8px">
                <i></i>{{ connection.online ? '网关已加载该服务' : '尚未上线，网关无端点' }}
              </div>
              <div class="kv" style="padding-left: 0; padding-right: 0">
                <span>端点</span><b style="word-break: break-all">{{ connection.endpoint }}</b>
              </div>
              <div class="kv" style="padding-left: 0; padding-right: 0">
                <span>工具名前缀</span><b>{{ connection.toolPrefix }}</b>
              </div>
              <div class="kv" style="padding-left: 0; padding-right: 0">
                <span>传输协议</span><b>{{ connection.transport }}</b>
              </div>
              <div class="kv" style="padding-left: 0; padding-right: 0">
                <span>接入地址</span><b style="word-break: break-all">{{ selectedCandidate?.url || '暂无' }}</b>
              </div>
              <div
                v-if="connection.candidates.length > 1"
                style="display: flex; flex-wrap: wrap; gap: 6px; margin: 8px 0 0"
              >
                <button
                  v-for="(c, i) in connection.candidates"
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
              <div v-if="!selectedCandidate" class="empty" style="padding: 12px 0">
                未登记启用的网关实例，客户端无可用地址；请先在「网关实例」页登记实例地址
              </div>
              <template v-else>
                <div class="code wrap" style="margin-top: 10px; max-height: 190px">
                  <pre>{{ clientConfig }}</pre>
                </div>
                <div class="note" style="margin: 10px 0 0">
                  url = 网关实例登记地址 + 分组端点。同分组多实例是同一个虚拟 MCP Server，任选其一即可；生产环境建议前置负载均衡。
                </div>
                <div class="note" style="margin: 6px 0 0">
                  Authorization 填「系统管理 → 租户与密钥」签发的 API Key（前缀 xs_live_），与登录 JWT 不同；网关未开启鉴权时可不填。
                </div>
              </template>
              <div class="note" style="margin: 10px 0 0">{{ connection.hint }}</div>
            </template>
            <div v-else class="empty">正在读取接入信息…</div>
            </div>
            </div>
      </div>

      <!-- 工具清单 -->
      <div class="card">
        <div class="ch pad">
          <h2>工具清单</h2>
          <span class="hint">{{ tools.length }} 个 · 网关暴露名 {{ name }}_tools_*</span>
          <div class="r">
            <button
              v-perm="'developer'"
              class="btn"
              type="button"
              @click="router.push(`/service/${encodeURIComponent(name)}/tool/create`)"
            >
              创建工具
            </button>
          </div>
        </div>
        <table>
          <thead>
            <tr>
              <th>工具</th>
              <th>描述</th>
              <th style="text-align: right">近 1h 调用</th>
              <th style="text-align: right">成功率</th>
              <th>状态</th>
              <th>网关暴露名</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in tools" :key="row.name" class="row-click" @click="goTool(row)">
              <td class="sname">{{ row.name }}</td>
              <td class="dim wrap">{{ row.description || '—' }}</td>
              <td class="num">{{ statOf(row.name) ? formatNumber(statOf(row.name)!.total) : '--' }}</td>
              <td class="num" :style="{ color: toolRateTone(row) }">{{ toolRate(row) }}</td>
              <td>
                <span class="st" :class="row.enabled ? 'ok' : 'dim'">
                  <i></i>{{ row.enabled ? '已启用' : '已停用' }}
                </span>
              </td>
              <td class="mono dim wrap-mono">{{ name }}_tools_{{ row.name }}</td>
            </tr>
            <tr v-if="!tools.length">
              <td colspan="6"><div class="empty">还没有工具 · 从接口来源批量导入，或手动创建第一个</div></td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 版本历史 -->
      <div class="card">
        <div class="ch pad">
          <h2>版本历史</h2>
          <span class="hint">{{ versionRows.length }} 个版本 · Nacos 配置版本</span>
          <div class="r">
            <button class="btn sm" type="button" @click="onPublish">发布新版本</button>
          </div>
        </div>
        <table>
          <thead>
            <tr>
              <th>版本号</th>
              <th>发布时间</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in versionRows" :key="row.version">
              <td class="mono">{{ row.version }}</td>
              <td class="dim">{{ row.releaseDate ? timeText(row.releaseDate) : '--' }}</td>
              <td>
                <span v-if="row.version === currentVersion" class="st ok"><i></i>当前生效</span>
                <span v-else class="st dim"><i></i>历史版本</span>
              </td>
            </tr>
            <tr v-if="!versionRows.length">
              <td colspan="3"><div class="empty">暂无历史版本</div></td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <div v-else-if="!loading && !loadError" class="card">
      <div class="pad"><div class="empty">服务不存在或已被删除</div></div>
    </div>
  </div>
</template>

<style scoped>
/* 「服务信息 / 客户端接入」同排：右卡高度由接入信息决定（4 条键值 + 候选按钮 + 190px 配置块 + 3 条提示），
 * 左卡只有 8 行键值，且行数固定。console.scss 里 .grid 是 align-items: start，
 * 两卡各按内容收缩，左卡下方就露出一块页面缺口。
 * 改为 stretch 让底边齐平；左卡再多一条 flex 纵列，让键值行均分多出来的高度——
 * 否则缺口只是从页面搬进了卡片底部，变成一条没有边界的空带。 */
.grid.detail-top {
  align-items: stretch;
}
.card.kv-fill {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
/* flex-grow 从行的内容高度往上加，不用 basis: 0：
 * 「端点」「业务说明」折行时按内容撑开，不会被压成等高的窄条 */
.card.kv-fill > .kv {
  flex: 1 1 auto;
  align-items: center;
}
</style>
