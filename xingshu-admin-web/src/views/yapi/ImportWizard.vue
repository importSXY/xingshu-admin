<script setup lang="ts">
/**
 * YApi 导入向导（§3.3） 4 步：
 * ① 选项目 → ② 分组树 + 接口勾选 → ③ 草稿预览（行内改工具名）→ ④ 目标服务 + 冲突策略 → 发布
 * createDraft 返回 {draftId, toolCount, warnings}，需再调 draft(id) 拿全量
 * DraftTool.name 是工具名字段（非 toolName）
 * _unmapped 为对象，warnings 为字符串数组
 * publishDraft 用 {overrideConflicts, selectedToolNames} 替代 conflictStrategy/overwriteTools
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Search, WarningFilled, CircleCheckFilled, Folder, Plus, Edit, Delete } from '@element-plus/icons-vue'
import { yapiApi } from '@/api/yapi'
import { serviceApi } from '@/api/service'
import { confirmByName } from '@/composables/operation'
import { useAuthStore } from '@/stores/auth'
import { timeText } from '@/utils/format'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import EmptyState from '@/components/EmptyState.vue'
import type { DraftTool, ImportDraft, ImportPublishResult, ServiceListItem, YapiCat, YapiInterface, YapiProject } from '@/types'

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
const projectForm = ref({ name: '', token: '' })
const savingProject = ref(false)

function openProjectDialog(row?: YapiProject) {
  editingProject.value = row ?? null
  projectForm.value = { name: row?.name ?? '', token: '' }
  projectDialogVisible.value = true
}

async function saveProject() {
  savingProject.value = true
  try {
    if (editingProject.value) {
      // token 留空表示不重置
      await yapiApi.updateProject(editingProject.value.id, {
        name: projectForm.value.name,
        ...(projectForm.value.token ? { token: projectForm.value.token } : {})
      })
      ElMessage.success('已保存')
    } else {
      await yapiApi.createProject({ name: projectForm.value.name, token: projectForm.value.token })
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
      tip: `删除后使用该项目的导入向导将不可用。请输入项目名 ${row.name} 确认。`,
      title: '删除 YApi 项目',
      confirmText: '删除项目'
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
  } catch {
    ElMessage.error('拉取 YApi 数据失败（来源：YApi），请检查 token 是否失效')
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
    <PageHeader title="YApi 导入" desc="由 YApi 接口批量生成 MCP 工具草稿，确认后发布到目标服务">
      <template #actions>
        <el-button v-if="step === 1" v-perm="'developer'" type="primary" :icon="Plus" @click="openProjectDialog()">添加项目</el-button>
      </template>
    </PageHeader>

    <el-steps :active="Math.min(step, 4) - 1" align-center finish-status="success" class="steps">
      <el-step title="选择项目" />
      <el-step title="勾选接口" />
      <el-step title="草稿预览" />
      <el-step title="发布" />
    </el-steps>

    <!-- ① 选择项目（内嵌项目管理：可选已有项目，也可就地添加/编辑/删除） -->
    <div v-show="step === 1" class="step-body centered">
      <div class="pick-toolbar">
        <span class="pick-hint">点击项目行，开始导入该项目的接口</span>
      </div>
      <el-table :data="projects" @row-click="(row: YapiProject) => chooseProject(row.id)" class="clickable">
        <el-table-column label="项目" min-width="180">
          <template #default="{ row }">
            <span class="proj-name">
              <el-icon class="proj-icon"><Folder /></el-icon>
              {{ row.name }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="project_id" prop="projectId" width="110">
          <template #default="{ row }"><span class="mono text-secondary">{{ row.projectId }}</span></template>
        </el-table-column>
        <el-table-column label="token" min-width="140">
          <template #default="{ row }"><span class="mono text-tertiary">{{ row.tokenMask || '••••••' }}</span></template>
        </el-table-column>
        <el-table-column label="创建时间" width="140">
          <template #default="{ row }">
            <span class="text-tertiary" style="font-size: var(--text-sm)">{{ timeText(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <!-- 行点击即选择，操作列只留项目维护 -->
        <el-table-column label="操作" width="90" align="right" class-name="op-col">
          <template #default="{ row }">
            <el-button v-if="canManageProject(row)" text size="small" class="op-btn" :icon="Edit" title="编辑" aria-label="编辑" @click.stop="openProjectDialog(row)" />
            <el-button v-if="canManageProject(row)" text size="small" class="op-btn op-btn--danger" :icon="Delete" title="删除" aria-label="删除" @click.stop="removeProject(row)" />
          </template>
        </el-table-column>
        <template #empty>
          <EmptyState title="还没有 YApi 项目" desc="添加项目后即可批量导入接口生成工具。">
            <el-button v-perm="'developer'" type="primary" @click="openProjectDialog()">添加项目</el-button>
          </EmptyState>
        </template>
      </el-table>

      <!-- 项目添加/编辑弹窗 -->
      <el-dialog v-model="projectDialogVisible" :title="editingProject ? '编辑 YApi 项目' : '添加 YApi 项目'" width="560px">
        <el-form label-position="top">
          <el-form-item label="项目名" required>
            <el-input v-model="projectForm.name" placeholder="订单中心" />
          </el-form-item>
          <el-form-item label="YApi 地址">
            <span class="mono text-secondary">由后端配置项 YAPI_BASE_URL 指定</span>
          </el-form-item>
          <el-form-item :label="editingProject ? 'token（留空表示不修改）' : 'token'" :required="!editingProject">
            <el-input v-model="projectForm.token" :placeholder="editingProject ? '留空保持原 token' : 'YApi 项目 token'" class="mono-input" show-password />
            <p class="form-tip">token 将以 AES 加密存储，界面仅显示密文</p>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="projectDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="savingProject" @click="saveProject">{{ editingProject ? '保存修改' : '添加项目' }}</el-button>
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
.steps {
  max-width: 900px;
  margin: 0 auto var(--space-6);
}
.step-body {
  min-height: 260px;
}
.step-body.narrow {
  max-width: 720px;
  margin: 0 auto;
}
.step-body.centered {
  max-width: 880px;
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
.proj-name {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  font-weight: 500;
}
.proj-icon {
  color: var(--text-tertiary);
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
  color: var(--accent);
}
.tree-child {
  color: var(--text-tertiary);
}
.tree-child.active {
  color: var(--accent);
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
  color: var(--warning);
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
</style>
