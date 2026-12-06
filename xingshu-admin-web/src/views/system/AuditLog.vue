<script setup lang="ts">
/**
 * 审计日志（§3.6 / §8：GET /audit-logs）
 * 筛选区 + 表格 + 详情抽屉（detail 为 JSON 字符串，展示前 JSON.parse）
 * 查询参数：operator/targetType/targetId/from/to/pageNo/pageSize（无 result 参数，结果筛选改前端本地）
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { Search, Refresh } from '@/components/icons'
import { systemApi } from '@/api/system'
import { useTableHeight } from '@/composables/tableHeight'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import TableSkeleton from '@/components/TableSkeleton.vue'
import MonacoEditor from '@/components/MonacoEditor.vue'
import { formatDateTime } from '@/utils/format'
import type { AuditLog, AuditQuery } from '@/types'

const loading = ref(true)
const rows = ref<AuditLog[]>([])
const total = ref(0)
const loadError = ref('')

const query = reactive<AuditQuery>({ pageNo: 1, pageSize: 20 })
const range = ref<[string, string] | null>(null)
const resultFilter = ref<'all' | 'SUCCESS' | 'FAIL'>('all')
const detailVisible = ref(false)
const current = ref<AuditLog | null>(null)
const { headRef, tableHeight } = useTableHeight() // 有分页控件，用默认预留 96

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await systemApi.auditLogs(query)
    rows.value = data?.list ?? []
    total.value = data?.total ?? rows.value.length
  } catch {
    loadError.value = '读取审计日志失败'
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

/** 前端本地结果筛选（后端无 result 参数） */
const filteredRows = computed(() => {
  if (resultFilter.value === 'all') return rows.value
  return rows.value.filter((r) => r.result === resultFilter.value)
})

function search() {
  query.pageNo = 1
  if (range.value?.length === 2) {
    query.from = range.value[0]
    query.to = range.value[1]
  } else {
    query.from = undefined
    query.to = undefined
  }
  load()
}

function resetQuery() {
  query.operator = undefined
  query.targetType = undefined
  query.targetId = undefined
  query.from = undefined
  query.to = undefined
  range.value = null
  resultFilter.value = 'all'
  query.pageNo = 1
  load()
}

function onPageChange(page: number) {
  query.pageNo = page
  load()
}

/** 改页大小：重置到第一页重新请求（服务端分页） */
function onSizeChange(size: number) {
  query.pageNo = 1
  query.pageSize = size
  load()
}

function openDetail(row: AuditLog) {
  current.value = row
  detailVisible.value = true
}

/** detail 为 JSON 字符串，解析后展示 */
const detailJson = computed(() => {
  if (!current.value?.detail) return '{}'
  try {
    return JSON.stringify(JSON.parse(current.value.detail), null, 2)
  } catch {
    return current.value.detail
  }
})

/* ---- 技术标识 → 功能层面文案（对照后端 @Audited 注解的 22 种 action） ---- */
const ACTION_LABELS: Record<string, string> = {
  'service.create': '新建服务',
  'service.update': '修改服务',
  'service.delete': '删除服务',
  'service.publish': '发布服务版本',
  'service.online': '服务上线',
  'service.offline': '服务下线',
  'service.import': '批量导入服务',
  'tool.add': '新增工具',
  'tool.update': '修改工具',
  'tool.delete': '删除工具',
  'tool.toggle': '启用/停用工具',
  'draft.create': '创建导入草稿',
  'draft.update': '编辑导入草稿',
  'draft.publish': '发布草稿到服务',
  'instance.create': '注册网关实例',
  'instance.update': '修改网关实例',
  'instance.delete': '删除网关实例',
  'debug.invoke': '在线调试工具',
  'user.updateRoles': '修改用户角色',
  'yapi.project.create': '新建 YApi 项目',
  'yapi.project.update': '修改 YApi 项目',
  'yapi.project.delete': '删除 YApi 项目'
}
const actionLabel = (action: string) => ACTION_LABELS[action] ?? action

/** 对象列：按 targetType + action 把 targetId 的拼接规则还原成人话；
 *  后端解析出 targetName（数字 ID → 名称）时优先展示名称，未解析到回退原 ID */
function targetText(row: AuditLog): string {
  const { targetType, targetId, action } = row
  const name = row.targetName
  switch (targetType) {
    case 'service': {
      if (targetId === 'bulk-import') return '服务 · 批量导入'
      const at = targetId.indexOf('@') // service.publish 记为 {服务名}@{版本}
      return at > 0 ? `服务 ${targetId.slice(0, at)} · 版本 ${targetId.slice(at + 1)}` : `服务 ${targetId}`
    }
    case 'tool':
      return `工具 ${targetId}` // {服务名}/{工具名}
    case 'draft': {
      if (action === 'draft.create') return `YApi 项目 ${name ?? `#${targetId}`}` // 注意：创建草稿时记的是项目 ID
      const arrow = targetId.indexOf('->') // draft.publish 记为 {草稿ID}->{目标服务}
      return arrow > 0
        ? `草稿 ${name ?? `#${targetId.slice(0, arrow)}`} → ${targetId.slice(arrow + 2)}`
        : `草稿 ${name ?? `#${targetId}`}`
    }
    case 'instance': {
      if (action === 'debug.invoke') {
        const slash = targetId.indexOf('/') // {实例ID}/{完整工具名}
        return slash > 0 ? `实例 ${name ?? `#${targetId.slice(0, slash)}`} · ${targetId.slice(slash + 1)}` : `实例 ${targetId}`
      }
      return /^\d+$/.test(targetId) ? `实例 ${name ?? `#${targetId}`}` : `实例 ${targetId}` // 创建时记的是 baseUrl
    }
    case 'user':
      return `用户 ${name ?? `#${targetId}`}`
    case 'yapi-project':
      return /^\d+$/.test(targetId) ? `YApi 项目 ${name ?? `#${targetId}`}` : `YApi 项目 ${targetId}`
    default:
      return `${targetType}/${targetId}`
  }
}

