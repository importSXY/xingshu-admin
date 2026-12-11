<script setup lang="ts">
/**
 * 接口导入向导（§3.3） 4 步：
 * ① 选来源 → ② 分组树 + 接口勾选 → ③ 草稿预览（行内改工具名）→ ④ 目标服务 + 冲突策略 → 发布
 * 来源支持 YApi 与 OpenAPI/Swagger，用户在本页填写地址与凭证，后端按 sourceType 分发解析。
 * createDraft 返回 {draftId, toolCount, warnings}，需再调 draft(id) 拿全量
 * DraftTool.name 是工具名字段（非 toolName）
 * _unmapped 为对象，warnings 为字符串数组
 * publishDraft 用 {overrideConflicts, selectedToolNames} 替代 conflictStrategy/overwriteTools
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { WarningFilled, Folder, Link } from '@/components/icons'
import ToolDescriptionFields from '@/components/ToolDescriptionFields.vue'
import { apiDocApi } from '@/api/apidoc'
import { aiApi, type AiDupPair } from '@/api/ai'
import { serviceApi } from '@/api/service'
import { confirmByName } from '@/composables/operation'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { formatDateTime, relativeTime } from '@/utils/format'
import { composeDescription, isDescriptionComplete } from '@/utils/tool-description'
import type {
  ApiDocSourcePayload,
  ApiDocSourceType,
  DraftTool,
  ImportDraft,
  ImportPublishResult,
  ServiceListItem,
  ApiDocCat,
  ApiDocInterface,
  ApiDocSourceConfig,
  ToolDescriptionParts
} from '@/types'

const router = useRouter()
const auth = useAuthStore()
const app = useAppStore()

const step = ref(1)
const submitting = ref(false)

/* ---- 数据源 ---- */
const sources = ref<ApiDocSourceConfig[]>([])
const cats = ref<ApiDocCat[]>([])
const interfaces = ref<ApiDocInterface[]>([])
const services = ref<ServiceListItem[]>([])
const treeLoading = ref(false)

/* ---- 步骤 1 ---- */
const selectedSource = ref<number | null>(null)

/* ---- 步骤 2 ---- */
const selectedCatId = ref<number | null>(null)
const pathFilter = ref('')
const selectedInterfaceIds = ref<number[]>([])

/** 分组树扁平化（携带层级深度，用于缩进渲染） */
const flatCats = computed<{ cat: ApiDocCat; depth: number }[]>(() => {
  const out: { cat: ApiDocCat; depth: number }[] = []
  const walk = (nodes: ApiDocCat[] | undefined, depth: number) => {
    for (const n of nodes ?? []) {
      out.push({ cat: n, depth })
      walk(n.children, depth + 1)
    }
  }
  walk(cats.value, 0)
  return out
})

/** 选中分组 + 其全部子孙分组的 id 集合；null 表示不按分组筛选 */
const scopeCatIds = computed<Set<number> | null>(() => {
  const target = selectedCatId.value
  if (target === null) return null
  let found: ApiDocCat | null = null
  const find = (nodes: ApiDocCat[] | undefined): boolean => {
    for (const n of nodes ?? []) {
      if (n.id === target) {
        found = n
        return true
      }
      if (find(n.children)) return true
    }
    return false
  }
  find(cats.value)
  const ids = new Set<number>([target])
  const collect = (n: ApiDocCat) => n.children?.forEach((c) => {
    ids.add(c.id)
    collect(c)
  })
  if (found) collect(found)
  return ids
})

const visibleInterfaces = computed(() =>
  interfaces.value.filter((i) => {
    if (scopeCatIds.value && !scopeCatIds.value.has(i.catId ?? -1)) return false
    if (pathFilter.value.trim() && !i.path.toLowerCase().includes(pathFilter.value.trim().toLowerCase())) return false
    return true
  })
)

/* ---- 步骤 3 ---- */
const draftId = ref<number | null>(null)
const draftTools = ref<DraftTool[]>([])
const draftWarnings = ref<string[]>([])

/** 正在展开描述编辑的工具行下标（用下标而非工具名，避开改名导致状态丢失） */
const expandedDesc = ref<number[]>([])
function toggleDesc(idx: number) {
  const i = expandedDesc.value.indexOf(idx)
  if (i >= 0) expandedDesc.value.splice(i, 1)
  else expandedDesc.value.push(idx)
}
const incompleteCount = computed(
  () => draftTools.value.filter((t) => !isDescriptionComplete(t.descriptionParts)).length
)

/* ---- AI 辅助（§5.1 工具名 / §5.2 参数描述）：能力未开启时按钮不出现，主流程不受影响 ---- */

const canAiName = computed(() => app.aiSceneEnabled('toolName'))
const canAiParam = computed(() => app.aiSceneEnabled('paramDesc'))
/** 任一场景可用即显示「AI 一键补全」，单次点击把命名、描述、参数说明一起补齐 */
const canAiAny = computed(
  () => canAiName.value || canAiParam.value || app.aiSceneEnabled('toolDesc')
)
/** AI 生成的命名理由，按行下标存；手工改名后清空 */
const aiNaming = ref<Record<number, string>>({})
/** AI 采纳过的行，用于「还原」回机械名 */
const aiTouched = ref<number[]>([])
/** 人工改过的行：批量建议跳过，避免覆盖用户的决定 */
const manualNames = ref<number[]>([])
const aiBusy = ref(false)
/** 一键补全当前所处的阶段，直接显示在按钮上 */
const aiProgress = ref('')

/** 机械名：与后端 suggestName 同构，作为「还原」的落点 */
function mechanicalName(row: DraftTool): string {
  return `${(row.sourceMethod ?? 'get').toLowerCase()}_${(row.sourcePath ?? '').replace(/[^a-zA-Z0-9]+/g, '_')}`
}

function markManual(idx: number) {
  if (!manualNames.value.includes(idx)) manualNames.value = [...manualNames.value, idx]
  if (aiTouched.value.includes(idx)) aiTouched.value = aiTouched.value.filter((i) => i !== idx)
  if (aiNaming.value[idx]) {
    const next = { ...aiNaming.value }
    delete next[idx]
    aiNaming.value = next
  }
}

/**
 * 建议工具名（core）：批量时跳过人工改过的行，单行 targets 则强制覆盖。
 * 不管理 loading 与成功提示，统一由 aiFillAll 汇总。
 */
async function suggestNamesCore(targets: number[] | null) {
  const rows = draftTools.value
  const indices = rows
    .map((_, i) => i)
    .filter((i) => (targets ? targets.includes(i) : !manualNames.value.includes(i)))
  if (!indices.length) return { applied: 0, failed: 0 }
  const picked = new Set(indices)
  try {
    const r = await aiApi.suggestToolNames({
      serviceName: targetService.value || undefined,
      existingNames: rows.filter((_, i) => !picked.has(i)).map((t) => t.name).filter(Boolean),
      tools: indices.map((i) => ({
        key: String(i),
        method: rows[i].sourceMethod ?? 'GET',
        path: rows[i].sourcePath ?? '',
        title: rows[i].sourceTitle,
        paramNames: Object.keys(rows[i].inputSchema?.properties ?? {})
      }))
    })
    if (!r.available) {
      ElMessage.warning(r.reason || 'AI 不可用，已保留原工具名')
      return { applied: 0, failed: 0 }
    }
    for (const s of r.suggestions) {
      const idx = Number(s.key)
      if (!Number.isInteger(idx) || !rows[idx]) continue
      rows[idx].name = s.name
      if (s.reason) aiNaming.value = { ...aiNaming.value, [idx]: s.reason }
      if (!aiTouched.value.includes(idx)) aiTouched.value = [...aiTouched.value, idx]
      manualNames.value = manualNames.value.filter((i) => i !== idx)
    }
    if (r.reason) ElMessage.warning(r.reason)
    // 工具名是直接填进草稿的，收到即视为采纳
    if (r.suggestions.length && r.suggestionId) {
      aiApi.markSuggestion(r.suggestionId, 'applied').catch(() => {})
    }
    return { applied: r.suggestions.length, failed: r.failedKeys.length }
  } catch {
    return { applied: 0, failed: 0 }
  }
}

