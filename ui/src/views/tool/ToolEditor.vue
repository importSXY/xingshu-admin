<script setup lang="ts">
/**
 * 工具编辑器（§3.2，最复杂组件）
 * 左侧锚点导航 + 中间分区表单 + 右侧 Monaco 只读 JSON 实时预览
 * 保存前：前端 template-lint 预检 → 后端 /templates/validate 复检 → 提交
 */
import { computed, nextTick, onMounted, onBeforeUnmount, ref } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Warning } from '@/components/icons'
import { toolApi, fromFlatModel } from '@/api/tool'
import { aiApi, type AiTemplateRepair } from '@/api/ai'
import { lintTool } from '@/utils/template-lint'
import SchemaTableEditor from '@/components/SchemaTableEditor.vue'
import TemplateEditor from '@/components/TemplateEditor.vue'
import JsonPreview from '@/components/JsonPreview.vue'
import DiffViewer from '@/components/DiffViewer.vue'
import ToolDescriptionFields from '@/components/ToolDescriptionFields.vue'
import { composeDescription } from '@/utils/tool-description'
import { useAppStore } from '@/stores/app'
import type {
  ArgPosition,
  JsonSchema,
  RequestTemplate,
  ToolDefinition,
  ToolDescriptionParts,
  ToolSectionKey
} from '@/types'

const route = useRoute()
const router = useRouter()
const app = useAppStore()
const serviceName = computed(() => String(route.params.name ?? ''))
const isCreate = computed(() => route.name === 'ToolCreate')
const toolNameParam = computed(() => (isCreate.value ? '' : String(route.params.tool ?? '')))

/* ================= 表单模型 ================= */

const name = ref('')
// 结构化描述：四段短文本，提交时由后端拼装成 tools[].description
const descParts = ref<ToolDescriptionParts>({})
const enabled = ref(true)
const inputSchema = ref<JsonSchema>({ type: 'object', properties: {} })
const method = ref('GET')
const url = ref('')
const headers = ref<Array<{ key: string; value: string }>>([])
const bodyMode = ref<'none' | 'json' | 'form' | 'query' | 'custom'>('none')
const customBody = ref('')
const argsPosition = ref<Record<string, ArgPosition>>({})
const responseMode = ref<'passthrough' | 'replace' | 'concat'>('passthrough')
const responseTemplate = ref('')
const errorResponseTemplate = ref('')

const METHOD_OPTIONS = ['GET', 'POST', 'PUT', 'DELETE', 'PATCH']
const POSITION_OPTIONS: ArgPosition[] = ['query', 'path', 'header', 'cookie', 'body']

const loading = ref(false)
const saving = ref(false)

/* ================= 组装产出 ================= */

const requestTemplate = computed<RequestTemplate>(() => {
  const rt: RequestTemplate = { method: method.value, url: url.value }
  const hs = headers.value.filter((h) => h.key)
  if (hs.length) rt.headers = hs
  if (bodyMode.value === 'json') rt.argsToJsonBody = true
  if (bodyMode.value === 'form') rt.argsToFormBody = true
  if (bodyMode.value === 'query') rt.argsToUrlParam = true
  if (bodyMode.value === 'custom' && customBody.value) rt.body = customBody.value
  return rt
})

/** 产出 tools[] 条目（与后端 toolsMeta 对应） */
const toolPayload = computed<ToolDefinition>(() => ({
  name: name.value.trim(),
  // 本地拼装仅用于右侧 JSON 预览；后端保存时会按 descriptionParts 重新拼装
  description: composeDescription(descParts.value),
  descriptionParts: {
    audience: (descParts.value.audience ?? '').trim(),
    whenToUse: (descParts.value.whenToUse ?? '').trim(),
    returns: (descParts.value.returns ?? '').trim(),
    cautions: (descParts.value.cautions ?? '').trim()
  },
  enabled: enabled.value,
  inputSchema: inputSchema.value,
  argsPosition: argsPosition.value,
  templates: {
    'json-go-template': {
      requestTemplate: requestTemplate.value,
      argsPosition: argsPosition.value,
      ...(responseMode.value !== 'passthrough' && responseTemplate.value
        ? { responseTemplate: responseTemplate.value }
        : {}),
      ...(errorResponseTemplate.value ? { errorResponseTemplate: errorResponseTemplate.value } : {})
    }
  }
}))

