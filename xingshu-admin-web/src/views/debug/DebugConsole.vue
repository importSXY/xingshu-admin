<script setup lang="ts">
/**
 * 在线调试台（§3.4 / §4.6 线框）
 * 三栏：实例选择 + 工具树 ｜ 按 inputSchema 动态渲染参数表单 ｜ 结果面板
 * 快捷键：⌘/Ctrl+Enter 触发调用；localStorage 保留最近 20 条历史
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { CircleCheckFilled, CircleCloseFilled, Clock, CopyDocument, Cpu, Refresh } from '@/components/icons'
import { debugApi } from '@/api/debug'
import { useAppStore } from '@/stores/app'
import MonacoEditor from '@/components/MonacoEditor.vue'
import EmptyState from '@/components/EmptyState.vue'
import { latencyText, timeText } from '@/utils/format'
import type { DebugCallResult, DebugHistoryItem, DebugTool, JsonSchema } from '@/types'

const app = useAppStore()
const HISTORY_KEY = 'mcp_admin_debug_history'

/* ---- 实例与工具树 ---- */
const instanceId = ref<number | null>(null)
const tools = ref<DebugTool[]>([])
const toolsLoading = ref(false)
const keyword = ref('')

/** 工具按服务分组（运行时注册名 {service}_tools_{tool}） */
const groupedTools = computed(() => {
  const map = new Map<string, DebugTool[]>()
  for (const t of tools.value) {
    const idx = t.name.indexOf('_tools_')
    const group = idx > 0 ? t.name.slice(0, idx) : '未分组'
    const list = map.get(group) ?? []
    list.push(t)
    map.set(group, list)
  }
  const kw = keyword.value.trim().toLowerCase()
  const entries = [...map.entries()].map(([g, list]) => ({
    group: g,
    tools: kw ? list.filter((t) => t.name.toLowerCase().includes(kw) || (t.description ?? '').toLowerCase().includes(kw)) : list
  }))
  return entries.filter((g) => g.tools.length)
})

/* ---- 选中工具与参数表单 ---- */
const current = ref<DebugTool | null>(null)
const scalarArgs = ref<Record<string, unknown>>({})
const jsonArgs = ref<Record<string, string>>({}) // object/array 用 Monaco 编辑 JSON 文本

const properties = computed(() => current.value?.inputSchema?.properties ?? {})
const requiredSet = computed(() => new Set(current.value?.inputSchema?.required ?? []))

function chooseTool(t: DebugTool) {
  current.value = t
  scalarArgs.value = {}
  jsonArgs.value = {}
  for (const [k, v] of Object.entries(properties.value)) {
    if (v.type === 'object' || v.type === 'array') {
      jsonArgs.value[k] = v.type === 'object' ? '{}' : '[]'
    } else if (v.type === 'boolean') {
      scalarArgs.value[k] = false
    } else {
      scalarArgs.value[k] = v.default !== undefined ? v.default : undefined
    }
  }
}

/* ---- 调用 ---- */
const calling = ref(false)
const result = ref<DebugCallResult | null>(null)
const lastCallAt = ref('')

function buildArguments(): Record<string, unknown> {
  const args: Record<string, unknown> = {}
  for (const [k, v] of Object.entries(scalarArgs.value)) {
    if (v !== undefined && v !== '') args[k] = v
  }
  for (const [k, text] of Object.entries(jsonArgs.value)) {
    try {
      args[k] = JSON.parse(text)
    } catch {
      throw new Error(`参数 ${k} 的 JSON 不合法`)
    }
  }
  return args
}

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
    pushHistory(current.value.name, args, r)
  } finally {
    calling.value = false
  }
}

/* ---- 快捷键 ⌘/Ctrl+Enter ---- */
function onKeydown(e: KeyboardEvent) {
  if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
    e.preventDefault()
    call()
  }
}

/* ---- 历史（localStorage，最近 20 条） ---- */
const historyVisible = ref(false)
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
}