function restoreName(idx: number) {
  draftTools.value[idx].name = mechanicalName(draftTools.value[idx])
  aiTouched.value = aiTouched.value.filter((i) => i !== idx)
  const next = { ...aiNaming.value }
  delete next[idx]
  aiNaming.value = next
  markManual(idx)
}

/** 草稿参数平铺在 inputSchema.properties（导入器保证只有一层） */
function paramsOf(row: DraftTool) {
  const props = row.inputSchema?.properties ?? {}
  const required = row.inputSchema?.required ?? []
  return Object.entries(props).map(([name, schema]) => ({
    name,
    type: (schema?.type as string) || 'string',
    required: required.includes(name),
    description: (schema?.description as string) || ''
  }))
}

/** 补参数描述（core）：直接写进输入框，只填空，返回填充个数；-1 表示请求失败 */
async function fillParamsCore(row: DraftTool): Promise<number> {
  const params = paramsOf(row)
  if (!params.length) return 0
  try {
    const r = await aiApi.fillParamDescriptions({
      method: row.sourceMethod ?? 'GET',
      path: row.sourcePath ?? '',
      title: row.sourceTitle,
      params,
      overwriteExisting: false
    })
    if (!r.available) {
      ElMessage.warning(r.reason || 'AI 不可用')
      return -1
    }
    let filled = 0
    for (const s of r.descriptions) {
      const prop = row.inputSchema?.properties?.[s.name]
      if (!prop || (prop.description ?? '').trim()) continue
      prop.description = s.description
      filled += 1
    }
    if (filled && r.suggestionId) aiApi.markSuggestion(r.suggestionId, 'applied').catch(() => {})
    return filled
  } catch {
    return -1
  }
}

/** 手工编辑参数描述：与 AI 写的是同一个字段，改完立即生效，无需额外确认 */
function setParamDesc(idx: number, name: string, value: string) {
  const prop = draftTools.value[idx]?.inputSchema?.properties?.[name]
  if (prop) prop.description = value
}

/* ---- §5.4 工具描述：做什么 / 何时用 / 返回什么 / 注意事项 ---- */

const canAiDesc = computed(() => app.aiSceneEnabled('toolDesc'))
const DESC_KEYS = ['audience', 'whenToUse', 'returns', 'cautions'] as const

/** 补工具描述（core）：只填当前为空的段，返回填充段数；-1 表示请求失败 */
async function describeCore(row: DraftTool): Promise<number> {
  const current = row.descriptionParts ?? {}
  if (DESC_KEYS.every((k) => (current[k] ?? '').trim())) return 0
  try {
    const r = await aiApi.describeTool({
      method: row.sourceMethod ?? 'GET',
      path: row.sourcePath ?? '',
      title: row.sourceTitle,
      params: paramsOf(row)
    })
    if (!r.available) {
      ElMessage.warning(r.reason || 'AI 不可用')
      return -1
    }
    if (!r.suggestion) return 0
    const next: ToolDescriptionParts = { ...current }
    let filled = 0
    for (const k of DESC_KEYS) {
      const value = (r.suggestion[k] ?? '').trim()
      if (!(next[k] ?? '').trim() && value) {
        next[k] = value
        filled += 1
      }
    }
    if (!filled) return 0
    row.descriptionParts = next
    if (r.suggestionId) aiApi.markSuggestion(r.suggestionId, 'applied').catch(() => {})
    return filled
  } catch {
    return -1
  }
}

/**
 * 一键 AI 补全：工具名 → 工具描述 → 参数说明。
 * 三件事都只补空白、不覆盖人工内容；单行失败不影响其它行，最后一次性汇总提示。
 */
async function aiFillAll() {
  if (aiBusy.value || !canAiAny.value) return
  const rows = draftTools.value
  if (!rows.length) return
  aiBusy.value = true
  aiProgress.value = '工具名…'
  const stat = { named: 0, nameFailed: 0, desc: 0, param: 0, failed: 0 }
  try {
    if (canAiName.value) {
      const r = await suggestNamesCore(null)
      stat.named = r.applied
      stat.nameFailed = r.failed
    }
    // 只处理还有缺口的行：描述四段不全，或存在空参数说明
    const todo = rows.filter(
      (row) =>
        (canAiDesc.value && !isDescriptionComplete(row.descriptionParts)) ||
        (canAiParam.value && paramsOf(row).some((p) => !p.description.trim()))
    )
    if (todo.length) aiProgress.value = '描述与参数说明…'
    await mapLimit(todo, 4, async (row) => {
      if (canAiDesc.value && !isDescriptionComplete(row.descriptionParts)) {
        const n = await describeCore(row)
        if (n < 0) stat.failed += 1
        else stat.desc += n
      }
      if (canAiParam.value && paramsOf(row).some((p) => !p.description.trim())) {
        const n = await fillParamsCore(row)
        if (n < 0) stat.failed += 1
        else stat.param += n
      }
    })
    const parts: string[] = []
    if (stat.named) parts.push(`命名 ${stat.named} 个`)
    if (stat.desc) parts.push(`描述 ${stat.desc} 段`)
    if (stat.param) parts.push(`参数说明 ${stat.param} 个`)
    if (parts.length) {
      ElMessage.success(`AI 补全完成：${parts.join(' / ')}，可继续修改`)
    } else {
      ElMessage.info('没有可补全的内容，需要填写的都已存在')
    }
    const warn: string[] = []
    if (stat.nameFailed) warn.push(`${stat.nameFailed} 个工具名没有合法建议`)
    if (stat.failed) warn.push(`${stat.failed} 项生成失败已保留原内容`)
    if (warn.length) ElMessage.warning(`${warn.join('；')}，请手工确认`)
  } finally {
    aiBusy.value = false
    aiProgress.value = ''
  }
}

/** 固定并发跑任务：接口是逐行调用的，限流避免一次打出几十个请求 */
async function mapLimit<T>(items: T[], limit: number, task: (item: T) => Promise<void>) {
  let cursor = 0
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (cursor < items.length) {
      const item = items[cursor++]
      try {
        await task(item)
      } catch {
        /* 单行失败由 task 内部记账，不影响其它行 */
      }
    }
  })
  await Promise.all(workers)
}

/** 整行点击展开描述；输入框、按钮等交互元素上的点击不触发展开 */
function onDraftRowClick(idx: number, e: MouseEvent) {
  const el = e.target as HTMLElement | null
  if (el?.closest('input, textarea, select, button, a, label')) return
  // 正在选中文字（复制路径）时不要误触展开/收起
  if (window.getSelection()?.toString()) return
  toggleDesc(idx)
}

/* ---- 步骤 4 ---- */
const targetService = ref('')
const conflictStrategy = ref<'skip' | 'overwrite'>('skip')
const result = ref<ImportPublishResult | null>(null)

/* ---- 步骤 4：语义查重（只提示，不自动改名或合并） ---- */
const canAiDup = computed(() => app.aiSceneEnabled('dedup'))
const dupBusy = ref(false)
const dupPairs = ref<AiDupPair[]>([])
const dupSummary = ref('')
const dupSuggestionId = ref<number | null>(null)

function resetDup() {
  dupPairs.value = []
  dupSummary.value = ''
  dupSuggestionId.value = null
}

/** 换目标服务、或回去改了草稿，旧的比对结果都失效了，直接清掉，避免张冠李戴 */
watch(targetService, resetDup)
watch(draftTools, resetDup, { deep: true })

async function checkDuplicates() {
  if (!canAiDup.value || dupBusy.value) return
  if (!targetService.value) {
    ElMessage.info('先选择目标服务，才能和它已有的工具比对')
    return
  }
  dupBusy.value = true
  try {
    const detail = await serviceApi.detail(targetService.value)
    const existing = (detail.toolSpec?.tools ?? []).map((t) => ({
      name: t.name,
      description: t.description ?? ''
    }))
    const drafts = draftTools.value.map((t) => ({
      name: t.name || suggestName(t),
      description: composeDescription(t.descriptionParts) || t.description || ''
    }))
    const r = await aiApi.checkDuplicates({
      serviceName: targetService.value,
      existingTools: existing,
      draftTools: drafts
    })
    if (!r.available) {
      dupSummary.value = r.reason || 'AI 不可用'
      ElMessage.warning(dupSummary.value)
      return
    }
    dupPairs.value = r.pairs ?? []
    dupSuggestionId.value = r.suggestionId ?? null
    // 后端把调用失败写进 reason（available 仍为 true）：有 reason 就照实说，别报「没有重复」
    dupSummary.value = dupPairs.value.length
      ? `与已有 ${existing.length} 个工具比对，发现 ${dupPairs.value.length} 处疑似重复`
      : r.reason || `与已有 ${existing.length} 个工具比对，没有发现语义重复`
    if (r.truncated) dupSummary.value += '（工具较多，仅比对了前若干条）'
  } catch {
    /* 拦截器已提示 */
  } finally {
    dupBusy.value = false
  }
}