/** 右侧实时预览 */
const previewJson = computed(() => toolPayload.value)

/* ================= 未保存保护 ================= */

/** 保存点快照：与当前产出比对判断脏状态 */
const savedSnapshot = ref('')
function takeSnapshot() {
  savedSnapshot.value = JSON.stringify(toolPayload.value)
}
const dirty = computed(() => savedSnapshot.value !== '' && JSON.stringify(toolPayload.value) !== savedSnapshot.value)

function onBeforeUnload(e: BeforeUnloadEvent) {
  if (dirty.value) e.preventDefault()
}

onBeforeRouteLeave(async () => {
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm('有未保存的修改，离开后将丢失。', '未保存的修改', {
      type: 'warning',
      confirmButtonText: '放弃修改并离开',
      cancelButtonText: '继续编辑'
    })
    return true
  } catch {
    return false
  }
})

/* ================= 校验 ================= */

const issues = computed(() =>
  lintTool({
    name: name.value,
    inputSchema: inputSchema.value,
    requestTemplate: requestTemplate.value,
    argsPosition: argsPosition.value,
    responseTemplate: responseMode.value !== 'passthrough' ? responseTemplate.value : '',
    errorResponseTemplate: errorResponseTemplate.value
  })
)
const hasError = computed(() => issues.value.some((i) => i.severity === 'error'))

/* ================= AI 模版修复（§5.3） ================= */

const canAiRepair = computed(() => app.aiSceneEnabled('templateRepair'))
const repairLoading = ref(false)
const repairResult = ref<AiTemplateRepair | null>(null)
const repairSuggestionId = ref<number | null>(null)
const repairReason = ref('')

/** 只把「请求构造」段的错误交给模型，别的段的错误修模版也没用 */
const requestErrors = computed(() =>
  issues.value
    .filter((i) => i.severity === 'error' && i.section === 'request')
    .map((i) => i.message)
)

/** 忽略过的错误组合：同一组错误不再自动弹修复入口，改完错误后会重新出现 */
const dismissedSignature = ref('')
const repairVisible = computed(
  () => canAiRepair.value && requestErrors.value.length > 0 && requestErrors.value.join('|') !== dismissedSignature.value
)

async function aiRepairTemplate() {
  if (!canAiRepair.value || repairLoading.value) return
  const errors = requestErrors.value
  if (!errors.length) {
    ElMessage.info('请求构造没有可修复的错误')
    return
  }
  repairLoading.value = true
  repairReason.value = ''
  try {
    const r = await aiApi.repairTemplate({
      inputSchema: inputSchema.value as unknown as Record<string, unknown>,
      requestTemplate: JSON.parse(JSON.stringify(requestTemplate.value)),
      errors
    })
    if (!r.available) {
      repairReason.value = r.reason || 'AI 不可用'
      return
    }
    repairSuggestionId.value = r.suggestionId ?? null
    if (!r.repair) {
      repairReason.value = r.reason || '没有可用的修复建议'
      repairResult.value = null
      return
    }
    repairResult.value = r.repair
  } catch {
    /* 拦截器已提示 */
  } finally {
    repairLoading.value = false
  }
}

/** 采纳：把修复后的模版写回表单，然后丢弃建议（写回后仍要人复查再保存） */
function applyRepair() {
  const repair = repairResult.value
  if (!repair) return
  const rt = repair.requestTemplate
  const upper = (rt.method || '').toUpperCase()
  if (METHOD_OPTIONS.includes(upper)) method.value = upper
  url.value = rt.url ?? ''
  headers.value = (rt.headers ?? []).map((h) => ({ key: h.key, value: h.value }))
  if (rt.argsToJsonBody) bodyMode.value = 'json'
  else if (rt.argsToFormBody) bodyMode.value = 'form'
  else if (rt.argsToUrlParam) bodyMode.value = 'query'
  else if (rt.body) {
    bodyMode.value = 'custom'
    customBody.value = rt.body
  } else bodyMode.value = 'none'
  if (repairSuggestionId.value) {
    aiApi.markSuggestion(repairSuggestionId.value, 'applied').catch(() => {})
  }
  repairResult.value = null
  repairReason.value = ''
  repairSuggestionId.value = null
  ElMessage.success('已应用修复建议，请复查右侧预览后保存')
}