function restore(item: DebugHistoryItem) {
  const t = tools.value.find((x) => x.name === item.toolName)
  if (!t) {
    ElMessage.warning('该工具已不在运行时清单中')
    return
  }
  chooseTool(t)
  for (const [k, v] of Object.entries(item.arguments)) {
    const type = properties.value[k]?.type
    if (type === 'object' || type === 'array') {
      jsonArgs.value[k] = JSON.stringify(v, null, 2)
    } else {
      scalarArgs.value[k] = v
    }
  }
  historyVisible.value = false
  ElMessage.success('已回填历史参数')
}

/* ---- 结果展示 ---- */
const resultText = computed(() => {
  if (!result.value) return ''
  // 优先展示结构化结果（MCP 2025-06-18+ outputSchema），无则回退 content 文本
  if (result.value.structuredContent !== undefined && result.value.structuredContent !== null) {
    return JSON.stringify(result.value.structuredContent, null, 2)
  }
  const contents = result.value.content ?? []
  if (!contents.length) return '{}'
  return contents.map((c) => c.text ?? JSON.stringify(c, null, 2)).join('\n')
})
const prettyResult = computed(() => {
  const t = resultText.value
  try {
    return JSON.stringify(JSON.parse(t), null, 2)
  } catch {
    return t
  }
})
const requestPreview = computed(() => {
  try {
    return JSON.stringify(current.value ? buildArguments() : {}, null, 2)
  } catch {
    return '(存在非法 JSON)'
  }
})

async function copyResult() {
  await navigator.clipboard.writeText(prettyResult.value)
  ElMessage.success('已复制')
}

/* ---- 初始化 ---- */
onMounted(async () => {
  await app.loadInstances(true)
  if (!instanceId.value && app.instances.length) {
    instanceId.value = app.instances.find((i) => i.status !== 'DISABLED')?.id ?? app.instances[0].id
  }
  loadHistory()
  window.addEventListener('keydown', onKeydown)
})
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))

watch(instanceId, () => {
  tools.value = []
  current.value = null
  result.value = null
  loadTools()
})

/** 拉取运行时工具；可手动刷新（发布后无需重进页面） */
async function loadTools() {
  if (!instanceId.value) return
  toolsLoading.value = true
  try {
    const data = await debugApi.tools(instanceId.value)
    tools.value = Array.isArray(data) ? data : ((data as { tools?: DebugTool[] })?.tools ?? [])
  } catch (e) {
    const detail = e instanceof Error && e.message ? `：${e.message}` : ''
    ElMessage.error(`拉取运行时工具失败${detail}`)
  } finally {
    toolsLoading.value = false
  }
}
</script>

