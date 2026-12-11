<script setup lang="ts">
/**
 * 在线调试（原型 04）
 * 布局：左侧工具清单 ｜ 右侧「工具详情 + 试调参数 + 响应」+ 底部调试记录
 * 数据：GET /debug/{instanceId}/tools（运行时 tools/list）、POST /debug/{instanceId}/call
 * 指标：/monitor/overview 的 topTools，用于工具行的调用量与成功率
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { debugApi } from '@/api/debug'
import { monitorApi } from '@/api/monitor'
import { useAppStore } from '@/stores/app'
import { copyText as copyToClipboard } from '@/utils/clipboard'
import { formatNumber, latencyText, timeText } from '@/utils/format'
import { highlightJson } from '@/utils/highlight'
import type { DebugCallResult, DebugHistoryItem, DebugTool, JsonSchema, MonitorOverview } from '@/types'

const app = useAppStore()
const HISTORY_KEY = 'mcp_admin_debug_history'

/* ---- 实例 ---- */
const instanceId = ref<number | null>(null)
const currentInst = computed(() => app.instances.find((i) => i.id === instanceId.value) ?? null)

/* ---- 工具清单 ---- */
const tools = ref<DebugTool[]>([])
const toolsLoading = ref(false)
const keyword = ref('')

/** 运行时工具名形如 {service}_tools_{tool}，按前缀分组 */
function groupOf(name: string): string {
  const i = name.indexOf('_tools_')
  return i > 0 ? name.slice(0, i) : 'default'
}
function shortName(name: string): string {
  const i = name.indexOf('_tools_')
  return i > 0 ? name.slice(i + 7) : name
}

const groupedTools = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const map = new Map<string, DebugTool[]>()
  for (const t of tools.value) {
    if (kw && !`${t.name} ${t.description ?? ''}`.toLowerCase().includes(kw)) continue
    const list = map.get(groupOf(t.name)) ?? []
    list.push(t)
    map.set(groupOf(t.name), list)
  }
  return [...map.entries()]
    .map(([group, list]) => ({ group, tools: list }))
    .sort((a, b) => a.group.localeCompare(b.group))
})

/** 分组折叠：服务多时先收起不关心的分组，减少左侧列表噪音 */
const collapsed = ref<Set<string>>(new Set())
function toggleGroup(group: string) {
  const next = new Set(collapsed.value)
  if (next.has(group)) next.delete(group)
  else next.add(group)
  collapsed.value = next
}

/* ---- 工具指标（来自监控概览） ---- */
const overview = ref<MonitorOverview | null>(null)
const statsMap = computed(() => new Map((overview.value?.topTools ?? []).map((t) => [t.toolName, t])))

function statOf(name: string) {
  return statsMap.value.get(name)
}
function rateOf(name: string): number | null {
  return statOf(name)?.successRate ?? null
}
function chipOf(name: string): string {
  const r = rateOf(name)
  if (r == null) return '·'
  return r >= 99 ? 'OK' : 'WARN'
}
function chipClass(name: string): string {
  const r = rateOf(name)
  if (r == null) return ''
  return r >= 99 ? 'ok' : 'warn'
}
/** 列表行只保留极短指标；无调用数据不占位，把宽度让给工具名 */
function listMeta(name: string): string {
  const s = statOf(name)
  if (!s) return ''
  return `${formatNumber(s.total)}/h`
}
function detailMeta(name: string): string {
  const s = statOf(name)
  if (!s) return '近 1h 无调用'
  return `近 1h ${formatNumber(s.total)} 次 · ${s.successRate.toFixed(1)}% · P95 ${latencyText(s.maxLatencyMs)}`
}

/* ---- 选中工具 ---- */
const current = ref<DebugTool | null>(null)
const scalarArgs = ref<Record<string, unknown>>({})
const jsonArgs = ref<Record<string, string>>({})

const properties = computed<Record<string, JsonSchema>>(() => current.value?.inputSchema?.properties ?? {})
const requiredSet = computed(() => new Set(current.value?.inputSchema?.required ?? []))
const requiredText = computed(() =>
  (current.value?.inputSchema?.required ?? []).length
    ? (current.value?.inputSchema?.required as string[]).join(', ')
    : '无必填'
)
const schemaText = computed(() =>
  current.value?.inputSchema ? JSON.stringify(current.value.inputSchema, null, 2) : '{}'
)
const schemaHtml = computed(() => highlightJson(schemaText.value))
const schemaEmpty = computed(() => !Object.keys(properties.value).length)