function dismissRepair() {
  if (repairSuggestionId.value) {
    aiApi.markSuggestion(repairSuggestionId.value, 'dismissed').catch(() => {})
  }
  // 记住这组错误，别人不用再被同一个入口打扰；错误变了才会重新出现
  dismissedSignature.value = requestErrors.value.join('|')
  repairResult.value = null
  repairReason.value = ''
  repairSuggestionId.value = null
}

/* ================= AI 辅助填写（§5.2 参数描述 / §5.4 工具描述） ================= */

const canAiDesc = computed(() => app.aiSceneEnabled('toolDesc'))
const canAiParam = computed(() => app.aiSceneEnabled('paramDesc'))
const descAiBusy = ref(false)
const paramAiBusy = ref(false)

const DESC_KEYS = ['audience', 'whenToUse', 'returns', 'cautions'] as const

/** 参数平铺自 inputSchema.properties（与导入向导同一口径） */
function currentParams() {
  const propsMap = inputSchema.value?.properties ?? {}
  const required = new Set(inputSchema.value?.required ?? [])
  return Object.entries(propsMap).map(([pname, schema]) => ({
    name: pname,
    type: (schema?.type as string) || 'string',
    required: required.has(pname),
    description: (schema?.description as string) ?? ''
  }))
}

/** 请求模版的 {{ .args.x }} 转成文档常见的 {x} 写法，模型更容易读懂路径参数 */
function aiPath() {
  const raw = url.value.trim() || `/${name.value || 'tool'}`
  return raw.replace(/\{\{\s*\.args\.(\w+)\s*\}\}/g, '{$1}')
}

/** 编辑页没有接口文档路径：用请求模版的 method + url 当上下文，title 用工具名 */
function aiContext() {
  return {
    method: (method.value || 'GET').toUpperCase(),
    path: aiPath(),
    title: name.value || undefined,
    params: currentParams()
  }
}

/** 补工具描述：只填空白段，写进表单后仍可手改 */
async function aiFillDescription() {
  if (!canAiDesc.value || descAiBusy.value) return
  const parts = descParts.value
  if (DESC_KEYS.every((k) => (parts[k] ?? '').trim())) {
    ElMessage.info('四段描述都已填写，不需要 AI 补全')
    return
  }
  descAiBusy.value = true
  try {
    const r = await aiApi.describeTool(aiContext())
    if (!r.available) {
      ElMessage.warning(r.reason || 'AI 不可用')
      return
    }
    if (!r.suggestion) {
      ElMessage.info(r.reason || 'AI 没有给出可用描述')
      return
    }
    const next: ToolDescriptionParts = { ...parts }
    let filled = 0
    for (const k of DESC_KEYS) {
      const value = (r.suggestion[k] ?? '').trim()
      if (!(next[k] ?? '').trim() && value) {
        next[k] = value
        filled += 1
      }
    }
    if (!filled) {
      ElMessage.info('AI 建议与你已写的内容重合，未覆盖')
      return
    }
    descParts.value = next
    if (r.suggestionId) aiApi.markSuggestion(r.suggestionId, 'applied').catch(() => {})
    ElMessage.success(`AI 已填入 ${filled} 段描述，可继续修改`)
  } catch {
    /* 拦截器已提示，保留原描述 */
  } finally {
    descAiBusy.value = false
  }
}