<template>
  <div class="debug-page">
    <!-- 页头 -->
    <div class="debug-top">
      <h1 class="page-title">在线调试</h1>
      <div class="top-right">
        <span class="text-secondary" style="font-size: var(--text-sm)">实例:</span>
        <el-select v-model="instanceId" placeholder="选择网关实例" style="width: 260px" fit-input-width>
          <el-option
            v-for="i in app.instances"
            :key="i.id"
            :label="`${i.name}（${i.baseUrl}）`"
            :value="i.id"
            :disabled="i.status === 'DISABLED'"
            :title="`${i.name}（${i.baseUrl}）`"
          />
        </el-select>
        <el-button @click="historyVisible = true">
          <el-icon style="margin-right: 4px"><Clock /></el-icon>历史（{{ history.length }}）
        </el-button>
      </div>
    </div>

    <div class="debug-body">
      <!-- 左：工具树 -->
      <aside class="col col-tools">
        <div class="tools-head">
          <el-input v-model="keyword" placeholder="过滤工具" clearable />
          <el-button
            circle
            :loading="toolsLoading"
            title="刷新工具列表"
            @click="loadTools"
          >
            <el-icon v-if="!toolsLoading"><Refresh /></el-icon>
          </el-button>
        </div>
        <el-skeleton v-if="toolsLoading" :rows="5" animated />
        <template v-else>
          <div v-for="g in groupedTools" :key="g.group" class="tool-group">
            <div class="group-name">
              <el-icon><Cpu /></el-icon> {{ g.group }}（{{ g.tools.length }}）
            </div>
            <div
              v-for="t in g.tools"
              :key="t.name"
              class="tool-item mono"
              :class="{ active: current?.name === t.name }"
              @click="chooseTool(t)"
              :title="t.description || t.name"
            >
              {{ t.name.includes('_tools_') ? t.name.split('_tools_')[1] : t.name }}
            </div>
          </div>
          <EmptyState
            v-if="!groupedTools.length"
            title="运行时无工具"
            desc="请确认服务已上线并发布到网关分组（default → /mcp，其余 → /mcp/{分组}）。"
          />
        </template>
      </aside>

      <!-- 中：参数表单 -->
      <main class="col col-form">
        <template v-if="current">
          <div class="tool-head">
            <div class="tool-title-row">
              <h3>{{ current.title || (current.name.includes('_tools_') ? current.name.split('_tools_')[1] : current.name) }}</h3>
              <el-tag v-if="!!current.annotations?.readOnlyHint" size="small" type="info">只读</el-tag>
              <el-tag v-if="!!current.annotations?.destructiveHint" size="small" type="danger">破坏性</el-tag>
              <el-tag v-if="current.outputSchema" size="small" type="success">结构化输出</el-tag>
            </div>
            <p class="text-secondary" style="margin: 0; font-size: var(--text-sm)">{{ current.description || '--' }}</p>
          </div>
          <el-form label-position="top">
            <el-form-item v-for="(schema, key) in properties" :key="key">
              <template #label>
                <span>
                  {{ key }}
                  <span v-if="requiredSet.has(key)" class="required-mark">*</span>
                  <span class="type-tag mono">{{ schema.type }}</span>
                </span>
              </template>
              <!-- string → input -->
              <el-input
                v-if="schema.type === 'string'"
                :model-value="String(scalarArgs[key] ?? '')"
                :placeholder="schema.description || key"
                @update:model-value="(v: string) => (scalarArgs[key] = v)"
              />
              <!-- number/integer → input-number -->
              <el-input-number
                v-else-if="schema.type === 'number' || schema.type === 'integer'"
                :model-value="scalarArgs[key] as number"
                controls-position="right"
                @update:model-value="(v: number | undefined) => (scalarArgs[key] = v)"
              />
              <!-- boolean → switch -->
              <el-switch v-else-if="schema.type === 'boolean'" :model-value="Boolean(scalarArgs[key])" @update:model-value="(v: boolean | string | number) => (scalarArgs[key] = !!v)" />
              <!-- object/array → Monaco JSON -->
              <MonacoEditor
                v-else
                :model-value="jsonArgs[key] ?? ''"
                language="json"
                height="140px"
                @update:model-value="(v: string) => (jsonArgs[key] = v)"
              />
              <p v-if="schema.description" class="form-tip">{{ schema.description }}</p>
            </el-form-item>
            <el-form-item v-if="!Object.keys(properties).length">
              <p class="text-secondary" style="font-size: var(--text-sm)">该工具无入参，可直接调用。</p>
            </el-form-item>
          </el-form>
          <el-button type="primary" size="large" :loading="calling" :disabled="!instanceId" style="width: 100%" @click="call">
            ⌘ / Ctrl+Enter 调用
          </el-button>
        </template>
        <EmptyState v-else title="从左侧选择工具" desc="工具树来自网关运行时 tools/list（与 Nacos 配置可对账）。" />
      </main>

      <!-- 右：结果面板 -->
      <aside class="col col-result">
        <template v-if="result">
          <div class="result-head">
            <span :class="result.isError ? 'text-danger' : 'text-success'" class="result-status">
              <el-icon class="result-status-icon">
                <CircleCloseFilled v-if="result.isError" /><CircleCheckFilled v-else />
              </el-icon>
              {{ result.isError ? '失败' : '成功' }}
            </span>
            <span class="mono text-tertiary">{{ latencyText(result.latencyMs) }}</span>
            <span class="mono text-tertiary" style="font-size: var(--text-xs)">{{ timeText(lastCallAt) }}</span>
            <el-button text size="small" @click="copyResult">
              <el-icon><CopyDocument /></el-icon>
            </el-button>
          </div>
          <MonacoEditor :model-value="prettyResult" language="json" readonly height="100%" />

          <el-collapse class="result-collapse">
            <el-collapse-item title="请求 / 原始响应" name="raw">
              <p class="raw-label">请求 arguments</p>
              <pre class="raw-block mono">{{ requestPreview }}</pre>
              <p class="raw-label">原始响应</p>
              <pre class="raw-block mono">{{ JSON.stringify(result, null, 2) }}</pre>
            </el-collapse-item>
          </el-collapse>
        </template>
        <template v-else-if="calling">
          <el-skeleton :rows="6" animated />
        </template>
        <EmptyState v-else title="无调用结果" desc="填写参数后按 ⌘/Ctrl+Enter 发起调用。" />
      </aside>
    </div>

    <!-- 历史抽屉 -->
    <el-drawer v-model="historyVisible" title="调用历史（最近 20 条）" size="480px">
      <el-table :data="history" size="small">
        <el-table-column label="工具" min-width="160">
          <template #default="{ row }"><span class="mono">{{ row.toolName }}</span></template>
        </el-table-column>
        <el-table-column label="耗时" width="90" align="right">
          <template #default="{ row }">
            <span class="mono">{{ latencyText(row.latencyMs) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="80">
          <template #default="{ row }">
            <span :class="row.isError ? 'text-danger' : 'text-success'">{{ row.isError ? '失败' : '成功' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="时间" width="140">
          <template #default="{ row }">
            <span style="font-size: var(--text-xs)" class="text-tertiary">{{ timeText(row.calledAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="" width="90">
          <template #default="{ row }">
            <el-button text size="small" @click="restore(row)">回填</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <EmptyState title="暂无历史" />
        </template>
      </el-table>
      <template #footer>
        <el-button class="btn-danger-calm" @click="clearHistory">清空历史</el-button>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.debug-page {
  height: 100%;
  display: flex;
  flex-direction: column;
  padding: 0;
}
.debug-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--space-4) var(--space-8);
}
.top-right {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}
.debug-body {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr) minmax(360px, 40%);
  border-top: 1px solid var(--border-default);
}
.col {
  min-height: 0;
  overflow-y: auto;
  padding: var(--space-4);
}
.col-tools {
  border-right: 1px solid var(--border-default);
  background: var(--bg-elevated);
}
.tools-head {
  display: flex;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}
.col-form {
  background: var(--bg-canvas);
}
.col-result {
  border-left: 1px solid var(--border-default);
  background: var(--bg-elevated);
  display: flex;
  flex-direction: column;
}
.tool-group {
  margin-bottom: var(--space-3);
}
.group-name {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
  padding: var(--space-1) var(--space-2);
}
.tool-item {
  padding: 6px var(--space-3) 6px var(--space-6);
  font-size: var(--text-sm);
  color: var(--text-secondary);
  border-radius: var(--radius-control);
  cursor: pointer;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.tool-item:hover {
  background: var(--bg-subtle);
}
.tool-item.active {
  background: var(--accent-subtle);
  color: var(--accent-text);
  font-weight: 500;
}
.tool-head {
  margin-bottom: var(--space-4);
}
.tool-title-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.tool-head h3 {
  margin: 0 0 var(--space-1);
}
.required-mark {
  color: var(--danger-text);
  margin-left: 2px;
}
.type-tag {
  margin-left: var(--space-2);
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.result-head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-3);
  flex-shrink: 0;
}
.result-status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 600;
  font-size: var(--text-base);
}
.result-status-icon {
  font-size: 15px;
}
.result-collapse {
  margin-top: var(--space-3);
  flex-shrink: 0;
}
.raw-label {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
  margin: var(--space-2) 0;
}
.raw-block {
  background: var(--bg-subtle);
  padding: var(--space-3);
  border-radius: var(--radius-control);
  overflow: auto;
  max-height: 200px;
  font-size: var(--text-xs);
  margin: 0;
}
</style>