function typeOf(schema?: JsonSchema): string {
  return String(schema?.type ?? 'object')
}

function resetArgs() {
  const t = current.value
  scalarArgs.value = {}
  jsonArgs.value = {}
  if (!t) return
  for (const [k, v] of Object.entries(properties.value)) {
    const type = typeOf(v)
    if (type === 'object' || type === 'array') {
      jsonArgs.value[k] = type === 'object' ? '{}' : '[]'
    } else if (type === 'boolean') {
      scalarArgs.value[k] = v.default !== undefined ? !!v.default : false
    } else {
      scalarArgs.value[k] = v.default !== undefined ? v.default : undefined
    }
  }
}

function chooseTool(t: DebugTool) {
  current.value = t
  result.value = null
  tab.value = 'result'
  resetArgs()
}

function setScalar(key: string, v: unknown) {
  scalarArgs.value[key] = v
}
function onText(key: string, e: Event) {
  setScalar(key, (e.target as HTMLInputElement | HTMLTextAreaElement).value)
}
function onNumber(key: string, e: Event) {
  const raw = (e.target as HTMLInputElement).value
  setScalar(key, raw === '' ? undefined : Number(raw))
}
function onJson(key: string, e: Event) {
  jsonArgs.value[key] = (e.target as HTMLTextAreaElement).value
}

/* ---- 调用 ---- */
const calling = ref(false)
const result = ref<DebugCallResult | null>(null)
const lastCallAt = ref('')
const tab = ref<'result' | 'raw'>('result')

function buildArguments(): Record<string, unknown> {
  const args: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(scalarArgs.value)) {
    if (v !== undefined && v !== '') args[k] = v
  }
  for (const [k, text] of Object.entries(jsonArgs.value)) {
    try {
      args[k] = JSON.parse(text || 'null')
    } catch {
      throw new Error(`参数 ${k} 的 JSON 不合法`)
    }
  }
  return args
}

const requestArguments = computed<Record<string, unknown>>(() => {
  try {
    return buildArguments()
  } catch {
    return {}
  }
})

async function call() {
  if (!current.value || !instanceId.value || calling.value) return
  let args: Record<string, unknown>
  try {
    args = buildArguments()
  } catch (e) {
    ElMessage.error((e as Error).message)
    return
  }
  calling.value = true
  result.value = null
  try {
    const r = await debugApi.call(instanceId.value, current.value.name, args)
    result.value = r
    lastCallAt.value = new Date().toISOString()
    tab.value = 'result'
    pushHistory(current.value.name, args, r)
  } finally {
    calling.value = false
  }
}

/* ---- 响应渲染 ---- */
const resultText = computed(() => {
  const r = result.value
  if (!r) return ''
  if (r.structuredContent !== undefined && r.structuredContent !== null) {
    return JSON.stringify(r.structuredContent, null, 2)
  }
  const contents = r.content ?? []
  if (!contents.length) return '{}'
  const texts = contents.map((c) => c.text ?? JSON.stringify(c, null, 2))
  const joined = texts.join('\n')
  try {
    return JSON.stringify(JSON.parse(joined), null, 2)
  } catch {
    return joined
  }
})

const rawText = computed(() =>
  result.value
    ? JSON.stringify(
        {
          jsonrpc: '2.0',
          id: 1,
          result: {
            content: result.value.content ?? [],
            structuredContent: result.value.structuredContent,
            isError: result.value.isError
          }
        },
        null,
        2
      )
    : ''
)

const shownText = computed(() => (tab.value === 'result' ? resultText.value : rawText.value))
const shownHtml = computed(() => highlightJson(shownText.value))

const statusLine = computed(() => {
  const r = result.value
  if (!r) return ''
  return `// ${r.isError ? 'isError true' : '200 OK'} · ${latencyText(r.latencyMs)} · ${(r.content ?? []).length} 块内容`
})

async function copyResult() {
  if (!shownText.value) return
  if (await copyToClipboard(shownText.value)) {
    ElMessage.success('已复制')
  } else {
    ElMessage.error('复制失败')
  }
}

