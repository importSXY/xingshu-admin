<script setup lang="ts">
/**
 * 服务详情（§3.1）：注册信息 / 版本列表 / 工具清单
 * 工具清单从 toolSpec.tools[] + toolSpec.toolsMeta[name] 解析
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { CopyDocument, Plus, Refresh } from '@/components/icons'
import { serviceApi } from '@/api/service'
import { debugApi } from '@/api/debug'
import { monitorApi } from '@/api/monitor'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import EmptyState from '@/components/EmptyState.vue'
import { display, nextVersion, timeText, versionText } from '@/utils/format'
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
  connection.value = null
  try {
    detail.value = await serviceApi.detail(name.value)
  } catch {
    loadError.value = '读取服务详情失败（来源：Nacos）'
    detail.value = null
  } finally {
    loading.value = false
  }
}
/* ================= 生效检测（发布/上下线后轮询网关运行时，替代盲等） ================= */

type TrackState = 'idle' | 'polling' | 'done' | 'timeout'
const trackState = ref<TrackState>('idle')
const trackLabel = ref('')
const trackAttempt = ref(0)
const TRACK_MAX = 15 // 15 × 4s ≈ 60s，与网关 watcher 同步周期对齐
let trackTimer: number | undefined

function stopTrack() {
  if (trackTimer !== undefined) {
    window.clearTimeout(trackTimer)
    trackTimer = undefined
  }
}

/** 通用轮询：checker 返回 true=已生效 / false=未生效 / null=本轮无法判定（继续等） */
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

/** 服务级：以各在线实例 serviceList 是否包含本服务为准 */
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

/** 工具级：以各在线实例运行时 tools/list 是否出现 {service}_tools_{tool} 为准 */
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
          return null // 单实例拉取失败 → 本轮无法判定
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
  // 从工具编辑器「发布」跳转而来：自动开始工具级生效检测
  const t = route.query.trackTool
  if (typeof t === 'string' && t) startToolTrack(t)
})

const isOnline = computed(() => detail.value?.status === 'online')

/** 当前版本号：兼容字符串 / Nacos 版本对象两种返回形态 */
const currentVersion = computed(() => versionText(detail.value?.versionDetail))

/** 版本列表行：优先取带发布时间的明细，缺失时退化为纯版本号 */
const versionRows = computed(() => {
  const details = detail.value?.allVersionDetails
  if (details?.length) return details
  return (detail.value?.allVersions ?? []).map((v) => ({ version: v }))
})

/** 工具清单：合并 toolSpec.tools 与 toolsMeta */
const tools = computed(() => {
  const spec = detail.value?.toolSpec
  if (!spec?.tools) return []
  return spec.tools.map((t) => ({
    name: t.name,
    description: t.description,
    enabled: spec.toolsMeta?.[t.name]?.enabled !== false
  }))
})

/* ================= 层级轴数据：服务 → 工具 → 调用 =================
 * 指标只用于"这一页讲得通层级"，读不到就退化为「--」，不打断主流程。 */
const metrics = ref<ServiceMetrics | null>(null)

async function loadMetrics() {
  try {
    metrics.value = await monitorApi.service(name.value)
  } catch {
    metrics.value = null
  }
}

/** 网关侧工具名形如 {service}_tools_{tool}，两种口径都要能匹配上 */
function statOf(toolName: string) {
  const list = metrics.value?.tools ?? []
  return list.find((t) => t.toolName === toolName || t.toolName.endsWith(`_tools_${toolName}`))
}

const enabledCount = computed(() => tools.value.filter((t) => t.enabled).length)
const callsKnown = computed(() => metrics.value !== null)

/** 后端传输协议：优先取 endpoint data.transportProtocol，退化为 protocol 字段 */
const endpointTransport = computed(() => {
  const tp = detail.value?.endpointSpec?.data?.transportProtocol
  if (tp) return tp
  const p = detail.value?.protocol
  return p === 'http' || p === 'https' ? p : ''
})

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
    // 生效检测替代盲等：轮询各在线实例的服务清单直到一致或超时
    startServiceTrack(wasOnline ? 'offline' : 'online')
  } catch {
    /* 取消 */
  }
}

