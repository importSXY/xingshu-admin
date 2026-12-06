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
import { Search, WarningFilled, CircleCheckFilled, Folder, Plus, Edit, Delete, Link } from '@/components/icons'
import { yapiApi } from '@/api/yapi'
import { serviceApi } from '@/api/service'
import { confirmByName } from '@/composables/operation'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime, relativeTime } from '@/utils/format'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import EmptyState from '@/components/EmptyState.vue'
import type {
  ApiDocProjectPayload,
  ApiDocSourceType,
  DraftTool,
  ImportDraft,
  ImportPublishResult,
  ServiceListItem,
  YapiCat,
  YapiInterface,
  YapiProject
} from '@/types'

const router = useRouter()
const auth = useAuthStore()

const step = ref(1)
const submitting = ref(false)

/* ---- 数据源 ---- */
const projects = ref<YapiProject[]>([])
const cats = ref<YapiCat[]>([])
const interfaces = ref<YapiInterface[]>([])
const services = ref<ServiceListItem[]>([])
const treeLoading = ref(false)

/* ---- 步骤 1 ---- */
const selectedProject = ref<number | null>(null)

/* ---- 步骤 2 ---- */
const selectedCatId = ref<number | null>(null)
const pathFilter = ref('')
const selectedInterfaceIds = ref<number[]>([])