/** 生成等价 curl，便于贴进流水线/工单 */
async function copyCurl() {
  if (!current.value) {
    ElMessage.warning('请先选择工具')
    return
  }
  const base = currentInst.value?.baseUrl ?? 'http://<gateway>'
  const body = {
    jsonrpc: '2.0',
    id: 1,
    method: 'tools/call',
    params: { name: current.value.name, arguments: requestArguments.value }
  }
  const curl = `curl -X POST '${base}/mcp' \\
  -H 'Content-Type: application/json' \\
  -H 'Accept: application/json, text/event-stream' \\
  -H 'Authorization: Bearer <token>' \\
  -d '${JSON.stringify(body)}'`
  if (await copyToClipboard(curl)) {
    ElMessage.success('curl 已复制到剪贴板')
  } else {
    ElMessage.error('复制失败')
  }
}

/* ---- 调试记录（localStorage，最近 20 条） ---- */
const history = ref<DebugHistoryItem[]>([])

function loadHistory() {
  try {
    history.value = JSON.parse(localStorage.getItem(HISTORY_KEY) || '[]')
  } catch {
    history.value = []
  }
}
function pushHistory(toolName: string, args: Record<string, unknown>, r: DebugCallResult) {
  const item: DebugHistoryItem = {
    id: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
    toolName,
    instanceId: instanceId.value!,
    arguments: args,
    isError: r.isError,
    latencyMs: r.latencyMs,
    calledAt: new Date().toISOString()
  }
  history.value = [item, ...history.value].slice(0, 20)
  localStorage.setItem(HISTORY_KEY, JSON.stringify(history.value))
}
function clearHistory() {
  history.value = []
  localStorage.removeItem(HISTORY_KEY)
  ElMessage.success('已清空调试记录')
}
function instanceName(id: number): string {
  return app.instances.find((i) => i.id === id)?.name ?? `#${id}`
}
function restore(item: DebugHistoryItem) {
  const t = tools.value.find((x) => x.name === item.toolName)
  if (!t) {
    ElMessage.warning('该工具已不在运行时清单中')
    return
  }
  chooseTool(t)
  for (const [k, v] of Object.entries(item.arguments)) {
    const type = typeOf(properties.value[k] ?? {})
    if (type === 'object' || type === 'array') jsonArgs.value[k] = JSON.stringify(v, null, 2)
    else scalarArgs.value[k] = v
  }
  ElMessage.success('已回填历史参数')
}

/* ---- 初始化 ---- */
async function loadTools() {
  if (!instanceId.value) return
  toolsLoading.value = true
  try {
    const data = await debugApi.tools(instanceId.value)
    tools.value = Array.isArray(data) ? data : (data as { tools?: DebugTool[] })?.tools ?? []
    if (!current.value && tools.value.length) chooseTool(tools.value[0])
  } catch (e) {
    const detail = e instanceof Error && e.message ? `：${e.message}` : ''
    ElMessage.error(`拉取运行时工具失败${detail}`)
    tools.value = []
  } finally {
    toolsLoading.value = false
  }
}

async function loadOverview() {
  try {
    overview.value = await monitorApi.overview()
  } catch {
    overview.value = null
  }
}

function onKeydown(e: KeyboardEvent) {
  if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
    e.preventDefault()
    call()
  }
}

onMounted(async () => {
  await app.loadInstances(true)
  if (!instanceId.value && app.instances.length) {
    instanceId.value = app.instances.find((i) => i.status !== 'DISABLED')?.id ?? app.instances[0].id
  }
  loadHistory()
  loadOverview()
  loadTools()
  window.addEventListener('keydown', onKeydown)
})
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))