/** 用户判断这些其实不重复：按「忽略」记账，采纳率里就不会被算作白提 */
function dismissDuplicates() {
  if (dupSuggestionId.value) {
    aiApi.markSuggestion(dupSuggestionId.value, 'dismissed').catch(() => {})
  }
  resetDup()
}

const unmappedCount = computed(() => draftTools.value.filter((t) => t._unmapped && Object.keys(t._unmapped).length).length)

/* ---- 发布预览 / 结果摘要 ---- */
const targetServiceToolCount = computed(
  () => services.value.find((s) => s.name === targetService.value)?.toolCount ?? 0
)
const wroteCount = computed(
  () => (result.value?.success?.length ?? 0) + (result.value?.overridden?.length ?? 0)
)
const failedCount = computed(() => result.value?.failed?.length ?? 0)
const skippedCount = computed(() => result.value?.skipped?.length ?? 0)
/** 全成功 / 部分成功 / 全失败三态，决定结果横幅配色 */
const resultTone = computed<'ok' | 'warn' | 'bad'>(() =>
  failedCount.value === 0 ? 'ok' : wroteCount.value === 0 ? 'bad' : 'warn'
)
const resultTitle = computed(() => {
  const svc = result.value?.targetMcpService || targetService.value
  if (resultTone.value === 'ok') return `发布完成，${wroteCount.value} 个工具已写入 ${svc}`
  if (resultTone.value === 'bad') return `发布失败，${failedCount.value} 个工具均未写入`
  return `部分完成：${wroteCount.value} 个已写入，${failedCount.value} 个失败`
})
const resultSub = computed(() => {
  const parts: string[] = []
  if (skippedCount.value) parts.push(`${skippedCount.value} 个同名工具被跳过`)
  if (failedCount.value) parts.push('失败原因见下表')
  return parts.join('；')
})

async function loadSources() {
  try {
    sources.value = await apiDocApi.sources()
  } catch {
    /* 拦截器已提示 */
  }
}

onMounted(async () => {
  loadSources()
  try {
    const svc = await serviceApi.list({ pageNo: 1, pageSize: 500 })
    services.value = svc?.list ?? []
  } catch {
    /* 忽略 */
  }
})

/* ---- 步骤 1 内嵌的项目管理（原「系统管理 → YApi 项目」页迁移；添加放开到研发，改/删限管理员或创建人，后端服务层同口径校验） ---- */

/** 管理员可维护全部项目；研发仅可改删自己创建的（createdBy 为创建人邮箱） */
function canManageSource(row: ApiDocSourceConfig): boolean {
  if (auth.hasRole('admin')) return true
  const me = auth.user?.email?.toLowerCase()
  return !!me && !!row.createdBy && row.createdBy.toLowerCase() === me
}
const sourceDialogVisible = ref(false)
const editingSource = ref<ApiDocSourceConfig | null>(null)
const sourceForm = ref({
  name: '',
  sourceType: 'YAPI' as ApiDocSourceType,
  baseUrl: '',
  specUrl: '',
  authHeader: '',
  credential: ''
})
const savingSource = ref(false)
const testingSource = ref(false)

/** 来源类型选项：新增/编辑下拉与列表标签共用 */
const SOURCE_TYPES = [
  { value: 'YAPI' as ApiDocSourceType, label: 'YApi', hint: 'YApi 控制台项目，填写站点地址与项目 token' },
  {
    value: 'OPENAPI' as ApiDocSourceType,
    label: 'Swagger / OpenAPI',
    hint: 'Swagger、Knife4j、springdoc、Apifox 等导出的 OpenAPI 文档地址，支持 JSON / YAML'
  }
]

function sourceLabel(type?: string): string {
  return SOURCE_TYPES.find((t) => t.value === type)?.label ?? type ?? '--'
}

/** 列表展示的地址：YApi 取站点，OpenAPI 取文档地址 */
function sourceAddress(row: ApiDocSourceConfig): string {
  return row.sourceType === 'OPENAPI' ? row.specUrl || '--' : row.baseUrl || '--'
}

function openSourceDialog(row?: ApiDocSourceConfig) {
  editingSource.value = row ?? null
  sourceForm.value = {
    name: row?.name ?? '',
    sourceType: row?.sourceType ?? 'YAPI',
    baseUrl: row?.baseUrl ?? '',
    specUrl: row?.specUrl ?? '',
    authHeader: row?.authHeader ?? '',
    credential: ''
  }
  sourceDialogVisible.value = true
}

/** 表单 → 提交体；编辑时凭证留空表示不修改 */
function sourcePayload(): ApiDocSourcePayload {
  const f = sourceForm.value
  return {
    name: f.name.trim(),
    sourceType: f.sourceType,
    baseUrl: f.baseUrl.trim(),
    specUrl: f.specUrl.trim(),
    authHeader: f.authHeader.trim(),
    ...(f.credential ? { credential: f.credential } : {})
  }
}

async function testSource() {
  if (!sourcePayload().name) {
    ElMessage.warning('请先填写来源名称')
    return
  }
  testingSource.value = true
  try {
    const r = await apiDocApi.testSource({
      ...sourcePayload(),
      ...(editingSource.value ? { id: editingSource.value.id } : {})
    })
    ElMessage.success(`连接成功：${r.source || '已获取文档'}`)
  } catch (e) {
    ElMessage.error(e instanceof Error && e.message ? e.message : '连接失败，请检查地址与凭证')
  } finally {
    testingSource.value = false
  }
}

async function saveSource() {
  if (!sourceForm.value.name.trim()) {
    ElMessage.warning('请填写来源名称')
    return
  }
  savingSource.value = true
  try {
    if (editingSource.value) {
      await apiDocApi.updateSource(editingSource.value.id, sourcePayload())
      ElMessage.success('已保存')
    } else {
      await apiDocApi.createSource(sourcePayload())
      ElMessage.success('已创建')
    }
    sourceDialogVisible.value = false
    loadSources()
  } finally {
    savingSource.value = false
  }
}

async function removeSource(row: ApiDocSourceConfig) {
  try {
    await confirmByName({
      name: row.name,
      tip: `删除后使用该来源的导入向导将不可用。请输入名称 ${row.name} 确认。`,
      title: '删除接口来源',
      confirmText: '删除来源'
    })
    await apiDocApi.removeSource(row.id)
    ElMessage.success('已删除')
    loadSources()
  } catch {
    /* 取消 */
  }
}

async function loadTree(sourceId: number) {
  treeLoading.value = true
  try {
    const [c, list] = await Promise.all([
      apiDocApi.cats(sourceId),
      apiDocApi.interfaces(sourceId)
    ])
    cats.value = c ?? []
    interfaces.value = list ?? []
  } catch (e) {
    ElMessage.error(
      e instanceof Error && e.message
        ? e.message
        : '拉取接口数据失败，请检查来源地址与凭证是否正确'
    )
  } finally {
    treeLoading.value = false
  }
}

async function chooseSource(id: number) {
  selectedSource.value = id
  selectedCatId.value = null
  selectedInterfaceIds.value = []
  await loadTree(id)
  step.value = 2
}

function chooseCat(id: number) {
  selectedCatId.value = id
}

function toggleAllVisible(checked: boolean) {
  const ids = visibleInterfaces.value.map((i) => i.id)
  if (checked) {
    const set = new Set([...selectedInterfaceIds.value, ...ids])
    selectedInterfaceIds.value = [...set]
  } else {
    const remove = new Set(ids)
    selectedInterfaceIds.value = selectedInterfaceIds.value.filter((id) => !remove.has(id))
  }
}

