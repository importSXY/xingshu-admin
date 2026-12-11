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
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { WarningFilled, Folder, Link } from '@/components/icons'
import ToolDescriptionFields from '@/components/ToolDescriptionFields.vue'
import { apiDocApi } from '@/api/apidoc'
import { serviceApi } from '@/api/service'
import { confirmByName } from '@/composables/operation'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime, relativeTime } from '@/utils/format'
import { isDescriptionComplete } from '@/utils/tool-description'
import type {
  ApiDocSourcePayload,
  ApiDocSourceType,
  DraftTool,
  ImportDraft,
  ImportPublishResult,
  ServiceListItem,
  ApiDocCat,
  ApiDocInterface,
  ApiDocSourceConfig
} from '@/types'

const router = useRouter()
const auth = useAuthStore()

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

/* ---- 步骤 4 ---- */
const targetService = ref('')
const conflictStrategy = ref<'skip' | 'overwrite'>('skip')
const result = ref<ImportPublishResult | null>(null)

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
        <span class="hint">工具名与描述可在行内修改；描述留空则只用接口标题</span>
        <div class="r">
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
        <table>
          <thead>
            <tr>
              <th style="width: 240px">工具名（可修改）</th>
              <th style="width: 80px">方法</th>
              <th>路径</th>
              <th style="width: 140px">描述</th>
              <th style="width: 200px">未映射字段</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="(row, idx) in draftTools" :key="idx">
              <tr>
                <td>
                  <input v-model="row.name" class="inp" style="height: 26px; font-size: var(--fs-xs)" :placeholder="suggestName(row)" />
                </td>
                <td><span class="mono">{{ row.sourceMethod ?? '--' }}</span></td>
                <td><span class="mono">{{ row.sourcePath ?? '--' }}</span></td>
                <td>
                  <button class="lnk" type="button" @click="toggleDesc(idx)">
                    <span class="dot" :class="isDescriptionComplete(row.descriptionParts) ? 'ok' : 'warn'"></span>
                    {{ isDescriptionComplete(row.descriptionParts) ? '已完整' : '待完善' }}
                    <span class="dim">{{ expandedDesc.includes(idx) ? '收起' : '编辑' }}</span>
                  </button>
                </td>
                <td>
                  <span v-if="row._unmapped && Object.keys(row._unmapped).length" class="warn-text">
                    <el-icon><WarningFilled /></el-icon>
                    {{ Object.keys(row._unmapped).join('、') }}
                  </span>
                  <span v-else class="dim">全部已映射</span>
                </td>
              </tr>
              <tr v-if="expandedDesc.includes(idx)" class="desc-edit-row">
                <td colspan="5">
                  <ToolDescriptionFields v-model="row.descriptionParts" compact />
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
.desc-edit-row > td {
  padding: 12px 16px 16px;
  background: var(--c-bg-subtle, rgba(255, 255, 255, 0.03));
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