async function onPublish() {
  if (!detail.value) return
  try {
    // 与列表页同一规则：只填数字与点，Nacos 自动加 v 前缀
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
    setTimeout(load, 3000)
  } catch {
    /* 取消 */
  }
}

function goTool(row: { name: string }) {
  router.push(`/service/${encodeURIComponent(name.value)}/tool/${encodeURIComponent(row.name)}`)
}

/* ================= 客户端接入信息 ================= */
const connection = ref<ServiceConnection | null>(null)
const connectionLoading = ref(false)

async function loadConnection() {
  if (connection.value || connectionLoading.value) return
  connectionLoading.value = true
  try {
    connection.value = await serviceApi.connection(name.value)
  } catch {
    ElMessage.error('读取接入信息失败')
  } finally {
    connectionLoading.value = false
  }
}

/** 接入信息放在页面末段且默认收起：只为需要的人拉一次 */
const connectOpen = ref(false)
watch(connectOpen, (open) => {
  if (open) loadConnection()
})

/** 通用 MCP 客户端配置（Claude Desktop / Cursor / Cline 等均可直接用 url + type） */
const clientConfig = computed(() =>
  JSON.stringify(
    {
      mcpServers: {
        [`xingshu-${connection.value?.group ?? 'default'}`]: {
          type: 'streamable-http',
          url: connection.value?.candidates?.[0]?.url ?? ''
        }
      }
    },
    null,
    2
  )
)

async function copyText(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`${label}已复制`)
  } catch {
    ElMessage.warning('复制失败，请手动选择文本')
  }
}
</script>