/** 补参数描述：只填空，直接写进 Schema 的「描述」列 */
async function aiFillParamDesc() {
  if (!canAiParam.value || paramAiBusy.value) return
  const params = currentParams()
  if (!params.length) {
    ElMessage.info('还没有入参，请先添加参数')
    return
  }
  if (params.every((p) => p.description.trim())) {
    ElMessage.info('参数描述都已填写，不需要 AI 补全')
    return
  }
  paramAiBusy.value = true
  try {
    const r = await aiApi.fillParamDescriptions({
      method: (method.value || 'GET').toUpperCase(),
      path: aiPath(),
      title: name.value || undefined,
      params,
      overwriteExisting: false
    })
    if (!r.available) {
      ElMessage.warning(r.reason || 'AI 不可用')
      return
    }
    let filled = 0
    for (const s of r.descriptions) {
      const prop = inputSchema.value?.properties?.[s.name]
      if (!prop || (prop.description ?? '').trim()) continue
      prop.description = s.description
      filled += 1
    }
    if (!filled) {
      ElMessage.info(r.reason || '没有可补全的参数描述')
      return
    }
    if (r.suggestionId) aiApi.markSuggestion(r.suggestionId, 'applied').catch(() => {})
    ElMessage.success(`AI 已填入 ${filled} 个参数说明，可继续修改`)
  } catch {
    /* 拦截器已提示，保留原描述 */
  } finally {
    paramAiBusy.value = false
  }
}

/* ================= 参数位置表（与 Schema 联动） ================= */

const schemaParams = computed(() => Object.keys(inputSchema.value?.properties ?? {}))
const requiredParams = computed(() => new Set(inputSchema.value?.required ?? []))

function ensurePositions() {
  const next: Record<string, ArgPosition> = {}
  for (const p of schemaParams.value) {
    next[p] = argsPosition.value[p] ?? (method.value === 'GET' ? 'query' : 'body')
  }
  argsPosition.value = next
}

/* ================= 分区锚点导航 ================= */

const sections: Array<{ key: ToolSectionKey; label: string; warn?: boolean }> = [
  { key: 'basic', label: '基本信息' },
  { key: 'schema', label: '入参 Schema' },
  { key: 'request', label: '请求构造' },
  { key: 'position', label: '参数位置' },
  { key: 'response', label: '响应改写' }
]

const activeSection = ref<ToolSectionKey>('basic')
const scroller = ref<HTMLDivElement>()

function scrollTo(section: ToolSectionKey) {
  activeSection.value = section
  const el = document.getElementById(`section-${section}`)
  if (el && scroller.value) {
    scroller.value.scrollTo({ top: el.offsetTop - 8, behavior: 'smooth' })
  }
}

function onScroll() {
  if (!scroller.value) return
  const top = scroller.value.scrollTop
  let current: ToolSectionKey = 'basic'
  for (const s of sections) {
    const el = document.getElementById(`section-${s.key}`)
    if (el && el.offsetTop - 40 <= top) current = s.key
  }
  activeSection.value = current
}

/** 校验错误跳转：点击预览区错误项 → 跳到对应分区并高亮 */
function jumpToSection(section: string) {
  scrollTo(section as ToolSectionKey)
}

const sectionErrorCount = computed(() => {
  const map: Partial<Record<ToolSectionKey, number>> = {}
  for (const i of issues.value.filter((x) => x.severity === 'error')) {
    map[i.section] = (map[i.section] ?? 0) + 1
  }
  return map
})

/* ================= 加载 ================= */

onMounted(async () => {
  if (!isCreate.value) {
    loading.value = true
    try {
      const flat = await toolApi.detail(serviceName.value, toolNameParam.value)
      const d = fromFlatModel(flat)
      name.value = d.name
      if (d.descriptionParts) {
        descParts.value = { ...d.descriptionParts }
      } else {
        // 存量工具只有成品描述：整段回填「做什么」，其余留空待人工拆分，避免丢信息
        descParts.value = { audience: d.description ?? '' }
      }
      enabled.value = d.enabled !== false
      inputSchema.value = d.inputSchema ?? { type: 'object', properties: {} }
      const tpl = d.templates?.['json-go-template']
      const rt = tpl?.requestTemplate
      if (rt) {
        method.value = rt.method || 'GET'
        url.value = rt.url || ''
        headers.value = (rt.headers ?? []).map((h) => ({ ...h }))
        if (rt.argsToJsonBody) bodyMode.value = 'json'
        else if (rt.argsToFormBody) bodyMode.value = 'form'
        else if (rt.argsToUrlParam) bodyMode.value = 'query'
        else if (rt.body) {
          bodyMode.value = 'custom'
          customBody.value = rt.body
        }
      }
      argsPosition.value = d.argsPosition ?? tpl?.argsPosition ?? {}
      if (tpl?.responseTemplate) {
        responseMode.value = 'replace'
        responseTemplate.value = tpl.responseTemplate
      }
      errorResponseTemplate.value = tpl?.errorResponseTemplate ?? ''
    } finally {
      loading.value = false
    }
  }
  ensurePositions()
  takeSnapshot()
  await nextTick()
  scroller.value?.addEventListener('scroll', onScroll, { passive: true })
  window.addEventListener('beforeunload', onBeforeUnload)
})