watch(instanceId, () => {
  tools.value = []
  current.value = null
  result.value = null
  loadTools()
})
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>在线调试</h1>
        <div class="sub">
          以已授权客户端身份调用 tools/call，走网关全链路（鉴权 → 分组 → 上游服务），结果自动入审计
        </div>
      </div>
      <div class="acts">
        <el-select v-model="instanceId" style="width: 176px" placeholder="选择实例">
          <el-option
            v-for="i in app.instances"
            :key="i.id"
            :label="`${i.name}${i.status === 'DISABLED' ? '（停用）' : ''}`"
            :value="i.id"
            :disabled="i.status === 'DISABLED'"
          />
        </el-select>
        <div class="seg">
          <button type="button" class="on">tools/call</button>
          <button type="button" disabled title="后端未暴露 tools/list 代理，工具清单由调试接口返回">tools/list</button>
          <button type="button" disabled title="资源读取能力暂未开放">resources</button>
        </div>
        <button class="btn" type="button" @click="copyCurl">生成 curl</button>
        <button class="btn pri" type="button" :disabled="!current || calling" @click="call">
          {{ calling ? '运行中…' : '运行' }}
        </button>
      </div>
    </div>

    <div class="split">
      <!-- 左：工具清单 -->
      <div class="card">
        <div class="ch">
          <h2>工具</h2>
          <span class="hint">{{ tools.length }}</span>
          <div class="r">
            <button class="btn sm" type="button" :disabled="toolsLoading" @click="loadTools">刷新</button>
          </div>
        </div>
        <div style="padding: 0 14px 6px">
          <input v-model="keyword" class="inp" placeholder="过滤工具名 / 描述" />
        </div>
        <div class="tlist">
          <template v-for="g in groupedTools" :key="g.group">
            <button
              type="button"
              class="grp-t"
              :class="{ closed: collapsed.has(g.group) }"
              @click="toggleGroup(g.group)"
            >
              <span class="caret">▾</span>
              <span class="gname">{{ g.group }}</span>
              <span class="cnt">{{ g.tools.length }}</span>
            </button>
            <button
              v-for="t in collapsed.has(g.group) ? [] : g.tools"
              :key="t.name"
              class="titem"
              type="button"
              :class="{ on: current?.name === t.name }"
              :title="t.name"
              @click="chooseTool(t)"
            >
              <span class="n">{{ shortName(t.name) }}</span>
              <span v-if="statOf(t.name)" class="d">
                <span class="chip" :class="chipClass(t.name)">{{ chipOf(t.name) }}</span>
                {{ listMeta(t.name) }}
              </span>
            </button>
          </template>
          <div v-if="toolsLoading" class="empty">正在拉取运行时工具…</div>
          <div v-else-if="!groupedTools.length" class="empty">运行时无工具</div>
        </div>
      </div>

      <!-- 右：详情 / 参数 / 响应 -->
      <div class="stack">
        <div class="card" v-if="current">
          <div class="ch pad">
            <h2 class="mono" style="font-size: var(--fs-sm)">{{ current.name }}</h2>
            <span class="chip">{{ groupOf(current.name) }}</span>
            <span v-if="current.annotations?.readOnlyHint" class="chip">readOnly</span>
            <span v-if="current.annotations?.destructiveHint" class="chip">destructive</span>
            <span v-if="current.outputSchema" class="chip">structured output</span>
            <div class="r">
              <span class="mono" :style="{ color: chipClass(current.name) ? 'var(--c-text)' : 'var(--c-dim)' }">
                {{ detailMeta(current.name) }}
              </span>
            </div>
          </div>
          <div class="pad" style="padding-top: 0">
            <div style="font-size: var(--fs-sm); color: var(--c-muted); line-height: 1.7">
              {{ current.description || '该工具未提供描述' }}
            </div>
          </div>
          <div class="ch">
            <h2>输入 Schema</h2>
            <span class="hint">tools/list → inputSchema</span>
            <div class="r"><span class="mono">required: {{ requiredText }}</span></div>
          </div>
          <div class="pad" style="padding-top: 0">
            <div class="code wrap" style="max-height: 220px"><pre v-html="schemaHtml"></pre></div>
          </div>
        </div>
        <div class="card" v-else>
          <div class="pad"><div class="empty">从左侧选择工具</div></div>
        </div>

        <div class="card" v-if="current">
          <div class="ch pad">
            <h2>试调参数</h2>
            <span class="hint">调用将写入审计日志</span>
            <div class="r"><span class="mono">⌘ / Ctrl + Enter 运行</span></div>
          </div>
          <div class="fields" v-if="!schemaEmpty">
            <div v-for="(schema, key) in properties" :key="key" class="field">
              <label>
                {{ key }}
                <em v-if="requiredSet.has(key)">*</em>
                <span class="chip">{{ typeOf(schema) }}</span>
              </label>
              <input
                v-if="typeOf(schema) === 'string'"
                class="inp"
                :value="String(scalarArgs[key] ?? '')"
                :placeholder="schema.description || key"
                @input="onText(String(key), $event)"
              />
              <input
                v-else-if="typeOf(schema) === 'number' || typeOf(schema) === 'integer'"
                class="inp"
                type="number"
                :value="scalarArgs[key] as number"
                @input="onNumber(String(key), $event)"
              />
              <div v-else-if="typeOf(schema) === 'boolean'" class="inline-ctl">
                <button
                  class="sw"
                  type="button"
                  :class="{ on: !!scalarArgs[key] }"
                  :aria-label="`${key} 开关`"
                  @click="setScalar(String(key), !scalarArgs[key])"
                ></button>
                <span class="mono">{{ scalarArgs[key] ? 'true' : 'false' }}</span>
              </div>
              <textarea
                v-else
                class="inp mono"
                rows="4"
                :value="jsonArgs[key] ?? ''"
                @input="onJson(String(key), $event)"
              ></textarea>
            </div>
          </div>
          <div v-else class="pad" style="padding-top: 0">
            <div class="empty">该工具无入参，可直接运行</div>
          </div>
          <div class="ok-line">
            <button class="btn" type="button" @click="resetArgs">重置</button>
            <button class="btn pri" type="button" :disabled="calling" @click="call">
              {{ calling ? '运行中…' : '运行 tools/call' }}
            </button>
          </div>
        </div>

        <div class="card">
          <div class="ch pad">
            <h2>响应</h2>
            <span class="hint">JSON-RPC 2.0</span>
            <div class="r">
              <span class="tab" :class="{ on: tab === 'result' }" @click="tab = 'result'">结果</span>
              <span class="tab" :class="{ on: tab === 'raw' }" @click="tab = 'raw'">原始报文</span>
              <button class="btn sm" type="button" :disabled="!result" @click="copyResult">复制</button>
            </div>
          </div>
          <div class="pad" style="padding-top: 0">
            <div v-if="calling" class="empty">正在调用 {{ current?.name }}…</div>
            <div v-else-if="result" class="code wrap" style="max-height: 320px">
              <span class="c">{{ statusLine }}</span>
              <pre v-html="shownHtml"></pre>
            </div>
            <div v-else class="empty">运行后在此查看响应</div>
          </div>
          <div class="ok-line" v-if="result && !calling">
            <span class="st" :class="result.isError ? 'bad' : 'ok'">
              <i></i>isError {{ result.isError }}
            </span>
            <span>{{ latencyText(result.latencyMs) }}</span>
            <span>{{ (result.content ?? []).length }} 块内容</span>
            <span style="margin-left: auto" class="mono">{{ timeText(lastCallAt) }}</span>
          </div>
        </div>
      </div>
    </div>

    <!-- 调试记录 -->
    <div class="card">
      <div class="ch pad">
        <h2>调试记录</h2>
        <span class="hint">仅本机保留最近 20 条 · 全量落审计</span>
        <div class="r">
          <span>{{ history.length }} 条</span>
          <button class="btn sm" type="button" :disabled="!history.length" @click="clearHistory">清空</button>
        </div>
      </div>
      <table>
        <thead>
          <tr>
            <th>时间</th>
            <th>工具</th>
            <th>实例</th>
            <th>参数</th>
            <th>结果</th>
            <th style="text-align: right">耗时</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="h in history" :key="h.id">
            <td class="num">{{ new Date(h.calledAt).toLocaleTimeString('zh-CN', { hour12: false }) }}</td>
            <td class="sname">{{ h.toolName }}</td>
            <td class="dim">{{ instanceName(h.instanceId) }}</td>
            <td class="mono dim" style="max-width: 220px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap">
              {{ Object.keys(h.arguments).length ? JSON.stringify(h.arguments) : '{}' }}
            </td>
            <td>
              <span class="st" :class="h.isError ? 'bad' : 'ok'">
                <i></i>{{ h.isError ? 'isError true' : '200 OK' }}
              </span>
            </td>
            <td class="num">{{ latencyText(h.latencyMs) }}</td>
            <td><button class="btn sm" type="button" @click="restore(h)">回填</button></td>
          </tr>
          <tr v-if="!history.length">
            <td colspan="7"><div class="empty">尚无调试记录</div></td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
/* 工具栏与右侧「详情 / 参数 / 响应」同排等高：底边对齐，工具清单在卡内滚动而不是露出空白 */
.split {
  align-items: stretch;
}
.split > .card {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.split > .card > .tlist {
  flex: 1 1 auto;
  min-height: 0;
  max-height: calc(100vh - 300px);
}
/* 工具栏内容过多时右列整体被拉高：末卡（响应）吃掉余量，底边仍与左卡齐平 */
.split > .stack {
  min-height: 0;
}
.split > .stack > .card:last-child {
  flex: 1;
}
</style>