<template>
  <div class="page" v-loading="loading">
    <template v-if="detail">
      <PageHeader :title="detail.name" :desc="display(detail.description)">
        <template #actions>
          <el-button :icon="Refresh" @click="load">刷新</el-button>
          <el-button v-perm="'developer'" @click="router.push(`/service/${encodeURIComponent(name)}/edit`)">编辑</el-button>
          <el-button v-perm="'developer'" @click="onPublish">发布新版本</el-button>
          <el-button
            v-perm="'developer'"
            :class="{ 'btn-danger-calm': isOnline }"
            :type="isOnline ? 'default' : 'primary'"
            @click="onToggleOnline"
          >
            {{ isOnline ? '下线服务' : '上线服务' }}
          </el-button>
        </template>
      </PageHeader>

      <!-- 生效状态 -->
      <div class="effective-bar" :class="{ online: isOnline }">
        <StatusBadge v-if="trackState === 'polling'" status="taking-effect" />
        <StatusBadge v-else :status="isOnline ? 'effective' : 'offline'" />
        <span v-if="trackState === 'polling'" class="text-secondary" style="font-size: var(--text-sm)">
          正在检测「{{ trackLabel }}」在各网关实例的生效情况…（{{ trackAttempt }}/{{ TRACK_MAX }}）
        </span>
        <template v-else-if="trackState === 'timeout'">
          <span class="text-warning" style="font-size: var(--text-sm)">
            「{{ trackLabel }}」等待生效超时：部分网关实例尚未同步，请到网关实例页查看「最近错误」
          </span>
          <el-button size="small" @click="router.push('/system/instance')">查看网关实例</el-button>
          <el-button size="small" text @click="load">刷新</el-button>
        </template>
        <span v-else-if="detail.status" class="text-tertiary" style="font-size: var(--text-sm)">
          {{ isOnline ? '服务已上线，Agent 可见' : '服务已注册，未上线' }}
        </span>
      </div>

      <div class="hier">
        <!-- ① 服务：这条层级链的根 -->
        <section class="hier-section">
          <header class="hier-head">
            <span class="hier-node is-root" aria-hidden="true"></span>
            <h2 class="hier-title">服务</h2>
            <span class="hier-meta">{{ display(detail.frontProtocol) }} · {{ detail.binding?.serverGroup || 'default' }} 分组</span>
          </header>
          <div class="hier-body">
            <div class="kv">
              <div class="kv-item">
                <span class="kv-k">协议类型</span>
                <span class="kv-v mono">{{ display(detail.frontProtocol) }}</span>
              </div>
              <div class="kv-item">
                <span class="kv-k">当前版本</span>
                <span class="kv-v mono">{{ currentVersion }}</span>
              </div>
              <div class="kv-item">
                <span class="kv-k">负责人</span>
                <span class="kv-v">{{ display(detail.binding?.owner) }}</span>
              </div>
              <div class="kv-item">
                <span class="kv-k">网关分组</span>
                <span class="kv-v mono">{{ detail.binding?.serverGroup || 'default' }}</span>
              </div>
              <div class="kv-item is-wide">
                <span class="kv-k">端点</span>
                <span class="kv-v">
                  <template v-if="detail.endpointSpec">
                    <span v-if="detail.endpointSpec.type === 'REF'" class="mono">
                      REF · {{ detail.endpointSpec.data?.namespaceId || 'public' }} / {{ detail.endpointSpec.data?.groupName }} / {{ detail.endpointSpec.data?.serviceName }}
                    </span>
                    <span v-else class="mono">
                      DIRECT · {{ detail.endpointSpec.data?.address }}:{{ detail.endpointSpec.data?.port }}
                      <StatusBadge status="direct" style="margin-left: var(--space-2)" />
                    </span>
                    <span v-if="endpointTransport" class="kv-sub">
                      传输协议 {{ endpointTransport.toUpperCase() }} · 导出路径 {{ detail.remoteServerConfig?.exportPath || '/mcp' }}
                    </span>
                  </template>
                  <span v-else class="empty-value">--</span>
                </span>
              </div>
              <div class="kv-item is-wide">
                <span class="kv-k">业务说明</span>
                <span class="kv-v">{{ display(detail.binding?.bizDesc) }}</span>
              </div>
            </div>
          </div>
        </section>

        <!-- ② 工具：服务承载的对象，带各自近 1 小时的调用量 -->
        <section class="hier-section">
          <header class="hier-head">
            <span class="hier-node" aria-hidden="true"></span>
            <h2 class="hier-title">工具</h2>
            <span class="hier-meta">{{ tools.length }} 个 · {{ enabledCount }} 个已启用</span>
            <div class="hier-actions">
              <el-button
                v-perm="'developer'"
                size="small"
                :icon="Plus"
                @click="router.push(`/service/${encodeURIComponent(name)}/tool/create`)"
              >
                创建工具
              </el-button>
            </div>
          </header>
          <div class="hier-body">
            <el-table :data="tools" @row-click="goTool">
              <el-table-column label="工具名" min-width="200">
                <template #default="{ row }">
                  <a class="mono">{{ row.name }}</a>
                </template>
              </el-table-column>
              <el-table-column label="描述" min-width="240">
                <template #default="{ row }"><span class="text-secondary">{{ display(row.description) }}</span></template>
              </el-table-column>
              <el-table-column label="近 1 小时调用" width="130">
                <template #default="{ row }">
                  <span class="mono">{{ statOf(row.name)?.total ?? '--' }}</span>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <StatusBadge v-if="row.enabled" status="published" />
                  <StatusBadge v-else status="offline" />
                </template>
              </el-table-column>
              <template #empty>
                <EmptyState title="还没有工具" desc="从 YApi 批量导入，或手动创建第一个。">
                  <el-button v-perm="'developer'" type="primary" @click="router.push('/yapi')">从 YApi 导入</el-button>
                  <el-button v-perm="'developer'" @click="router.push(`/service/${encodeURIComponent(name)}/tool/create`)">手动创建</el-button>
                </EmptyState>
              </template>
            </el-table>
          </div>
        </section>

        <!-- ③ 版本：服务的发布时间轴 -->
        <section class="hier-section">
          <header class="hier-head">
            <span class="hier-node" aria-hidden="true"></span>
            <h2 class="hier-title">版本</h2>
            <span class="hier-meta">{{ versionRows.length }} 个历史版本</span>
          </header>
          <div class="hier-body">
            <el-table :data="versionRows" size="default">
              <el-table-column label="版本号">
                <template #default="{ row }">
                  <span class="mono">{{ row.version }}</span>
                  <el-tag v-if="row.isLatest" size="small" type="success" effect="plain" class="latest-tag">最新</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="发布时间" width="200">
                <template #default="{ row }">{{ display(row.releaseDate) }}</template>
              </el-table-column>
              <el-table-column label="状态" width="160">
                <template #default="{ row }">
                  <StatusBadge v-if="row.version === currentVersion" status="published" :version="row.version" />
                  <StatusBadge v-else status="offline" />
                </template>
              </el-table-column>
              <template #empty>
                <EmptyState title="暂无历史版本" />
              </template>
            </el-table>
          </div>
        </section>

        <!-- ④ 接入：末端动作，默认收起 -->
        <section class="hier-section">
          <header class="hier-head">
            <span class="hier-node" aria-hidden="true"></span>
            <h2 class="hier-title">客户端接入</h2>
            <span class="hier-meta">MCP 客户端配置与网关地址</span>
            <div class="hier-actions">
              <el-button size="small" text @click="connectOpen = !connectOpen">
                {{ connectOpen ? '收起' : '展开' }}
              </el-button>
            </div>
          </header>
          <div v-show="connectOpen" v-loading="connectionLoading" class="hier-body connect-pane">
            <el-alert
              v-if="connection && !connection.online"
              type="warning"
              :closable="false"
              show-icon
              title="该服务尚未上线"
              description="未上线的服务不会出现在网关的工具列表中。请先点击右上角「上线服务」，再让客户端连接。"
              style="margin-bottom: var(--space-4)"
            />
            <template v-if="connection">
              <el-descriptions :column="2" border>
                <el-descriptions-item label="虚拟 Server 分组">
                  <span class="mono">{{ connection.group }}</span>
                </el-descriptions-item>
                <el-descriptions-item label="传输协议">
                  <span class="mono">{{ connection.transport }}</span>
                </el-descriptions-item>
                <el-descriptions-item label="端点路径">
                  <span class="mono">{{ connection.endpoint }}</span>
                  <el-button link type="primary" :icon="CopyDocument" @click="copyText(connection.endpoint, '端点')">复制</el-button>
                </el-descriptions-item>
                <el-descriptions-item label="工具名前缀">
                  <span class="mono">{{ connection.toolPrefix }}</span>
                </el-descriptions-item>
              </el-descriptions>

              <p class="connect-hint">{{ connection.hint }}</p>

              <h4 class="connect-title">客户端配置（可直接粘贴到 mcp.json）</h4>
              <pre class="connect-code">{{ clientConfig }}</pre>
              <el-button size="small" :icon="CopyDocument" @click="copyText(clientConfig, '配置')">复制配置</el-button>

              <h4 class="connect-title">网关实例地址</h4>
              <el-table :data="connection.candidates" size="small">
                <el-table-column label="实例" prop="name" min-width="120" />
                <el-table-column label="环境" width="100">
                  <template #default="{ row }">{{ display(row.envTag) }}</template>
                </el-table-column>
                <el-table-column label="连接地址" min-width="280">
                  <template #default="{ row }">
                    <span class="mono">{{ row.url }}</span>
                    <el-button link type="primary" :icon="CopyDocument" @click="copyText(row.url, '地址')">复制</el-button>
                  </template>
                </el-table-column>
                <template #empty>
                  <EmptyState title="暂无可用网关实例" desc="请先在「网关实例」中添加并启用实例。" />
                </template>
              </el-table>

              <h4 class="connect-title">工具名对照（网关侧）</h4>
              <el-table :data="connection.tools" size="small">
                <el-table-column label="控制台工具名" prop="name" min-width="160">
                  <template #default="{ row }"><span class="mono">{{ row.name }}</span></template>
                </el-table-column>
                <el-table-column label="网关暴露名" min-width="240">
                  <template #default="{ row }"><span class="mono">{{ row.exposedName }}</span></template>
                </el-table-column>
                <el-table-column label="描述" prop="description" min-width="200">
                  <template #default="{ row }"><span class="text-secondary">{{ display(row.description) }}</span></template>
                </el-table-column>
                <template #empty>
                  <EmptyState title="暂无已启用的工具" />
                </template>
              </el-table>
            </template>
          </div>
        </section>
      </div>
    </template>

    <!-- 加载失败 / 服务不存在：避免整页空白 -->
    <template v-else-if="!loading">
      <el-alert v-if="loadError" type="error" :closable="false" show-icon :title="loadError">
        <template #default>
          <el-button size="small" @click="load">重试</el-button>
          <el-button size="small" @click="router.push('/service')">返回服务列表</el-button>
        </template>
      </el-alert>
      <EmptyState v-else title="服务不存在或已被删除">
        <el-button @click="router.push('/service')">返回服务列表</el-button>
      </EmptyState>
    </template>
  </div>