onBeforeUnmount(() => {
  scroller.value?.removeEventListener('scroll', onScroll)
  window.removeEventListener('beforeunload', onBeforeUnload)
})

/* ================= 保存 ================= */

async function save(publish: boolean) {
  // 「做什么」是拼装描述的必要项，缺失时后端也会拒绝，这里前置提示并定位到基本信息区
  if (!(descParts.value.audience ?? '').trim()) {
    scrollTo('basic')
    ElMessage.error('请填写「做什么」：一句话说明这个工具的用途')
    return
  }
  if (hasError.value) {
    const first = issues.value.find((i) => i.severity === 'error')
    if (first) scrollTo(first.section)
    ElMessage.error(`存在 ${issues.value.filter((i) => i.severity === 'error').length} 项校验错误，请修正后保存`)
    return
  }
  saving.value = true
  try {
    // 后端复检
    const result = await toolApi.validate({
      toolName: name.value.trim(),
      inputSchema: inputSchema.value,
      requestTemplate: requestTemplate.value,
      argsPosition: argsPosition.value,
      responseTemplate: responseMode.value !== 'passthrough' ? responseTemplate.value : '',
      errorResponseTemplate: errorResponseTemplate.value
    })
    if (result && result.valid === false) {
      const msgs = (result.errors ?? []).map((e) => e.message).join('；')
      ElMessage.error(`后端校验未通过：${msgs}`)
      return
    }
    const warnings = result?.warnings ?? []
    if (warnings.length) {
      try {
        await ElMessageBox.confirm(
          `存在 ${warnings.length} 项警告（${warnings.map((w) => w.message).join('；')}），仍要保存吗？`,
          '存在警告',
          { confirmButtonText: '仍然保存', cancelButtonText: '返回修改', type: 'warning' }
        )
      } catch {
        return
      }
    }
    if (isCreate.value) {
      await toolApi.create(serviceName.value, toolPayload.value)
      ElMessage.success(publish ? '已创建并发布，正在等待网关生效…' : '已保存草稿')
    } else {
      await toolApi.update(serviceName.value, toolNameParam.value, toolPayload.value)
      ElMessage.success(publish ? '已发布，正在等待网关生效…' : '已保存草稿')
    }
    takeSnapshot()
    // 发布场景跳转服务详情并自动触发工具级生效检测
    router.push({
      path: `/service/${encodeURIComponent(serviceName.value)}`,
      query: publish ? { trackTool: name.value.trim() } : {}
    })
  } finally {
    saving.value = false
  }
}

/* ================= 表头编辑 ================= */

function positionHint(param: string): string {
  const pos = argsPosition.value[param]
  if (pos === 'path') return `写入 URL 路径（{{ .args.${param} }}）`
  if (!pos) return '尚未指定参数位置'
  return `作为 ${pos} 参数注入`
}

function addHeader() {
  headers.value.push({ key: '', value: '' })
}
function removeHeader(idx: number) {
  headers.value.splice(idx, 1)
}
</script>