/** 分组树扁平化（携带层级深度，用于缩进渲染） */
const flatCats = computed<{ cat: YapiCat; depth: number }[]>(() => {
  const out: { cat: YapiCat; depth: number }[] = []
  const walk = (nodes: YapiCat[] | undefined, depth: number) => {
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
  let found: YapiCat | null = null
  const find = (nodes: YapiCat[] | undefined): boolean => {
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
  const collect = (n: YapiCat) => n.children?.forEach((c) => {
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

/* ---- 步骤 4 ---- */
const targetService = ref('')
const conflictStrategy = ref<'skip' | 'overwrite'>('skip')
const result = ref<ImportPublishResult | null>(null)

const unmappedCount = computed(() => draftTools.value.filter((t) => t._unmapped && Object.keys(t._unmapped).length).length)

async function loadProjects() {
  try {
    projects.value = await yapiApi.projects()
  } catch {
    /* 拦截器已提示 */
  }
}

onMounted(async () => {
  loadProjects()
  try {
    const svc = await serviceApi.list({ pageNo: 1, pageSize: 500 })
    services.value = svc?.list ?? []
  } catch {
    /* 忽略 */
  }
})

/* ---- 步骤 1 内嵌的项目管理（原「系统管理 → YApi 项目」页迁移；添加放开到研发，改/删限管理员或创建人，后端服务层同口径校验） ---- */

/** 管理员可维护全部项目；研发仅可改删自己创建的（createdBy 为创建人邮箱） */
function canManageProject(row: YapiProject): boolean {
  if (auth.hasRole('admin')) return true
  const me = auth.user?.email?.toLowerCase()
  return !!me && !!row.createdBy && row.createdBy.toLowerCase() === me
}
const projectDialogVisible = ref(false)
const editingProject = ref<YapiProject | null>(null)
const projectForm = ref({
  name: '',
  sourceType: 'YAPI' as ApiDocSourceType,
  baseUrl: '',
  specUrl: '',
  authHeader: '',
  credential: ''
})
const savingProject = ref(false)
const testingProject = ref(false)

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
function sourceAddress(row: YapiProject): string {
  return row.sourceType === 'OPENAPI' ? row.specUrl || '--' : row.baseUrl || '--'
}

function openProjectDialog(row?: YapiProject) {
  editingProject.value = row ?? null
  projectForm.value = {
    name: row?.name ?? '',
    sourceType: row?.sourceType ?? 'YAPI',
    baseUrl: row?.baseUrl ?? '',
    specUrl: row?.specUrl ?? '',
    authHeader: row?.authHeader ?? '',
    credential: ''
  }
  projectDialogVisible.value = true
}

/** 表单 → 提交体；编辑时凭证留空表示不修改 */
function projectPayload(): ApiDocProjectPayload {
  const f = projectForm.value
  return {
    name: f.name.trim(),
    sourceType: f.sourceType,
    baseUrl: f.baseUrl.trim(),
    specUrl: f.specUrl.trim(),
    authHeader: f.authHeader.trim(),
    ...(f.credential ? { credential: f.credential } : {})
  }
}

async function testProject() {
  if (!projectPayload().name) {
    ElMessage.warning('请先填写来源名称')
    return
  }
  testingProject.value = true
  try {
    const r = await yapiApi.testProject({
      ...projectPayload(),
      ...(editingProject.value ? { id: editingProject.value.id } : {})
    })
    ElMessage.success(`连接成功：${r.source || '已获取文档'}`)
  } catch (e) {
    ElMessage.error(e instanceof Error && e.message ? e.message : '连接失败，请检查地址与凭证')
  } finally {
    testingProject.value = false
  }
}

async function saveProject() {
  if (!projectForm.value.name.trim()) {
    ElMessage.warning('请填写来源名称')
    return
  }
  savingProject.value = true
  try {
    if (editingProject.value) {
      await yapiApi.updateProject(editingProject.value.id, projectPayload())
      ElMessage.success('已保存')
    } else {
      await yapiApi.createProject(projectPayload())
      ElMessage.success('已创建')
    }
    projectDialogVisible.value = false
    loadProjects()
  } finally {
    savingProject.value = false
  }
}

async function removeProject(row: YapiProject) {
  try {
    await confirmByName({
      name: row.name,
      tip: `删除后使用该来源的导入向导将不可用。请输入名称 ${row.name} 确认。`,
      title: '删除接口来源',
      confirmText: '删除来源'
    })
    await yapiApi.removeProject(row.id)
    ElMessage.success('已删除')
    loadProjects()
  } catch {
    /* 取消 */
  }
}

async function loadTree(projectId: number) {
  treeLoading.value = true
  try {
    const [c, list] = await Promise.all([
      yapiApi.cats(projectId),
      yapiApi.interfaces(projectId)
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

async function chooseProject(id: number) {
  selectedProject.value = id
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
  if (!selectedProject.value || !selectedInterfaceIds.value.length) {
    ElMessage.warning('请至少勾选一个接口')
    return
  }
  submitting.value = true
  try {
    // createDraft 返回 {draftId, toolCount, warnings}
    const created = await yapiApi.createDraft({
      projectId: selectedProject.value,
      interfaceIds: selectedInterfaceIds.value
    })
    draftId.value = created.draftId
    draftWarnings.value = created.warnings ?? []
    // 拿全量草稿
    const full: ImportDraft = await yapiApi.draft(created.draftId)
    draftTools.value = full.draft?.tools ?? []
    if (full.draft?.warnings?.length) draftWarnings.value = full.draft.warnings
    step.value = 3
  } finally {
    submitting.value = false
  }
}

function suggestName(t: DraftTool) {
  return t.name || `${(t.yapiMethod ?? 'get').toLowerCase()}_${(t.yapiPath ?? '').replace(/[^a-zA-Z0-9]+/g, '_')}`
}

async function publishDraft() {
  if (!draftId.value || !targetService.value) {
    ElMessage.warning('请选择目标 MCP 服务')
    return
  }
  submitting.value = true
  try {
    // updateDraft body 为草稿内容本体 {tools, warnings}
    await yapiApi.updateDraft(draftId.value, { tools: draftTools.value, warnings: draftWarnings.value })
    const r = await yapiApi.publishDraft(draftId.value, {
      targetMcpService: targetService.value,
      overrideConflicts: conflictStrategy.value === 'overwrite',
      selectedToolNames: conflictStrategy.value === 'overwrite' ? draftTools.value.map((t) => t.name) : undefined
    })
    result.value = r
    step.value = 5
  } finally {
    submitting.value = false
  }
}

function reset() {
  step.value = 1
  selectedProject.value = null
  selectedInterfaceIds.value = []
  draftTools.value = []
  draftWarnings.value = []
  result.value = null
}

/** failed 元素为 "工具名: 原因" 字符串，拆分展示 */
function parseFailed(s: string): { name: string; reason: string } {
  const idx = s.indexOf(':')
  if (idx > 0) return { name: s.slice(0, idx), reason: s.slice(idx + 1).trim() }
  return { name: s, reason: '' }
}
</script>

<template>
  <div class="page">
    <PageHeader title="接口导入" desc="从 YApi、Swagger / OpenAPI 等来源批量生成 MCP 工具草稿，确认后发布到目标服务">
      <template #actions>
        <el-button v-if="step === 1" v-perm="'developer'" type="primary" :icon="Plus" @click="openProjectDialog()">添加来源</el-button>
      </template>
    </PageHeader>

    <el-steps :active="Math.min(step, 4) - 1" align-center finish-status="success" class="steps">
      <el-step title="选择来源" />
      <el-step title="勾选接口" />
      <el-step title="草稿预览" />
      <el-step title="发布" />
    </el-steps>

    <!-- ① 选择项目（内嵌项目管理：可选已有项目，也可就地添加/编辑/删除） -->
    <div v-show="step === 1" class="step-body centered">
      <div class="pick-toolbar">
        <span class="pick-hint">点击来源行，开始导入该来源下的接口</span>
      </div>
      <!-- 列宽合计必须 ≤ 内容区宽度，否则 Element 会把最右的操作列挤出可视区（按钮被裁切）。
           地址不再单独占一列：30+ 字符的 URL 和名称抢同一行，谁都不够用，
           改成名称下方一行小字，一行读一个来源，也顺带把 6 列压到 5 列。 -->
      <el-table :data="projects" @row-click="(row: YapiProject) => chooseProject(row.id)" class="clickable">
        <el-table-column label="来源" min-width="380">
          <template #default="{ row }">
            <div class="src-cell">
              <el-icon class="proj-icon"><Folder /></el-icon>
              <div class="src-main">
                <span class="proj-name">{{ row.name }}</span>
                <span class="src-addr mono" :title="sourceAddress(row)">{{ sourceAddress(row) }}</span>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="150">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ sourceLabel(row.sourceType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="凭证" width="96">
          <template #default="{ row }">
            <span class="text-tertiary" style="font-size: var(--text-sm)">{{ row.tokenMask || '未配置' }}</span>
          </template>
        </el-table-column>
        <!-- 这里只留相对时间（5 小时前），完整时刻放 title：两段拼起来 180px 也放不下，会折行 -->
        <el-table-column label="创建时间" width="120">
          <template #default="{ row }">
            <span class="text-tertiary" style="font-size: var(--text-sm)" :title="formatDateTime(row.createdAt)">
              {{ relativeTime(row.createdAt) }}
            </span>
          </template>
        </el-table-column>
        <!-- 行点击即选择，操作列只留来源维护 -->
        <el-table-column label="操作" width="90" class-name="op-col">
          <template #default="{ row }">
            <el-button v-if="canManageProject(row)" text size="small" class="op-btn" :icon="Edit" title="编辑" aria-label="编辑" @click.stop="openProjectDialog(row)" />
            <el-button v-if="canManageProject(row)" text size="small" class="op-btn op-btn--danger" :icon="Delete" title="删除" aria-label="删除" @click.stop="removeProject(row)" />
          </template>
        </el-table-column>
        <template #empty>
          <EmptyState title="还没有接好的接口来源" desc="添加 YApi 或 OpenAPI 文档地址后，即可批量导入接口生成工具。">
            <el-button v-perm="'developer'" type="primary" @click="openProjectDialog()">添加来源</el-button>
          </EmptyState>
        </template>
      </el-table>

      <!-- 来源添加/编辑弹窗 -->
      <el-dialog v-model="projectDialogVisible" class="source-dialog" width="560px" align-center>
        <template #header>
          <div class="dlg-head">
            <p class="dlg-head__title">{{ editingProject ? '编辑接口来源' : '添加接口来源' }}</p>
            <p class="dlg-head__sub">配置后可在导入向导第一步选择该来源抓取接口</p>
          </div>
        </template>

        <el-form label-position="top" class="source-form">
          <!-- 组一：来源身份 -->
          <div class="form-block">
            <el-form-item label="来源类型" required>
              <el-radio-group v-model="projectForm.sourceType" :disabled="!!editingProject" class="type-switch">
                <el-radio-button v-for="t in SOURCE_TYPES" :key="t.value" :value="t.value">{{ t.label }}</el-radio-button>
              </el-radio-group>
              <p class="form-tip">
                {{ editingProject ? '来源类型创建后不可修改' : SOURCE_TYPES.find((t) => t.value === projectForm.sourceType)?.hint }}
              </p>
            </el-form-item>
            <el-form-item label="来源名称" required>
              <el-input v-model="projectForm.name" placeholder="例如：订单中心" maxlength="40" />
            </el-form-item>
          </div>

          <!-- 组二：连接与凭证 -->
          <div class="form-block">
            <template v-if="projectForm.sourceType === 'YAPI'">
              <el-form-item label="YApi 地址" required>
                <el-input v-model="projectForm.baseUrl" placeholder="https://yapi.example.com" class="mono-input" />
              </el-form-item>
              <el-form-item :label="editingProject ? '项目 token（留空表示不修改）' : '项目 token'" :required="!editingProject">
                <el-input v-model="projectForm.credential" :placeholder="editingProject ? '留空保持原 token' : 'YApi 项目设置页的 token'" class="mono-input" show-password />
                <p class="form-tip">保存前会自动调用 YApi 校验 token，并以 AES 加密存储</p>
              </el-form-item>
            </template>

            <template v-else>
              <el-form-item label="OpenAPI 文档地址" required>
                <el-input v-model="projectForm.specUrl" placeholder="https://api.example.com/v3/api-docs" class="mono-input" />
                <p class="form-tip">支持 Swagger 2.0 / OpenAPI 3.x 的 JSON 或 YAML，例如 Knife4j、springdoc、Apifox 导出的地址</p>
              </el-form-item>
              <el-form-item label="目标服务地址（选填）">
                <el-input v-model="projectForm.baseUrl" placeholder="https://api.example.com" class="mono-input" />
                <p class="form-tip">仅用于记录接口归属服务，导入后的调用地址由 MCP 服务自身的代理根域名决定</p>
              </el-form-item>
              <el-form-item label="鉴权头名称（选填）">
                <el-input v-model="projectForm.authHeader" placeholder="Authorization，留空则不加鉴权头" class="mono-input" />
              </el-form-item>
              <el-form-item :label="editingProject ? '鉴权值（留空表示不修改）' : '鉴权值（选填）'">
                <el-input v-model="projectForm.credential" placeholder="Bearer xxx 或 API Key" class="mono-input" show-password />
                <p class="form-tip">文档需要鉴权时填写，将以 AES 加密存储</p>
              </el-form-item>
            </template>
          </div>
        </el-form>

        <template #footer>
          <div class="dlg-foot">
            <el-button :icon="Link" :loading="testingProject" @click="testProject">测试连接</el-button>
            <div class="dlg-foot__main">
              <el-button @click="projectDialogVisible = false">取消</el-button>
              <el-button type="primary" :loading="savingProject" @click="saveProject">{{ editingProject ? '保存修改' : '添加来源' }}</el-button>
            </div>
          </div>
        </template>
      </el-dialog>
    </div>

    <!-- ② 分组树 + 接口勾选 -->
    <div v-show="step === 2" class="step-body two-col" v-loading="treeLoading">
      <div class="cat-tree">
        <div class="tree-title">分组</div>
        <div class="tree-item" :class="{ active: selectedCatId === null }" @click="chooseCat(null as never)">
          全部接口（{{ interfaces.length }}）
        </div>
        <div
          v-for="item in flatCats"
          :key="item.cat.id"
          class="tree-item"
          :class="{ active: selectedCatId === item.cat.id, 'tree-child': item.depth > 0 }"
          :style="{ paddingLeft: `calc(var(--space-3) + ${item.depth * 18}px)` }"
          @click="chooseCat(item.cat.id)"
        >
          {{ item.cat.name }}（{{ item.cat.count ?? 0 }}）
        </div>
      </div>

      <div class="iface-panel">
        <div class="iface-toolbar">
          <el-checkbox
            :model-value="allVisibleSelected"
            :indeterminate="someVisibleSelected"
            @update:model-value="(v: boolean | string | number) => toggleAllVisible(!!v)"
          >
            全选当前列表
          </el-checkbox>
          <el-input v-model="pathFilter" placeholder="过滤路径 /order" :prefix-icon="Search" clearable style="width: 220px" />
          <span class="text-tertiary" style="font-size: var(--text-sm)">已选 {{ selectedInterfaceIds.length }} 个接口</span>
        </div>
        <el-table :data="visibleInterfaces" max-height="480">
          <el-table-column width="48">
            <template #default="{ row }">
              <el-checkbox
                :model-value="selectedSet.has(row.id)"
                @update:model-value="(v: boolean | string | number) => toggleOne(row.id, !!v)"
              />
            </template>
          </el-table-column>
          <el-table-column label="方法" prop="method" width="90">
            <template #default="{ row }"><span class="mono">{{ row.method }}</span></template>
          </el-table-column>
          <el-table-column label="路径" prop="path" min-width="240">
            <template #default="{ row }"><span class="mono">{{ row.path }}</span></template>
          </el-table-column>
          <el-table-column label="标题" prop="title" min-width="200" />
          <el-table-column label="建议工具名" min-width="180">
            <template #default="{ row }">
              <span class="mono text-tertiary">{{ row.suggestedToolName || '--' }}</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>

    <!-- ③ 草稿预览 -->
    <div v-show="step === 3" class="step-body">
      <el-alert
        v-if="unmappedCount"
        type="warning"
        show-icon
        :closable="false"
        :title="`${unmappedCount} 个接口存在未映射字段，已原样保留在草稿中，请人工确认`"
        style="margin-bottom: var(--space-4)"
      />
      <el-alert
        v-if="draftWarnings.length"
        type="warning"
        show-icon
        :closable="false"
        :title="`草稿级警告：${draftWarnings.join('；')}`"
        style="margin-bottom: var(--space-4)"
      />
      <el-table :data="draftTools">
        <el-table-column label="工具名（可修改）" min-width="220">
          <template #default="{ row }">
            <el-input v-model="row.name" size="small" :placeholder="suggestName(row)" class="mono-input" />
          </template>
        </el-table-column>
        <el-table-column label="方法" width="90">
          <template #default="{ row }"><span class="mono">{{ row.yapiMethod ?? '--' }}</span></template>
        </el-table-column>
        <el-table-column label="路径" min-width="220">
          <template #default="{ row }"><span class="mono">{{ row.yapiPath ?? '--' }}</span></template>
        </el-table-column>
        <el-table-column label="未映射字段" min-width="240">
          <template #default="{ row }">
            <span v-if="row._unmapped && Object.keys(row._unmapped).length" class="warn-text">
              <el-icon><WarningFilled /></el-icon>
              {{ Object.keys(row._unmapped).join('、') }}
            </span>
            <span v-else class="text-tertiary" style="font-size: var(--text-sm)">全部已映射</span>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- ④ 目标服务 + 冲突策略 -->
    <div v-show="step === 4" class="step-body narrow">
      <el-form label-width="140px" label-position="left">
        <el-form-item label="目标 MCP 服务" required>
          <el-select v-model="targetService" placeholder="选择目标服务" style="width: 100%">
            <el-option v-for="s in services" :key="s.name" :label="`${s.name}（${s.toolCount} 个工具）`" :value="s.name" />
          </el-select>
        </el-form-item>
        <el-form-item label="冲突策略">
          <el-radio-group v-model="conflictStrategy">
            <el-radio value="skip">跳过同名工具</el-radio>
            <el-radio value="overwrite">覆盖同名工具</el-radio>
          </el-radio-group>
          <p class="form-tip">未勾选覆盖时，同名工具将被跳过并列入结果报告</p>
        </el-form-item>
      </el-form>
    </div>

    <!-- 结果报告 -->
    <div v-show="step === 5" class="step-body narrow">
      <div class="report">
        <div class="report-item">
          <el-icon class="text-success"><CircleCheckFilled /></el-icon>
          <span>成功 {{ result?.success?.length ?? 0 }}</span>
        </div>
        <div v-if="result?.overridden?.length" class="report-item">
          <span class="text-warning">覆盖 {{ result.overridden.length }}</span>
        </div>
        <div class="report-item">
          <span class="text-tertiary">跳过 {{ result?.skipped?.length ?? 0 }}</span>
        </div>
        <div class="report-item">
          <span class="text-danger">失败 {{ result?.failed?.length ?? 0 }}</span>
        </div>
      </div>
      <el-table :data="(result?.failed ?? []).map(parseFailed)" style="margin-top: var(--space-4)">
        <el-table-column label="工具名" prop="name" min-width="200">
          <template #default="{ row }"><span class="mono">{{ row.name }}</span></template>
        </el-table-column>
        <el-table-column label="失败原因" prop="reason" min-width="300" />
        <template #empty>
          <span class="text-tertiary" style="font-size: var(--text-sm)">无失败项</span>
        </template>
      </el-table>
      <el-table v-if="result?.skipped?.length" :data="result.skipped.map((s) => ({ s }))" style="margin-top: var(--space-4)">
        <el-table-column label="跳过项" prop="s">
          <template #default="{ row }"><span class="mono">{{ row.s }}</span></template>
        </el-table-column>
      </el-table>
    </div>

    <div class="step-footer">
      <el-button v-if="step > 1 && step < 5" @click="step -= 1">上一步</el-button>
      <el-button v-if="step === 2" type="primary" :loading="submitting" @click="generateDraft">生成草稿</el-button>
      <el-button v-if="step === 3" type="primary" @click="step = 4">下一步</el-button>
      <el-button v-if="step === 4" type="primary" :loading="submitting" @click="publishDraft">发布到服务</el-button>
      <el-button v-if="step === 5" type="primary" @click="reset">再导入一批</el-button>
      <el-button v-if="step === 5" @click="router.push(`/service/${encodeURIComponent(targetService)}`)">查看服务</el-button>
    </div>
  </div>
</template>

<style scoped>
/* 步骤条与第一步表格同宽：宽度一致才能在视觉上作为同一条纵向轴 */
.steps {
  max-width: 960px;
  margin: 0 auto var(--space-6);
}
.step-body {
  min-height: 260px;
}
.step-body.narrow {
  max-width: 720px;
  margin: 0 auto;
}
/* 960 = 来源 380 + 类型 150 + 凭证 96 + 时间 160 + 操作 90 的余量起点，
 * 低于这个宽度列就挤不下，最右的操作按钮会被裁掉 */
.step-body.centered {
  max-width: 960px;
  margin: 0 auto;
}
.pick-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-4);
}
.pick-hint {
  font-size: var(--text-sm);
  color: var(--text-tertiary);
}
:deep(.op-col) .cell {
  white-space: nowrap;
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
  color: var(--text-tertiary);
}
.src-addr {
  font-size: var(--text-xs);
  line-height: 1.4;
  color: var(--text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.two-col {
  display: grid;
  grid-template-columns: 240px minmax(0, 1fr);
  gap: var(--space-6);
}
.cat-tree {
  border: 1px solid var(--border-default);
  border-radius: var(--radius-card);
  background: var(--bg-elevated);
  padding: var(--space-3);
  max-height: 560px;
  overflow-y: auto;
}
.tree-title {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
  padding: 0 var(--space-2) var(--space-2);
}
.tree-item {
  padding: 6px var(--space-3);
  border-radius: var(--radius-control);
  font-size: var(--text-sm);
  color: var(--text-secondary);
  cursor: pointer;
}
.tree-item:hover {
  background: var(--bg-subtle);
}
.tree-item.active {
  background: var(--accent-subtle);
  color: var(--accent-text);
}
.tree-child {
  color: var(--text-tertiary);
}
.tree-child.active {
  color: var(--accent-text);
}
.iface-toolbar {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  margin-bottom: var(--space-3);
}
.clickable :deep(.el-table__row) {
  cursor: pointer;
}
.warn-text {
  color: var(--warning-text);
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: var(--text-sm);
}
.report {
  display: flex;
  gap: var(--space-8);
  padding: var(--space-4);
  background: var(--bg-elevated);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-card);
  font-size: var(--text-base);
}
.report-item {
  display: flex;
  align-items: center;
  gap: 6px;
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
