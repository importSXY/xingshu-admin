<script setup lang="ts">
/**
 * 服务管理列表（§3.1 / §4.6 线框）
 * 数据源 = 后端聚合（Nacos 读穿 + binding 元数据）
 * 列表响应固定 PageResult；keyword/owner/status 改为前端本地过滤
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Edit, MoreFilled, Plus, Refresh, Search } from '@/components/icons'
import { serviceApi } from '@/api/service'
import { useAppStore } from '@/stores/app'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import EmptyState from '@/components/EmptyState.vue'
import TableSkeleton from '@/components/TableSkeleton.vue'
import { display, nextVersion } from '@/utils/format'
import { confirmByName, showOpResult } from '@/composables/operation'
import { useTableHeight } from '@/composables/tableHeight'
import type { ServiceListItem } from '@/types'

const router = useRouter()
const app = useAppStore()

const loading = ref(true)
const rows = ref<ServiceListItem[]>([])
const keyword = ref('')
const status = ref<'all' | 'online' | 'offline'>('all')
const owner = ref<string>('')
const loadError = ref('')
const { headRef, tableHeight } = useTableHeight()

const owners = computed(() => [...new Set(rows.value.map((r) => r.owner).filter(Boolean))] as string[])

const filtered = computed(() =>
  rows.value.filter((r) => {
    const kw = keyword.value.trim().toLowerCase()
    if (kw && !`${r.name} ${r.description ?? ''}`.toLowerCase().includes(kw)) return false
    if (status.value === 'online' && r.status !== 'online') return false
    if (status.value === 'offline' && r.status === 'online') return false
    if (owner.value && r.owner !== owner.value) return false
    return true
  })
)

/* ---- 前端分页（全量拉取 + 本地过滤，分页在过滤结果上切片） ---- */
const pageNo = ref(1)
const pageSize = ref(20)
const paged = computed(() =>
  filtered.value.slice((pageNo.value - 1) * pageSize.value, pageNo.value * pageSize.value)
)
/* 过滤条件变化回到第 1 页；数据减少（删除/刷新）时收拢到合法页码 */
watch([keyword, status, owner], () => (pageNo.value = 1))
watch(filtered, (list) => {
  const max = Math.max(1, Math.ceil(list.length / pageSize.value))
  if (pageNo.value > max) pageNo.value = max
})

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
}

onMounted(load)

function goDetail(row: ServiceListItem) {
  router.push(`/service/${encodeURIComponent(row.name)}`)
}
function goEdit(row: ServiceListItem) {
  router.push(`/service/${encodeURIComponent(row.name)}/edit`)
}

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