<template>
  <div class="tool-editor console" v-loading="loading">
    <div class="editor-top">
      <div class="breadcrumb">
        <a @click="router.push('/service')">服务管理</a>
        <span class="sep">/</span>
        <a @click="router.push(`/service/${encodeURIComponent(serviceName)}`)">{{ serviceName }}</a>
        <span class="sep">/</span>
        <span>工具</span>
        <span class="sep">/</span>
        <b>{{ name || '未命名' }}</b>
      </div>
      <div class="top-actions">
        <span class="st" :class="dirty ? 'dim' : 'ok'">
          <i></i>{{ dirty ? '有未保存修改' : '已同步' }}
        </span>
        <button class="btn" type="button" @click="router.back()">返回</button>
        <button v-perm="'developer'" class="btn" type="button" :disabled="saving" @click="save(false)">
          {{ saving ? '提交中…' : '保存草稿' }}
        </button>
        <button v-perm="'developer'" class="btn pri" type="button" :disabled="saving" @click="save(true)">
          {{ saving ? '提交中…' : '发布' }}
        </button>
      </div>
    </div>

    <div class="editor-body">
      <!-- 左：锚点导航 -->
      <nav class="anchor-nav">
        <a
          v-for="s in sections"
          :key="s.key"
          class="anchor-item"
          :class="{ active: activeSection === s.key, danger: !!sectionErrorCount[s.key] }"
          @click="scrollTo(s.key)"
        >
          {{ s.label }}
          <span v-if="sectionErrorCount[s.key]" class="anchor-count">{{ sectionErrorCount[s.key] }}</span>
          <el-icon v-else-if="s.warn" class="anchor-warn"><Warning /></el-icon>
        </a>
      </nav>

      <!-- 中：分区表单 -->
      <div ref="scroller" class="form-scroll">
        <!-- 基本信息 -->
        <section id="section-basic" class="form-section">
          <h3 class="section-title">
            基本信息
            <span class="section-actions">
              <el-button
                v-if="canAiDesc"
                text
                size="small"
                :loading="descAiBusy"
                @click="aiFillDescription"
              >AI 补全描述</el-button>
            </span>
          </h3>
          <el-form label-width="100px" label-position="left">
            <el-form-item label="工具名" required>
              <el-input v-model="name" :disabled="!isCreate" placeholder="queryOrderDetail" class="mono-input" />
              <p class="form-tip">
                仅允许字母/数字/下划线/中划线，禁止包含 <code>_tools_</code>；网关运行时注册名
                <code class="mono">{{ serviceName }}_tools_{{ name || 'xxx' }}</code>
              </p>
            </el-form-item>
            <ToolDescriptionFields v-model="descParts" />
            <el-form-item label="启用">
              <el-switch v-model="enabled" />
              <span class="form-tip inline">停用后 Agent 不再可见该工具</span>
            </el-form-item>
          </el-form>
        </section>

        <!-- 入参 Schema -->
        <section id="section-schema" class="form-section">
          <h3 class="section-title">
            入参 Schema
            <span class="section-actions">
              <el-button
                v-if="canAiParam"
                text
                size="small"
                :loading="paramAiBusy"
                @click="aiFillParamDesc"
              >AI 补全参数描述</el-button>
            </span>
          </h3>
          <SchemaTableEditor v-model="inputSchema" @update:model-value="ensurePositions" />
        </section>

        <!-- 请求构造 -->
        <section id="section-request" class="form-section">
          <h3 class="section-title">请求构造</h3>
          <el-form label-width="100px" label-position="left">
            <el-form-item label="Method">
              <el-select v-model="method" style="width: 140px">
                <el-option v-for="m in METHOD_OPTIONS" :key="m" :label="m" :value="m" />
              </el-select>
            </el-form-item>
            <el-form-item label="URL">
              <el-input v-model="url" placeholder="/order/{{ .args.orderId }}" class="mono-input" />
              <p class="form-tip">支持插值：<code>&#123;&#123; .args.x &#125;&#125;</code>（path 参数自动转插值）</p>
            </el-form-item>
            <el-form-item label="Headers">
              <div class="header-table">
                <div v-for="(h, i) in headers" :key="i" class="header-row">
                  <el-input v-model="h.key" placeholder="Content-Type" size="small" />
                  <el-input v-model="h.value" placeholder="application/json" size="small" />
                  <button class="btn sm" type="button" @click="removeHeader(i)">删除</button>
                </div>
                <button class="btn sm" type="button" @click="addHeader">添加 Header</button>
              </div>
            </el-form-item>
            <el-form-item label="Body 模式">
              <el-radio-group v-model="bodyMode">
                <el-radio value="none">无</el-radio>
                <el-radio value="json">JSON 透传（argsToJsonBody）</el-radio>
                <el-radio value="form">Form（argsToFormBody）</el-radio>
                <el-radio value="query">Query 透传（argsToUrlParam）</el-radio>
                <el-radio value="custom">自定义 body</el-radio>
              </el-radio-group>
              <p class="form-tip">argsToJsonBody / argsToFormBody / argsToUrlParam / 自定义 body 互斥，只能选一</p>
            </el-form-item>
            <el-form-item v-if="bodyMode === 'custom'" label="Body 模版">
              <TemplateEditor v-model="customBody" height="180px" />
            </el-form-item>
          </el-form>

          <!-- AI 模版修复：只在请求构造有错误时出现；应用后仍由校验器裁决，可以整体忽略 -->
          <div v-if="repairVisible" class="ai-repair">
            <div class="ai-repair-hd">
              <button
                class="btn sm"
                type="button"
                :disabled="repairLoading"
                @click="aiRepairTemplate"
              >
                {{ repairLoading ? 'AI 分析中…' : 'AI 尝试修复' }}
              </button>
              <span v-if="!repairResult" class="dim">{{ requestErrors.length }} 项错误可尝试修复</span>
              <span v-else class="dim">修复后已通过校验，确认无误再应用</span>
            </div>
            <div v-if="repairReason" class="ai-repair-reason">{{ repairReason }}</div>
            <template v-if="repairResult">
              <ul v-if="repairResult.notes.length" class="ai-repair-notes">
                <li v-for="(note, i) in repairResult.notes" :key="i">{{ note }}</li>
              </ul>
              <DiffViewer
                :original="JSON.stringify(requestTemplate, null, 2)"
                :modified="JSON.stringify(repairResult.requestTemplate, null, 2)"
                height="320px"
              />
              <div class="ai-repair-actions">
                <button class="btn sm primary" type="button" @click="applyRepair">应用修复</button>
                <button class="btn sm" type="button" @click="dismissRepair">忽略</button>
              </div>
            </template>
          </div>
        </section>

        <!-- 参数位置 -->
        <section id="section-position" class="form-section">
          <h3 class="section-title">参数位置</h3>
          <table>
            <thead>
              <tr>
                <th style="width: 200px">参数</th>
                <th style="width: 150px">位置</th>
                <th>说明</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in schemaParams" :key="p">
                <td>
                  <span class="mono">{{ p }}</span>
                  <span v-if="requiredParams.has(p)" class="required-mark">*</span>
                </td>
                <td>
                  <el-select
                    :model-value="argsPosition[p] ?? ''"
                    size="small"
                    placeholder="选择位置"
                    style="width: 120px"
                    @change="(v: string) => (argsPosition[p] = v as ArgPosition)"
                  >
                    <el-option v-for="opt in POSITION_OPTIONS" :key="opt" :label="opt" :value="opt" />
                  </el-select>
                </td>
                <td class="dim">{{ positionHint(p) }}</td>
              </tr>
              <tr v-if="!schemaParams.length">
                <td colspan="3">
                  <div class="empty">先在上方「入参 Schema」中添加参数</div>
                </td>
              </tr>
            </tbody>
          </table>
        </section>

        <!-- 响应改写 -->
        <section id="section-response" class="form-section">
          <h3 class="section-title">响应改写</h3>
          <el-radio-group v-model="responseMode" class="block-radio">
            <el-radio value="passthrough">透传原响应</el-radio>
            <el-radio value="replace">body 替换</el-radio>
            <el-radio value="concat">前置 + 后置拼接</el-radio>
          </el-radio-group>
          <TemplateEditor v-if="responseMode !== 'passthrough'" v-model="responseTemplate" height="200px" />
        </section>

        <!-- 错误改写：当前网关不消费 errorResponseTemplate，入口先隐藏，待上游支持后再放出 -->
      </div>

      <!-- 右：实时 JSON 预览 -->
      <aside class="preview-pane">
        <div class="preview-title">
          <span>tools[] JSON 实时预览</span>
          <span class="text-tertiary" style="font-size: var(--text-xs)">只读</span>
        </div>
        <JsonPreview :data="previewJson" :issues="issues" @jump="jumpToSection" />
      </aside>
    </div>
  </div>