const selectedSet = computed(() => new Set(selectedInterfaceIds.value))

function toggleOne(id: number, checked: boolean) {
  if (checked) {
    if (!selectedInterfaceIds.value.includes(id)) {
      selectedInterfaceIds.value = [...selectedInterfaceIds.value, id]
    }
  } else {
    selectedInterfaceIds.value = selectedInterfaceIds.value.filter((x) => x !== id)
  }
}

const allVisibleSelected = computed(
  () => visibleInterfaces.value.length > 0 && visibleInterfaces.value.every((i) => selectedInterfaceIds.value.includes(i.id))
)
const someVisibleSelected = computed(
  () => visibleInterfaces.value.some((i) => selectedInterfaceIds.value.includes(i.id)) && !allVisibleSelected.value
)

async function generateDraft() {
  if (!selectedSource.value || !selectedInterfaceIds.value.length) {
    ElMessage.warning('请至少勾选一个接口')
    return
  }
  submitting.value = true
  try {
    // createDraft 返回 {draftId, toolCount, warnings}
    const created = await apiDocApi.createDraft({
      sourceId: selectedSource.value,
      interfaceIds: selectedInterfaceIds.value
    })
    draftId.value = created.draftId
    draftWarnings.value = created.warnings ?? []
    // 拿全量草稿
    const full: ImportDraft = await apiDocApi.draft(created.draftId)
    draftTools.value = full.draft?.tools ?? []
    expandedDesc.value = []
    if (full.draft?.warnings?.length) draftWarnings.value = full.draft.warnings
    step.value = 3
    ElMessage.success(`已生成 ${draftTools.value.length} 个工具草稿，请核对工具名与描述`)
  } finally {
    submitting.value = false
  }
}

function suggestName(t: DraftTool) {
  return t.name || `${(t.sourceMethod ?? 'get').toLowerCase()}_${(t.sourcePath ?? '').replace(/[^a-zA-Z0-9]+/g, '_')}`
}

/** 离开草稿预览前先落库：工具名与描述都是在这一步改的，直接跳转会丢改动 */
async function goStep4() {
  if (!draftId.value) {
    step.value = 4
    return
  }
  submitting.value = true
  try {
    await apiDocApi.updateDraft(draftId.value, { tools: draftTools.value, warnings: draftWarnings.value })
    step.value = 4
  } catch {
    /* 拦截器已提示，停留在当前步骤 */
  } finally {
    submitting.value = false
  }
}

async function publishDraft() {
  if (!draftId.value || !targetService.value) {
    ElMessage.warning('请选择目标 MCP 服务')
    return
  }
  submitting.value = true
  try {
    // updateDraft body 为草稿内容本体 {tools, warnings}
    await apiDocApi.updateDraft(draftId.value, { tools: draftTools.value, warnings: draftWarnings.value })
    const r = await apiDocApi.publishDraft(draftId.value, {
      targetMcpService: targetService.value,
      overrideConflicts: conflictStrategy.value === 'overwrite',
      selectedToolNames: conflictStrategy.value === 'overwrite' ? draftTools.value.map((t) => t.name) : undefined
    })
    result.value = r
    step.value = 5
    // 步骤切换本身没有视觉反馈，必须显式告知结果
    const wrote = (r.success?.length ?? 0) + (r.overridden?.length ?? 0)
    const failed = r.failed?.length ?? 0
    const skipped = r.skipped?.length ?? 0
    if (wrote === 0 && failed > 0) {
      ElMessage.error(`发布失败：${failed} 个工具未写入，请查看结果报告`)
    } else if (failed > 0 || skipped > 0) {
      ElMessage.warning(
        `已发布 ${wrote} 个工具${failed ? `，${failed} 个失败` : ''}${skipped ? `，${skipped} 个跳过` : ''}`
      )
    } else {
      ElMessage.success(`已发布 ${wrote} 个工具到 ${r.targetMcpService}`)
    }
  } finally {
    submitting.value = false
  }
}

function reset() {
  step.value = 1
  selectedSource.value = null
  selectedInterfaceIds.value = []
  draftTools.value = []
  draftWarnings.value = []
  result.value = null
}