/** IPv6 回环地址显示为"本机" */
function ipText(ip?: string): string {
  if (!ip) return '--'
  if (ip === '::1' || ip === '0:0:0:0:0:0:0:1') return '本机 127.0.0.1'
  return ip
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div ref="headRef" class="sticky-head">
      <PageHeader title="审计日志" desc="所有写操作留痕，按月分表存储" />

      <div class="page-filter">
        <el-input v-model="query.operator" placeholder="操作人邮箱" clearable style="width: 220px" />
        <el-select v-model="query.targetType" clearable placeholder="对象类型" style="width: 150px">
          <el-option label="服务" value="service" />
          <el-option label="工具" value="tool" />
          <el-option label="导入草稿" value="draft" />
          <el-option label="网关实例" value="instance" />
          <el-option label="用户" value="user" />
          <el-option label="YApi 项目" value="yapi-project" />
        </el-select>
        <el-input v-model="query.targetId" placeholder="对象 ID" clearable style="width: 180px" />
        <el-tooltip content="后端暂不支持按结果查询，仅筛选当前页" placement="top">
          <el-select v-model="resultFilter" style="width: 160px">
            <el-option label="结果(本页): 全部" value="all" />
            <el-option label="成功" value="SUCCESS" />
            <el-option label="失败" value="FAIL" />
          </el-select>
        </el-tooltip>
        <el-date-picker
          v-model="range"
          type="datetimerange"
          start-placeholder="开始时间"
          end-placeholder="结束时间"
          value-format="YYYY-MM-DDTHH:mm:ss"
          style="width: 340px"
        />
        <el-button :icon="Search" type="primary" @click="search">筛选</el-button>
        <el-button :icon="Refresh" @click="resetQuery">重置</el-button>
      </div>
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      show-icon
      :title="loadError"
      style="margin-bottom: var(--space-4)"
    >
      <template #default>
        <el-button size="small" @click="load">重试</el-button>
      </template>
    </el-alert>

    <!-- max-height 封顶：行少时高度随内容收缩，行多时内部滚动、表头钉住 -->
    <TableSkeleton v-if="loading && !rows.length" :rows="10" :columns="7" />
    <el-table v-else v-loading="loading" :data="filteredRows" :max-height="tableHeight">
      <el-table-column label="时间" width="170">
        <template #default="{ row }">
          <span class="mono" style="font-size: var(--text-xs)">{{ formatDateTime(row.createdAt) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作人" prop="operatorEmail" min-width="180" show-overflow-tooltip>
        <template #default="{ row }"><span class="mono text-secondary">{{ row.operatorEmail }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="130">
        <template #default="{ row }"><span :title="row.action">{{ actionLabel(row.action) }}</span></template>
      </el-table-column>
      <el-table-column label="对象" min-width="240" show-overflow-tooltip>
        <template #default="{ row }">
          <span>{{ targetText(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="结果" width="90">
        <template #default="{ row }">
          <StatusBadge
            :kind="row.result === 'SUCCESS' ? 'success' : 'danger'"
            :text="row.result === 'SUCCESS' ? '成功' : '失败'"
          />
        </template>
      </el-table-column>
      <el-table-column label="耗时" width="100" align="right">
        <template #default="{ row }"><span class="mono">{{ row.costMs != null ? `${row.costMs}ms` : '--' }}</span></template>
      </el-table-column>
      <el-table-column label="IP" width="130" show-overflow-tooltip>
        <template #default="{ row }"><span class="mono text-tertiary">{{ ipText(row.ip) }}</span></template>
      </el-table-column>
      <el-table-column label="" width="80">
        <template #default="{ row }">
          <el-button text size="small" @click="openDetail(row)">详情</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState v-if="!loading && !loadError" title="暂无审计记录" />
      </template>
    </el-table>

    <el-pagination
      v-model:current-page="query.pageNo"
      v-model:page-size="query.pageSize"
      :total="total"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      background
      style="margin-top: var(--space-4); justify-content: flex-end"
      @size-change="onSizeChange"
      @current-change="onPageChange"
    />

    <!-- 详情抽屉：detail JSON 字符串解析后展示 -->
    <el-drawer v-model="detailVisible" title="审计详情" size="560px">
      <template v-if="current">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="时间">{{ formatDateTime(current.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="操作人">{{ current.operatorEmail }}</el-descriptions-item>
          <el-descriptions-item label="操作">
            {{ actionLabel(current.action) }}
            <span class="mono text-tertiary" style="font-size: var(--text-xs)">（{{ current.action }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="对象">{{ targetText(current) }}</el-descriptions-item>
          <el-descriptions-item label="结果">{{ current.result }}</el-descriptions-item>
          <el-descriptions-item label="耗时">{{ current.costMs != null ? `${current.costMs}ms` : '--' }}</el-descriptions-item>
          <el-descriptions-item label="IP">{{ ipText(current.ip) }}</el-descriptions-item>
        </el-descriptions>
        <p class="detail-label">detail JSON</p>
        <MonacoEditor :model-value="detailJson" language="json" readonly height="320px" />
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
/* 单元格一律单行，长内容省略（关键列已配 tooltip），行高不再被长串撑爆 */
.page :deep(.el-table .cell) {
  white-space: nowrap;
}
.detail-label {
  margin: var(--space-4) 0 var(--space-2);
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
</style>