</template>

<style scoped>
.tool-editor {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 0;
}
.editor-top {
  height: 52px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 20px;
  border-bottom: 1px solid var(--c-line);
  background: var(--c-panel);
}
.breadcrumb {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-sm);
  color: var(--c-dim);
  min-width: 0;
}
.breadcrumb a {
  cursor: pointer;
}
.breadcrumb a:hover {
  color: var(--c-text);
}
.breadcrumb b {
  font-family: var(--font-mono);
  font-weight: 500;
  color: var(--c-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.breadcrumb .sep {
  color: var(--c-line);
}
.top-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.editor-body {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 176px minmax(0, 1fr) minmax(360px, 460px);
  gap: var(--space-6);
  padding: var(--space-6) var(--space-8);
  max-width: 1680px;
  margin: 0 auto;
  width: 100%;
}

/* 左：锚点导航 */
.anchor-nav {
  position: sticky;
  top: 0;
  align-self: start;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.anchor-item {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 34px;
  padding: 0 var(--space-3);
  border-radius: var(--radius-control);
  font-size: var(--text-sm);
  color: var(--text-secondary);
  cursor: pointer;
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.anchor-item:hover {
  background: var(--bg-subtle);
}
.anchor-item.active {
  background: var(--accent-subtle);
  color: var(--accent-text);
  font-weight: 500;
}
.anchor-item.active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 2px;
  background: var(--accent);
  border-radius: 2px;
}
.anchor-item.danger {
  color: var(--danger-text);
}
.anchor-count {
  font-size: var(--text-xs);
  background: var(--danger-subtle);
  color: var(--danger-text);
  border-radius: var(--radius-pill);
  padding: 0 6px;
}
.anchor-warn {
  font-size: var(--fs-xs);
  color: var(--warning-text);
}

/* 中：表单 */
.form-scroll {
  overflow-y: auto;
  min-height: 0;
  padding-right: var(--space-2);
  scroll-behavior: smooth;
}
.form-section {
  padding: 14px 16px 6px;
  margin-bottom: 12px;
  background: var(--c-panel);
  border: 1px solid var(--c-line);
  border-radius: 7px;
}
.section-title {
  margin: 0 0 10px;
  font-size: var(--fs-xs);
  font-weight: 600;
  letter-spacing: 0.02em;
  display: flex;
  align-items: center;
  color: var(--c-text);
}
/* 区块标题右侧的次要操作（AI 补全），靠右对齐、不抢标题视觉权重 */
.section-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.form-tip.inline {
  margin: 0 0 0 var(--space-3);
}
.header-table {
  width: 100%;
}
.header-row {
  display: grid;
  grid-template-columns: 1fr 1fr 32px;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}
.required-mark {
  color: var(--danger-text);
  margin-left: 2px;
}
.block-radio {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
  margin-bottom: var(--space-4);
}

/* 右：预览 */
.preview-pane {
  display: flex;
  flex-direction: column;
  min-height: 0;
  background: var(--c-panel);
  border: 1px solid var(--c-line);
  border-radius: 7px;
  padding: 12px 13px;
  position: sticky;
  top: 0;
  height: calc(100vh - var(--topbar-height) - 56px - var(--space-12));
}
.preview-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: var(--text-sm);
  color: var(--text-secondary);
  margin-bottom: var(--space-3);
}
/* AI 模版修复：弱化存在感，只在有错误时用得上 */
.ai-repair {
  margin-top: var(--space-4);
  padding-top: var(--space-4);
  border-top: 1px dashed var(--border);
}
.ai-repair-hd {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  font-size: var(--text-sm);
}
.ai-repair-reason {
  margin-top: var(--space-2);
  font-size: var(--text-sm);
  color: var(--warning-text, var(--text-secondary));
}
.ai-repair-notes {
  margin: var(--space-3) 0;
  padding-left: 18px;
  font-size: var(--text-sm);
  color: var(--text-secondary);
  line-height: 1.7;
}
.ai-repair-actions {
  display: flex;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
</style>