/** failed 元素为 "工具名: 原因" 字符串，拆分展示（兼容对象形态，避免脏数据导致整页渲染失败） */
function parseFailed(s: string | { name?: string; reason?: string }): { name: string; reason: string } {
  if (s && typeof s === 'object') return { name: s.name ?? '--', reason: s.reason ?? '' }
  const idx = s.indexOf(':')
  if (idx > 0) return { name: s.slice(0, idx), reason: s.slice(idx + 1).trim() }
  return { name: s, reason: '' }
}
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <div style="font-family: var(--font-mono); font-size: var(--fs-2xs); color: var(--c-dim)">
          <a style="cursor: pointer" @click="router.push('/tool')">工具</a> / 接口导入
        </div>
        <h1>接口导入</h1>
        <div class="sub">从 YApi、Swagger / OpenAPI 等来源批量生成 MCP 工具草稿，确认后发布到目标服务</div>
      </div>
      <div class="acts">
        <button v-if="step === 1" v-perm="'developer'" class="btn pri" type="button" @click="openSourceDialog()">
          添加来源
        </button>
      </div>
    </div>

    <div class="card" style="padding: 14px 16px">
      <div class="steps" style="border: 0; margin: 0">
        <div class="step" :class="{ done: step > 1, cur: step === 1 }">
          <div class="sdot">1</div>
          <div>
            <div class="b">选择来源</div>
            <div class="d">YApi / OpenAPI 地址</div>
          </div>
        </div>
        <div class="step" :class="{ done: step > 2, cur: step === 2 }">
          <div class="sdot">2</div>
          <div>
            <div class="b">勾选接口</div>
            <div class="d">按分组筛选并勾选</div>
          </div>
        </div>
        <div class="step" :class="{ done: step > 3, cur: step === 3 }">
          <div class="sdot">3</div>
          <div>
            <div class="b">草稿预览</div>
            <div class="d">行内修改工具名</div>
          </div>
        </div>
        <div class="step" :class="{ cur: step >= 4 }">
          <div class="sdot">4</div>
          <div>
            <div class="b">发布</div>
            <div class="d">目标服务与冲突策略</div>
          </div>
        </div>
      </div>
    </div>

    <!-- ① 选择项目（内嵌项目管理：可选已有项目，也可就地添加/编辑/删除） -->
    <div v-show="step === 1" class="card">
      <div class="ch">
        <h2>接口来源</h2>
        <span class="hint">点击来源行，开始导入该来源下的接口</span>
        <div class="r">
          <span>{{ sources.length }} 个来源</span>
        </div>
      </div>
      <!-- 列宽合计控制在可视区内：地址不再单独占一列（30+ 字符的 URL 会和名称抢同一行），
           改成名称下方一行小字，一行读一个来源。 -->
      <div v-if="sources.length" class="tblwrap">
        <table>
          <thead>
            <tr>
              <th>来源</th>
              <th style="width: 150px">类型</th>
              <th style="width: 100px">凭证</th>
              <th style="width: 120px">创建时间</th>
              <th style="width: 110px"></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in sources" :key="row.id" class="row-click" @click="chooseSource(row.id)">
              <td>
                <div class="src-cell">
                  <el-icon class="proj-icon"><Folder /></el-icon>
                  <div class="src-main">
                    <span class="proj-name">{{ row.name }}</span>
                    <span class="src-addr" :title="sourceAddress(row)">{{ sourceAddress(row) }}</span>
                  </div>
                </div>
              </td>
              <td><span class="chip">{{ sourceLabel(row.sourceType) }}</span></td>
              <td class="dim">{{ row.tokenMask || '未配置' }}</td>
              <!-- 只留相对时间，完整时刻放 title：两段拼起来会折行 -->
              <td class="dim" :title="formatDateTime(row.createdAt)">{{ relativeTime(row.createdAt) }}</td>
              <td style="text-align: right">
                <template v-if="canManageSource(row)">
                  <button class="btn sm" type="button" @click.stop="openSourceDialog(row)">编辑</button>
                  <button class="btn sm danger" type="button" @click.stop="removeSource(row)">删除</button>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">
        <b>还没有接好的接口来源</b>
        <div style="margin-top: 5px">添加 YApi 或 OpenAPI 文档地址后，即可批量导入接口生成工具。</div>
        <button v-perm="'developer'" class="btn pri" type="button" style="margin-top: 12px" @click="openSourceDialog()">
          添加来源
        </button>
      </div>

      <!-- 来源添加/编辑弹窗 -->
      <el-dialog v-model="sourceDialogVisible" class="source-dialog" width="560px" align-center>
        <template #header>
          <div class="dlg-head">
            <p class="dlg-head__title">{{ editingSource ? '编辑接口来源' : '添加接口来源' }}</p>
            <p class="dlg-head__sub">配置后可在导入向导第一步选择该来源抓取接口</p>
          </div>
        </template>

        <el-form label-position="top" class="source-form">
          <!-- 组一：来源身份 -->
          <div class="form-block">
            <el-form-item label="来源类型" required>
              <el-radio-group v-model="sourceForm.sourceType" :disabled="!!editingSource" class="type-switch">
                <el-radio-button v-for="t in SOURCE_TYPES" :key="t.value" :value="t.value">{{ t.label }}</el-radio-button>
              </el-radio-group>
              <p class="form-tip">
                {{ editingSource ? '来源类型创建后不可修改' : SOURCE_TYPES.find((t) => t.value === sourceForm.sourceType)?.hint }}
              </p>
            </el-form-item>
            <el-form-item label="来源名称" required>
              <el-input v-model="sourceForm.name" placeholder="例如：订单中心" maxlength="40" />
            </el-form-item>
          </div>

          <!-- 组二：连接与凭证 -->
          <div class="form-block">
            <template v-if="sourceForm.sourceType === 'YAPI'">
              <el-form-item label="YApi 地址" required>
                <el-input v-model="sourceForm.baseUrl" placeholder="https://yapi.example.com" class="mono-input" />
              </el-form-item>
              <el-form-item :label="editingSource ? '项目 token（留空表示不修改）' : '项目 token'" :required="!editingSource">
                <el-input v-model="sourceForm.credential" :placeholder="editingSource ? '留空保持原 token' : 'YApi 项目设置页的 token'" class="mono-input" show-password />
                <p class="form-tip">保存前会自动调用 YApi 校验 token，并以 AES 加密存储</p>
              </el-form-item>
            </template>

            <template v-else>
              <el-form-item label="OpenAPI 文档地址" required>
                <el-input v-model="sourceForm.specUrl" placeholder="https://api.example.com/v3/api-docs" class="mono-input" />
                <p class="form-tip">支持 Swagger 2.0 / OpenAPI 3.x 的 JSON 或 YAML，例如 Knife4j、springdoc、Apifox 导出的地址</p>
              </el-form-item>
              <el-form-item label="目标服务地址（选填）">
                <el-input v-model="sourceForm.baseUrl" placeholder="https://api.example.com" class="mono-input" />
                <p class="form-tip">仅用于记录接口归属服务，导入后的调用地址由 MCP 服务自身的代理根域名决定</p>
              </el-form-item>
              <el-form-item label="鉴权头名称（选填）">
                <el-input v-model="sourceForm.authHeader" placeholder="Authorization，留空则不加鉴权头" class="mono-input" />
              </el-form-item>
              <el-form-item :label="editingSource ? '鉴权值（留空表示不修改）' : '鉴权值（选填）'">
                <el-input v-model="sourceForm.credential" placeholder="Bearer xxx 或 API Key" class="mono-input" show-password />
                <p class="form-tip">文档需要鉴权时填写，将以 AES 加密存储</p>
              </el-form-item>
            </template>
          </div>
        </el-form>

        <template #footer>
          <div class="dlg-foot">
            <el-button :icon="Link" :loading="testingSource" @click="testSource">测试连接</el-button>
            <div class="dlg-foot__main">
              <el-button @click="sourceDialogVisible = false">取消</el-button>
              <el-button type="primary" :loading="savingSource" @click="saveSource">{{ editingSource ? '保存修改' : '添加来源' }}</el-button>
            </div>
          </div>
        </template>
      </el-dialog>
    </div>

    <!-- ② 分组树 + 接口勾选 -->
    <div v-show="step === 2" class="two-col" v-loading="treeLoading">
      <div class="card cat-tree">
        <div class="ch">
          <h2>分组</h2>
        </div>
        <div class="tree-list">
          <div class="tree-item" :class="{ on: selectedCatId === null }" @click="chooseCat(null as never)">
            全部接口<span class="n">{{ interfaces.length }}</span>
          </div>
          <div
            v-for="item in flatCats"
            :key="item.cat.id"
            class="tree-item"
            :class="{ on: selectedCatId === item.cat.id, child: item.depth > 0 }"
            :style="{ paddingLeft: `${10 + item.depth * 14}px` }"
            @click="chooseCat(item.cat.id)"
          >
            {{ item.cat.name }}<span class="n">{{ item.cat.count ?? 0 }}</span>
          </div>
        </div>
      </div>

      <div class="card iface-panel">
        <div class="ch">
          <h2>接口列表</h2>
          <el-checkbox
            :model-value="allVisibleSelected"
            :indeterminate="someVisibleSelected"
            @update:model-value="(v: boolean | string | number) => toggleAllVisible(!!v)"
          >
            全选当前列表
          </el-checkbox>
          <input v-model="pathFilter" class="inp" placeholder="过滤路径 /order" style="width: 200px" />
          <div class="r">
            <span>已选 {{ selectedInterfaceIds.length }} 个</span>
          </div>
        </div>
        <div class="tblwrap" style="max-height: 480px; overflow-y: auto">
          <table>
            <thead>
              <tr>
                <th style="width: 40px"></th>
                <th style="width: 80px">方法</th>
                <th>路径</th>
                <th>标题</th>
                <th style="width: 190px">建议工具名</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in visibleInterfaces" :key="row.id">
                <td>
                  <el-checkbox
                    :model-value="selectedSet.has(row.id)"
                    @update:model-value="(v: boolean | string | number) => toggleOne(row.id, !!v)"
                  />
                </td>
                <td><span class="mono">{{ row.method }}</span></td>
                <td><span class="mono">{{ row.path }}</span></td>
                <td class="dim">{{ row.title }}</td>
                <td><span class="mono dim">{{ row.suggestedToolName || '--' }}</span></td>
              </tr>
              <tr v-if="!visibleInterfaces.length">
                <td colspan="5">
                  <div class="empty">当前筛选下没有接口</div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- ③ 草稿预览 -->
    <div v-show="step === 3" class="card">
      <div class="ch">
        <h2>草稿预览</h2>
        <span class="hint">点击任意行展开描述；工具名与描述都可在行内修改</span>
        <div class="r">
          <button
            v-if="canAiAny"
            class="btn"
            type="button"
            :disabled="aiBusy"
            :title="`一次补齐工具名、工具描述与参数说明；已手工命名的 ${manualNames.length} 行会跳过`"
            @click="aiFillAll"
          >
            {{ aiBusy ? `AI 补全中：${aiProgress || '处理中…'}` : 'AI 一键补全' }}
          </button>
          <span>{{ draftTools.length }} 个工具</span>
          <span v-if="incompleteCount">· {{ incompleteCount }} 条描述待完善</span>
        </div>
      </div>
      <div v-if="unmappedCount" class="alert" style="margin: 0 0 10px">
        <span class="d"></span>
        <b>{{ unmappedCount }} 个接口存在未映射字段</b>
        <em>已原样保留在草稿中，请人工确认</em>
      </div>
      <div v-if="draftWarnings.length" class="alert" style="margin: 0 0 10px">
        <span class="d"></span>
        <b>草稿级警告</b>
        <em>{{ draftWarnings.join('；') }}</em>
      </div>
      <div class="tblwrap">
        <table class="draft-table">
          <thead>
            <tr>
              <th style="width: 30%">工具名（可修改）</th>
              <th style="width: 64px">方法</th>
              <th>路径</th>
              <th style="width: 108px">描述</th>
              <th style="width: 170px">未映射字段</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="(row, idx) in draftTools" :key="idx">
              <tr
                class="draft-row"
                :class="{ 'is-open': expandedDesc.includes(idx) }"
                @click="onDraftRowClick(idx, $event)"
              >
                <td>
                  <div class="name-cell">
                    <div class="name-line">
                      <input
                        v-model="row.name"
                        class="inp"
                        style="height: 26px; font-size: var(--fs-xs)"
                        :placeholder="suggestName(row)"
                        :title="aiNaming[idx] ? `AI 命名理由：${aiNaming[idx]}` : undefined"
                        @input="markManual(idx)"
                      />
                      <button
                        v-if="aiTouched.includes(idx)"
                        class="chip ghost name-undo"
                        type="button"
                        title="还原为机械名（方法_路径）"
                        @click="restoreName(idx)"
                      >还原</button>
                    </div>
                  </div>
                </td>
                <td><span class="mono">{{ row.sourceMethod ?? '--' }}</span></td>
                <td class="path-cell" :title="row.sourcePath ?? ''">
                  <span class="mono">{{ row.sourcePath ?? '--' }}</span>
                </td>
                <td>
                  <button class="lnk" type="button" @click="toggleDesc(idx)">
                    <span class="dot" :class="isDescriptionComplete(row.descriptionParts) ? 'ok' : 'warn'"></span>
                    {{ isDescriptionComplete(row.descriptionParts) ? '已完整' : '待完善' }}
                    <span class="dim lnk-act">{{ expandedDesc.includes(idx) ? '收起' : '编辑' }}</span>
                  </button>
                </td>
                <td class="map-cell">
                  <template v-if="row._unmapped && Object.keys(row._unmapped).length">
                    <span v-for="k in Object.keys(row._unmapped)" :key="k" class="map-tag">{{ k }}</span>
                  </template>
                  <span v-else class="dim">全部已映射</span>
                </td>
              </tr>
              <tr v-if="expandedDesc.includes(idx)" class="desc-edit-row">
                <td colspan="5">
                  <div class="desc-head">
                    <b>工具描述</b>
                    <span class="dim">做什么 / 何时用 / 返回什么，留空则只下发标题</span>
                  </div>
                  <ToolDescriptionFields v-model="row.descriptionParts" compact />
                  <div v-if="paramsOf(row).length" class="ai-params">
                    <div class="ai-params-hd">
                      <b>参数描述</b>
                      <span class="dim">共 {{ paramsOf(row).length }} 个参数</span>
                    </div>
                    <div class="ai-params-list">
                      <div v-for="p in paramsOf(row)" :key="p.name" class="ai-param-row">
                        <span class="mono ai-param-name" :title="p.name">{{ p.name }}</span>
                        <span class="dim ai-param-type">{{ p.type }}{{ p.required ? ' · 必填' : '' }}</span>
                        <input
                          class="inp ai-param-inp"
                          :value="p.description"
                          placeholder="填写参数说明，留空则只下发参数名与类型"
                          @input="setParamDesc(idx, p.name, ($event.target as HTMLInputElement).value)"
                        />
                      </div>
                      <div class="dim ai-params-tip">
                        描述可直接手写；AI 只填空的，你写好的内容不会被覆盖
                      </div>
                    </div>
                  </div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </div>

    <!-- ④ 目标服务 + 冲突策略 -->
    <div v-show="step === 4" class="publish-grid">
      <div class="card">
        <div class="ch">
          <h2>发布设置</h2>
          <span class="hint">草稿写入目标服务的工具清单</span>
        </div>
        <div class="fields">
          <div class="field">
            <label>目标 MCP 服务 <i class="req">*</i></label>
            <el-select v-model="targetService" placeholder="选择目标服务" style="width: 100%">
              <el-option v-for="s in services" :key="s.name" :label="`${s.name}（${s.toolCount} 个工具）`" :value="s.name" />
            </el-select>
            <p class="tip">发布后工具立即出现在该服务的工具清单中</p>
          </div>
          <div class="field">
            <label>冲突策略</label>
            <div class="radio-row">
              <label><input v-model="conflictStrategy" type="radio" value="skip" /> 跳过同名工具</label>
              <label><input v-model="conflictStrategy" type="radio" value="overwrite" /> 覆盖同名工具</label>
            </div>
            <p class="tip">未勾选覆盖时，同名工具将被跳过并列入结果报告</p>
          </div>
          <div v-if="canAiDup" class="field dup-panel">
            <div class="dup-head">
              <div class="dup-text">
                <label>语义查重</label>
                <p class="tip dup-hint">
                  把草稿与目标服务已有工具放在一起看语义，找出「同一件事的两种封装」
                  （如 <span class="mono">queryOrder</span> 与 <span class="mono">getOrderDetail</span>）。
                  只比对名称与描述，看不到参数与请求体，理由仅供参考。
                  只列疑似重复的配对，由你决定保留哪个，不改名、不合并、不删除。
                </p>
              </div>
              <div class="dup-act">
                <button
                  class="btn dup-btn"
                  type="button"
                  :disabled="!targetService || dupBusy"
                  :title="targetService ? '与目标服务已有工具比对，找出同一件事的两种封装' : '先选择目标服务再查重'"
                  @click="checkDuplicates"
                >
                  {{ dupBusy ? '查重中…' : 'AI 语义查重' }}
                </button>
                <span v-if="dupSummary" class="dup-summary">{{ dupSummary }}</span>
              </div>
            </div>
            <div v-if="dupPairs.length" class="dup-list">
              <div v-for="(p, i) in dupPairs" :key="i" class="dup-row">
                <span class="ai-tag">{{ p.scope === 'draft' ? '草稿内' : '与已有' }}</span>
                <span class="mono">{{ p.draftName }}</span>
                <span class="dim">↔</span>
                <span class="mono">{{ p.existingName }}</span>
                <span class="dup-reason" :title="p.reason">{{ p.reason }}</span>
              </div>
              <div class="dup-actions">
                <button class="btn ghost dup-dismiss" type="button" @click="dismissDuplicates">确认不重复</button>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div class="card side">
        <div class="ch pad"><h2>发布预览</h2></div>
        <div class="side-body">
          <div class="kv"><span>将写入工具</span><b>{{ draftTools.length }} 个</b></div>
          <div class="kv"><span>目标服务</span><b class="mono">{{ targetService || '未选择' }}</b></div>
          <div class="kv"><span>服务现有工具</span><b>{{ targetServiceToolCount }} 个</b></div>
          <div class="kv">
            <span>冲突策略</span>
            <b>{{ conflictStrategy === 'overwrite' ? '覆盖同名工具' : '跳过同名工具' }}</b>
          </div>
          <p v-if="incompleteCount" class="side-note warn">
            {{ incompleteCount }} 条工具描述待完善，可返回上一步补全后再发布
          </p>
          <p class="side-note">发布后工具立即出现在该服务的工具清单中，无需再发布服务版本。</p>
        </div>
      </div>
    </div>

    <!-- 结果报告：单栏。左右并排时内容多的一侧会把另一侧顶出空白，这里只留一列 -->
    <div v-show="step === 5" class="card">
      <div class="ch">
        <h2>导入结果</h2>
        <span class="hint">按工具名逐条核对</span>
        <div class="r">
          <button class="lnk" type="button" @click="router.push('/tool')">去工具列表核对 →</button>
        </div>
      </div>
      <div class="res-banner" :class="resultTone">
        <span class="rd"></span>
        <div>
          <b>{{ resultTitle }}</b>
          <em v-if="resultSub">{{ resultSub }}</em>
        </div>
      </div>
      <div class="report">
        <div class="rep ok">
          <b>{{ result?.success?.length ?? 0 }}</b><span>成功</span>
        </div>
        <div class="rep warn">
          <b>{{ result?.overridden?.length ?? 0 }}</b><span>覆盖</span>
        </div>
        <div class="rep">
          <b>{{ result?.skipped?.length ?? 0 }}</b><span>跳过</span>
        </div>
        <div class="rep bad">
          <b>{{ result?.failed?.length ?? 0 }}</b><span>失败</span>
        </div>
      </div>
      <div v-if="failedCount" class="tblwrap" style="margin-top: 12px">
        <table>
          <thead>
            <tr>
              <th style="width: 240px">工具名</th>
              <th>失败原因</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in (result?.failed ?? []).map(parseFailed)" :key="row.name">
              <td><span class="mono">{{ row.name }}</span></td>
              <td class="dim wrap">{{ row.reason }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-if="skippedCount" class="tblwrap" style="margin-top: 10px">
        <table>
          <thead>
            <tr>
              <th>跳过项</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="s in result?.skipped ?? []" :key="s">
              <td><span class="mono">{{ s }}</span></td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-if="!failedCount && !skippedCount" class="res-clear">全部工具已按预期写入，无需处理。</div>
      <div class="res-legend">
        <span><b>成功</b>新写入目标服务</span>
        <span><b>覆盖</b>替换同名工具</span>
        <span><b>跳过</b>同名已存在，未写入</span>
        <span><b>失败</b>校验未通过，未写入</span>
      </div>
    </div>

    <div class="card">
      <div class="ok-line" style="border-top: 0">
        <span>第 {{ Math.min(step, 4) }} / 4 步</span>
        <button v-if="step > 1 && step < 5" class="btn" type="button" @click="step -= 1">上一步</button>
        <button v-if="step === 2" class="btn pri" type="button" :disabled="submitting" @click="generateDraft">
          {{ submitting ? '生成中…' : '生成草稿' }}
        </button>
        <button v-if="step === 3" class="btn pri" type="button" :disabled="submitting" @click="goStep4">
          下一步
        </button>
        <button v-if="step === 4" class="btn pri" type="button" :disabled="submitting" @click="publishDraft">
          {{ submitting ? '发布中…' : '发布到服务' }}
        </button>
        <button v-if="step === 5" class="btn" type="button" @click="reset">再导入一批</button>
        <button
          v-if="step === 5"
          class="btn pri"
          type="button"
          @click="router.push(`/service/${encodeURIComponent(targetService)}`)"
        >
          查看服务
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 描述列：完整度圆点 + 展开编辑入口 */
.lnk {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0;
  border: none;
  background: none;
  color: var(--c-text);
  font-size: var(--fs-xs);
  cursor: pointer;
}
.lnk:hover .dim {
  color: var(--c-accent, #409eff);
}
.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
}
.dot.ok {
  background: var(--c-ok, #52c41a);
}
.dot.warn {
  background: var(--c-warn, #faad14);
}
/* 整行可点击展开描述：指针 + 悬停/展开态底色，不用专门去点「编辑」 */
.draft-row {
  cursor: pointer;
}
.draft-row:hover > td {
  background: color-mix(in oklab, var(--c-accent, #409eff) 5%, transparent);
}
.draft-row.is-open > td {
  background: color-mix(in oklab, var(--c-accent, #409eff) 8%, transparent);
}
.desc-edit-row > td {
  padding: 12px 16px 16px;
  background: var(--c-bg-subtle, rgba(255, 255, 255, 0.03));
  /* 全局 td 是 nowrap：展开区里的长描述/预览会把表格撑宽、逼出横向滚动条 */
  white-space: normal;
  overflow-wrap: anywhere;
}
/* 行内 AI 操作统一成 chip：定高、等字号、悬停有反馈，避免文字按钮挤在一起看不清 */
.chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 22px;
  padding: 0 8px;
  border: 1px solid var(--c-line);
  border-radius: var(--radius-control, 6px);
  background: transparent;
  color: var(--c-dim);
  font-family: inherit;
  font-size: var(--fs-2xs, 11px);
  line-height: 1;
  white-space: nowrap;
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease, background 0.15s ease;
}
.chip:hover:not(:disabled) {
  border-color: color-mix(in oklab, var(--accent) 45%, var(--c-line));
  color: var(--accent-text);
  background: color-mix(in oklab, var(--accent) 8%, transparent);
}
.chip:active:not(:disabled) {
  transform: translateY(0.5px);
}
.chip:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
/* 次要操作：默认无边框，悬停才描边 */
.chip.ghost {
  border-color: transparent;
}
.chip.ghost:hover:not(:disabled) {
  border-color: var(--c-line);
}
/* 主操作：底色强调，用于「全部应用」这类一次性动作 */
.chip.pri {
  border-color: transparent;
  background: color-mix(in oklab, var(--accent) 12%, transparent);
  color: var(--accent-text);
}
.chip.pri:hover:not(:disabled) {
  background: color-mix(in oklab, var(--accent) 20%, transparent);
}
/* 草稿表：列宽固定，路径列吃掉剩余宽度并省略，长路径不再把表格撑出横向滚动 */
.draft-table {
  table-layout: fixed;
}
.path-cell {
  overflow: hidden;
  text-overflow: ellipsis;
}
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
/* 输入框与「还原」同一行：三者竖着堆会把行高撑到 70px，名字反而像附属信息 */
.name-line {
  display: flex;
  align-items: center;
  gap: 6px;
}
.name-line .inp {
  flex: 1;
  min-width: 0;
}
.name-undo {
  flex: none;
}
/* 未映射字段用标签竖排换行，逗号串在窄列里会被截断成半截 */
.map-cell {
  white-space: normal;
}
.map-tag {
  display: inline-block;
  margin: 0 4px 2px 0;
  padding: 0 5px;
  border-radius: 3px;
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  line-height: 16px;
  color: var(--warning-text);
  background: color-mix(in oklab, var(--warning-text) 12%, transparent);
}
.lnk-act {
  margin-left: 2px;
}

.ai-tag {
  flex: none;
  margin-top: 1px;
  padding: 0 5px;
  border-radius: 3px;
  background: color-mix(in oklab, var(--accent) 12%, transparent);
  color: var(--accent-text);
  font-size: 10px;
  line-height: 15px;
}
/* 描述编辑区标题栏：与下方字段对齐，AI 入口固定在右侧 */
.desc-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  padding-bottom: 8px;
  border-bottom: 1px dashed var(--c-line);
}
.desc-head b {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--c-text);
}
.desc-head .dim {
  font-size: var(--fs-2xs, 11px);
}
.desc-head .sp {
  flex: 1;
}
/* 参数描述：描述本身就是可编辑输入框，人与 AI 共用同一个 schema 字段 */
.ai-params {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--c-line);
}
.ai-params-hd {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}
.ai-params-hd b {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--c-text);
}
.ai-params-hd .dim {
  font-size: var(--fs-2xs, 11px);
}
.ai-params-hd .sp {
  flex: 1;
}
.ai-params-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.ai-params-tip {
  font-size: var(--fs-2xs, 11px);
  margin-top: 2px;
}
.ai-param-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-xs);
}
.ai-param-name {
  flex: none;
  width: 112px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--c-text);
}
.ai-param-type {
  flex: none;
  width: 76px;
  font-size: var(--fs-2xs, 11px);
}
.ai-param-inp {
  flex: 1;
  width: auto;
  min-width: 0;
  height: 26px;
  font-size: var(--fs-xs);
}
/* 第 4/5 步：主内容 + 右侧衍生信息（预览 / 说明），避免整卡被窄栏压出大片空白 */
.publish-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 12px;
  align-items: stretch;
}
.side-body {
  padding: 6px 15px 14px;
}
.kv {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  padding: 7px 0;
  border-bottom: 1px dashed var(--c-soft);
  font-size: var(--fs-xs);
  color: var(--c-dim);
}
.kv b {
  color: var(--c-text);
  font-weight: 600;
  text-align: right;
  word-break: break-all;
}
.side-note {
  margin: 10px 0 0;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--c-dim);
}
.side-note.warn {
  color: var(--warning-text);
}