</template>

<style scoped>
/* 生效状态：一条状态行，不是一张卡 */
.effective-bar {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-2) 0 var(--space-3);
  margin-bottom: var(--space-5);
  border-bottom: 1px solid var(--border-default);
}

/* ===== 纵向层级（C 档）=====
 * 一根脊柱把「服务 → 工具 → 版本 → 接入」串成一条线：
 * 层级关系由位置和那根线表达，不再靠四张并列卡片。 */
.hier-section {
  position: relative;
  padding-left: var(--space-5);
  padding-bottom: var(--space-6);
}
.hier-section::before {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 0;
  width: 1px;
  background: var(--border-default);
}
/* 最后一节只留一小段线头，暗示"到此为止" */
.hier-section:last-child::before {
  bottom: auto;
  height: 15px;
}
.hier-section:last-child {
  padding-bottom: 0;
}
.hier-head {
  position: relative;
  display: flex;
  align-items: center;
  gap: var(--space-3);
  min-height: 22px;
  margin-bottom: var(--space-3);
}
.hier-node {
  position: absolute;
  left: calc(var(--space-5) * -1 - 3px);
  top: 6px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--bg-canvas);
  border: 1.5px solid var(--border-control);
}
.hier-node.is-root {
  border-color: var(--accent);
  background: var(--accent-subtle);
}
.hier-title {
  margin: 0;
  font-size: var(--text-md);
  font-weight: 600;
  letter-spacing: -0.01em;
}
.hier-meta {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.hier-actions {
  margin-left: auto;
  display: flex;
  gap: var(--space-2);
}
.hier-body {
  min-width: 0;
}

/* 键值网格：比 el-descriptions 的表格线更轻，读起来像规格表 */
.kv {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--space-4) var(--space-6);
}
.kv-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.kv-item.is-wide {
  grid-column: 1 / -1;
}
.kv-k {
  font-size: var(--text-xs);
  letter-spacing: 0.02em;
  color: var(--text-tertiary);
}
.kv-v {
  font-size: var(--text-base);
  color: var(--text-primary);
  overflow-wrap: anywhere;
}
.kv-sub {
  display: block;
  margin-top: 2px;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.latest-tag {
  margin-left: var(--space-2);
}
.connect-pane {
  padding-top: var(--space-2);
}
.connect-hint {
  margin: var(--space-3) 0 var(--space-5);
  color: var(--text-secondary);
  font-size: var(--text-sm);
}
.connect-title {
  margin: var(--space-5) 0 var(--space-3);
  font-size: var(--text-sm);
  font-weight: 600;
}
.connect-code {
  margin: 0 0 var(--space-3);
  padding: var(--space-4);
  background: var(--bg-elevated);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-card);
  font-family: var(--font-mono);
  font-size: var(--text-sm);
  overflow-x: auto;
  white-space: pre;
}
</style>