/** 行尾 ⋮ 菜单分发：toggle 按当前状态走上线/下线（含原有确认流） */
function onMenuCommand(row: ServiceListItem, command: 'toggle' | 'publish' | 'delete') {
  if (command === 'toggle') {
    if (row.status === 'online') onOffline(row)
    else onOnline(row)
  } else if (command === 'publish') {
    onPublish(row)
  } else {
    onDelete(row)
  }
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

/** 生效反馈：轮询后端生效状态（§5）。目标服务到达期望状态提前停止，否则 ≤30s 收尾
 *  30s 与徽章文案「生效中（≤30s）」对齐（原先 4×5s=20s，和文案不一致） */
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
  <div class="page">
    <div ref="headRef" class="sticky-head">
      <PageHeader title="服务管理" desc="维护注册在 Nacos 的 MCP 服务">
        <template #actions>
          <el-button :icon="Refresh" @click="load">刷新</el-button>
          <el-button v-perm="'developer'" type="primary" :icon="Plus" @click="router.push('/service/create')">
            创建 MCP 服务
          </el-button>
        </template>
      </PageHeader>

      <!-- 筛选区（inline 平铺，不折叠） -->
      <div class="page-filter">
        <el-input v-model="keyword" placeholder="名称/描述" :prefix-icon="Search" clearable style="width: 220px" @keyup.enter="load" />
        <el-select v-model="status" style="width: 140px">
          <el-option label="状态: 全部" value="all" />
          <el-option label="已上线" value="online" />
          <el-option label="已下线" value="offline" />
        </el-select>
        <el-select v-model="owner" clearable placeholder="负责人: 全部" style="width: 160px">
          <el-option v-for="o in owners" :key="o" :label="o" :value="o" />
        </el-select>
        <span class="text-tertiary" style="font-size: var(--text-sm)">共 {{ filtered.length }} 个服务</span>
      </div>
    </div>

    <!-- 错误页：标注来源（§4.8） -->
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      show-icon
      :title="`${loadError}（来源：Nacos）`"
      style="margin-bottom: var(--space-4)"
    >
      <template #default>
        <el-button size="small" @click="load">重试</el-button>
      </template>
    </el-alert>

    <!-- 首屏用骨架行，刷新时仍用遮罩：避免空表 + 灰罩先闪一帧 -->
    <TableSkeleton v-if="loading && !rows.length" :rows="8" :columns="8" />
    <el-table
      v-else
      v-loading="loading"
      :data="paged"
      :height="tableHeight"
      :row-class-name="() => (app.tableDensity === 'compact' ? '' : '')"
      class="service-table"
      @row-click="goDetail"
    >
      <!-- 行点击即进详情，名称渲染为深色主标识（不再常驻链接蓝），单行省略 -->
      <el-table-column label="名称" min-width="170" class-name="svc-name-col">
        <template #default="{ row }">
          <span class="svc-name mono" :title="row.name">{{ row.name }}</span>
        </template>
      </el-table-column>
      <el-table-column label="描述" min-width="200">
        <template #default="{ row }"><span class="text-secondary">{{ display(row.description) }}</span></template>
      </el-table-column>
      <el-table-column label="协议" width="120" class-name="nowrap-col">
        <template #default="{ row }"><span class="mono">{{ display(row.protocol) }}</span></template>
      </el-table-column>
      <el-table-column label="版本" width="100">
        <template #default="{ row }">
          <StatusBadge v-if="row.version" status="published" :version="row.version" />
          <span v-else class="empty-value">--</span>
        </template>
      </el-table-column>
      <el-table-column label="工具" width="70" align="right">
        <template #default="{ row }"><span class="mono">{{ display(row.toolCount) }}</span></template>
      </el-table-column>
      <el-table-column label="生效" width="140">
        <template #default="{ row }">
          <StatusBadge v-if="row.status === 'online'" status="effective" />
          <span v-else class="empty-value">--</span>
        </template>
      </el-table-column>
      <el-table-column label="负责人" width="110">
        <template #default="{ row }">{{ display(row.owner) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="96" fixed="right">
        <template #default="{ row }">
          <el-button text size="small" class="op-btn" :icon="Edit" title="编辑" aria-label="编辑" @click.stop="goEdit(row)" />
          <el-dropdown trigger="click" @command="(c: 'toggle' | 'publish' | 'delete') => onMenuCommand(row, c)">
            <el-button text size="small" class="op-btn" :icon="MoreFilled" title="更多" aria-label="更多" @click.stop />
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="row.status === 'online'" v-perm="'developer'" command="toggle">下线服务</el-dropdown-item>
                <el-dropdown-item v-else v-perm="'developer'" command="toggle">上线服务</el-dropdown-item>
                <el-dropdown-item command="publish">发布新版本</el-dropdown-item>
                <el-dropdown-item command="delete" divided class="dd-danger">删除服务</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState
          v-if="!loading"
          title="还没有 MCP 服务"
          desc="从 Nacos 注册服务开始，或从 YApi 批量导入接口。"
        >
          <el-button v-perm="'developer'" type="primary" @click="router.push('/service/create')">创建 MCP 服务</el-button>
          <el-button v-perm="'developer'" @click="router.push('/yapi')">从 YApi 导入</el-button>
        </EmptyState>
      </template>
    </el-table>

    <el-pagination
      v-model:current-page="pageNo"
      v-model:page-size="pageSize"
      :total="filtered.length"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      background
      style="margin-top: var(--space-4); justify-content: flex-end"
      @size-change="pageNo = 1"
    />
  </div>
</template>

<style scoped>
.service-table :deep(.el-table__row) {
  cursor: pointer;
}
/* 名称=主标识：深文字色立主体（行点击进详情，不再常驻链接蓝） */
.svc-name {
  color: var(--text-primary);
  font-weight: 500;
}
/* 名称/协议列单行不换，行高整齐；title 悬浮看全名 */
:deep(.svc-name-col) .cell,
:deep(.nowrap-col) .cell {
  white-space: nowrap;
}
</style>