/* 结果横幅：步骤切换本身无视觉反馈，用它把「发生了什么」钉在页面上 */
.res-banner {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  margin: 10px 15px 12px;
  padding: 9px 12px;
  border: 1px solid var(--c-line);
  border-radius: 6px;
  font-size: var(--fs-xs);
}
.res-banner .rd {
  width: 7px;
  height: 7px;
  flex: none;
  margin-top: 5px;
  border-radius: 50%;
}
.res-banner b {
  display: block;
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--c-text);
}
.res-banner em {
  display: block;
  margin-top: 2px;
  font-style: normal;
  color: var(--c-dim);
}
.res-banner.ok {
  border-color: color-mix(in oklab, var(--c-ok, #52c41a) 40%, var(--c-line));
  background: color-mix(in oklab, var(--c-ok, #52c41a) 10%, transparent);
}
.res-banner.ok .rd {
  background: var(--c-ok, #52c41a);
}
.res-banner.warn {
  border-color: color-mix(in oklab, var(--c-warn, #faad14) 40%, var(--c-line));
  background: color-mix(in oklab, var(--c-warn, #faad14) 10%, transparent);
}
.res-banner.warn .rd {
  background: var(--c-warn, #faad14);
}
.res-banner.bad {
  border-color: color-mix(in oklab, var(--danger-text) 40%, var(--c-line));
  background: var(--danger-subtle);
}
.res-banner.bad .rd {
  background: var(--danger-text);
}
@media (max-width: 1080px) {
  .publish-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
.steps {
  max-width: none;
}
/* 来源表操作列：删除是危险动作，用文字色区分 */
.btn.danger {
  color: var(--danger-text);
}
/* 来源列两行：图标做整行的锚点，名称与地址在它右侧成一列，两者的左边缘才对得齐 */
.src-cell {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  min-width: 0;
}
.src-main {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}
.proj-name {
  font-weight: 500;
  line-height: 1.4;
}
.proj-icon {
  margin-top: 3px;
  color: var(--c-dim);
}
.src-addr {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.4;
  color: var(--c-dim);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.two-col {
  display: grid;
  grid-template-columns: 232px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}
.cat-tree {
  padding-bottom: 8px;
}
.tree-list {
  padding: 4px 6px 0;
  max-height: 520px;
  overflow-y: auto;
}
.tree-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 5px;
  font-size: var(--fs-sm);
  color: var(--c-muted);
  cursor: pointer;
}
.tree-item:hover {
  background: var(--c-hover);
  color: var(--c-text);
}
.tree-item.on {
  background: var(--c-selected);
  color: var(--accent);
  font-weight: 500;
}
.tree-item.child {
  color: var(--c-dim);
  font-size: var(--fs-xs);
}
.tree-item .n {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--c-dim);
}
.iface-panel {
  padding-bottom: 0;
}
.warn-text {
  color: var(--warning-text);
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--text-sm);
}
/* 结果页单栏铺满，统计块与标题左对齐，不贴卡片边框 */
.report {
  display: flex;
  gap: 10px;
  padding: 0 15px;
}
.res-clear {
  padding: 18px 15px 4px;
  font-size: var(--fs-xs);
  color: var(--c-dim);
}
/* 四个数字的含义放在页脚图例里，省掉右侧说明卡 */
.res-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 18px;
  padding: 14px 15px 16px;
  font-size: var(--fs-2xs, 11px);
  color: var(--c-dim);
}
.res-legend b {
  margin-right: 4px;
  font-weight: 600;
  color: var(--c-muted);
}
.rep {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  background: var(--c-soft);
  border: 1px solid var(--c-line);
  border-radius: 6px;
}
.rep b {
  font-family: var(--font-mono);
  font-size: 18px;
  font-weight: 500;
  line-height: 1.2;
  color: var(--c-text);
}
.rep span {
  font-size: var(--fs-xs);
  color: var(--c-dim);
}
.rep.ok b {
  color: var(--success-text);
}
.rep.warn b {
  color: var(--warning-text);
}
.rep.bad b {
  color: var(--danger-text);
}
/* 两个字段并排铺满左栏：单列 380px 会让卡片内右侧空出一大块 */
.fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-top: 12px;
  padding: 0 15px 16px;
}
.field .req {
  color: var(--danger-text);
  font-style: normal;
}
.field .tip {
  margin: 5px 0 0;
  font-size: var(--fs-xs);
  color: var(--c-dim);
}
/* 单选样式已下沉到 styles/console.scss（.radio-row），这里不再局部覆盖 */

/* 语义查重：整行横条（说明左、动作右），跨两列，避免挤在半列里换行成碎碎的小字 */
.dup-panel {
  grid-column: 1 / -1;
  padding: 12px 14px;
  border: 1px solid var(--c-line);
  border-radius: 7px;
  background: color-mix(in oklab, var(--accent) 3%, transparent);
}
.dup-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
}
.dup-text {
  min-width: 0;
}
.field .tip.dup-hint {
  margin: 4px 0 0;
  max-width: 78ch;
  line-height: 1.7;
}
.dup-act {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
}
/* 和选择框同高：这是个主动作，不该用 22px 的 chip，否则在表单里像辅助文字 */
.dup-btn {
  height: 32px;
  padding: 0 14px;
}
.dup-summary {
  max-width: 30ch;
  font-size: var(--fs-xs);
  line-height: 1.5;
  color: var(--c-dim);
  text-align: right;
}
.dup-dismiss {
  height: 26px;
  padding: 0 10px;
  font-size: var(--fs-xs);
}
/* 窄屏放不下并排：说明在上、按钮在下，仍保持左对齐 */
@media (max-width: 720px) {
  .dup-head {
    flex-direction: column;
    gap: 10px;
  }
  .dup-act {
    align-items: flex-start;
    width: 100%;
  }
  .dup-summary {
    max-width: none;
    text-align: left;
  }
}
.dup-list {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--c-line);
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.dup-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: var(--fs-xs);
  line-height: 1.5;
}
.dup-row .dim {
  color: var(--c-dim);
}
/* 依据单独占一行：成对的名字宽度不定，挤在一行会被截断 */
.dup-reason {
  flex: 1 1 100%;
  color: var(--c-dim);
  font-size: var(--fs-xs);
}
.dup-actions {
  display: flex;
  justify-content: flex-end;
}

/* ===== 接口来源弹窗：标题区 / 表单分组 / 底部主次 =====
 * 弹窗外壳（header/body/footer 的内边距与分隔线）在 styles/element.scss，
 * 那里才能命中 teleport 到 body 的 .el-dialog 内部结构。 */
.dlg-head__title {
  margin: 0;
  font-size: var(--text-md);
  font-weight: 600;
  line-height: 1.4;
  color: var(--text-primary);
}
.dlg-head__sub {
  margin: 3px 0 0;
  font-size: var(--text-xs);
  line-height: 1.5;
  color: var(--text-tertiary);
}

/* 两组字段之间用发丝线断开：类型/名称是一组，地址/凭证是另一组。
 * 没有这条线时四个字段等距堆叠，读起来是一张 4 行的长表。 */
.form-block + .form-block {
  margin-top: var(--space-5);
  padding-top: var(--space-5);
  border-top: 1px solid var(--border-default);
}
.source-form :deep(.el-form-item) {
  margin-bottom: var(--space-5);
}
.source-form :deep(.el-form-item:last-child) {
  margin-bottom: 0;
}
.source-form :deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: var(--text-sm);
  font-weight: 500;
  line-height: 1.5;
  color: var(--text-secondary);
}
/* 顶部标签布局下 label 与控件更该贴紧，默认 8px 再加行高会浮开 */
.source-form :deep(.el-form-item__content) {
  line-height: 1.5;
}
/* 说明文字紧跟控件，但 4px 会黏在边框上 */
.source-form .form-tip {
  margin-top: 6px;
}

/* 分段选择器铺满整行：两个选项各占一半，右侧不留空白 */
.type-switch {
  display: flex;
  width: 100%;
}
.type-switch :deep(.el-radio-button) {
  flex: 1;
}
.type-switch :deep(.el-radio-button__inner) {
  width: 100%;
  height: 34px;
  padding: 0 var(--space-4);
  line-height: 32px;
  font-size: var(--text-sm);
}
.type-switch :deep(.el-radio-button:first-child .el-radio-button__inner) {
  border-radius: var(--radius-control) 0 0 var(--radius-control);
}
.type-switch :deep(.el-radio-button:last-child .el-radio-button__inner) {
  border-radius: 0 var(--radius-control) var(--radius-control) 0;
}

/* 底部：测试连接是辅助动作，靠左单独站；确认类按钮成组靠右 */
.dlg-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.dlg-foot__main {
  display: flex;
  align-items: center;
}
</style>
