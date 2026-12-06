<script setup lang="ts">
/**
 * 工具列表（§3.2 入口页）：跨服务聚合展示，操作 = 编辑 / 启停 / 删除
 * 工具详情为后端扁平模型，api 层 fromFlatModel 转换
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Delete, Edit, Plus, Search } from '@/components/icons'
import { serviceApi } from '@/api/service'
import { toolApi, fromFlatModel } from '@/api/tool'
import { confirmByName } from '@/composables/operation'
import { useTableHeight } from '@/composables/tableHeight'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import TableSkeleton from '@/components/TableSkeleton.vue'
import { display } from '@/utils/format'
import type { ServiceListItem, ToolDefinition } from '@/types'

interface ToolRow {
  name: string
  description?: string
  enabled?: boolean
  service: string
  runtimeName?: string
}

const router = useRouter()
const loading = ref(true)
const services = ref<ServiceListItem[]>([])
const rows = ref<ToolRow[]>([])
const keyword = ref('')
const serviceFilter = ref('')
const enabledOnly = ref<'all' | 'enabled' | 'disabled'>('all')
const createTarget = ref('')
const { headRef, tableHeight } = useTableHeight()

const filtered = computed(() =>
  rows.value.filter((r) => {
    const kw = keyword.value.trim().toLowerCase()
    if (kw && !`${r.name} ${r.description ?? ''}`.toLowerCase().includes(kw)) return false
    if (serviceFilter.value && r.service !== serviceFilter.value) return false
    if (enabledOnly.value === 'enabled' && r.enabled === false) return false
    if (enabledOnly.value === 'disabled' && r.enabled !== false) return false
    return true
  })
)

/* ---- 前端分页（跨服务聚合全量拉取 + 本地过滤，分页在过滤结果上切片） ---- */
const pageNo = ref(1)
const pageSize = ref(20)
const paged = computed(() =>
  filtered.value.slice((pageNo.value - 1) * pageSize.value, pageNo.value * pageSize.value)
)
/* 过滤条件变化回到第 1 页；数据减少（删除/刷新）时收拢到合法页码 */
watch([keyword, serviceFilter, enabledOnly], () => (pageNo.value = 1))
watch(filtered, (list) => {
  const max = Math.max(1, Math.ceil(list.length / pageSize.value))
  if (pageNo.value > max) pageNo.value = max
})

async function load() {
  loading.value = true
  try {
    const svc = await serviceApi.list({ pageNo: 1, pageSize: 500 })
    services.value = svc?.list ?? []
    const all: ToolRow[] = []
    await Promise.all(
      services.value.map(async (s) => {
        try {
          const tools = await toolApi.list(s.name)
          all.push(
            ...(tools ?? []).map((t) => {
              const d: ToolDefinition = fromFlatModel(t)
              return {
                name: d.name,
                description: d.description,
                enabled: d.enabled,
                service: s.name,
                runtimeName: `${s.name}_tools_${d.name}`
              }
            })
          )
        } catch {
          /* 单服务失败不阻塞整体 */
        }
      })
    )
    rows.value = all
  } finally {
    loading.value = false
  }
}
onMounted(load)

function goEditor(row: ToolRow) {
  router.push(`/service/${encodeURIComponent(row.service)}/tool/${encodeURIComponent(row.name)}`)
}

/** 页头：选择服务后进入该服务的创建工具页 */
function onCreateIn(name: string) {
  createTarget.value = ''
  if (!name) return
  router.push(`/service/${encodeURIComponent(name)}/tool/create`)
}

async function requestToggle(row: ToolRow): Promise<boolean> {
  const next = row.enabled === false
  try {
    await toolApi.toggle(row.service, row.name, next)
    row.enabled = next
    ElMessage.success(next ? '已启用' : '已停用')
    return true
  } catch {
    /* 拦截器已提示；before-change 返回 false，开关保持原态 */
    return false
  }
}

async function onDelete(row: ToolRow) {
  try {
    await confirmByName({
      name: row.name,
      tip: `删除后 Agent 不再可见该工具。请输入工具名 ${row.name} 确认。`,
      title: '删除工具',
      confirmText: '删除工具'
    })
    await toolApi.remove(row.service, row.name)
    ElMessage.success('已删除')
    load()
  } catch {
    /* 取消 */
  }
}
</script>

<template>
  <div class="page">
    <div ref="headRef" class="sticky-head">
      <PageHeader title="工具" desc="维护各服务的 MCP 工具（Schema / 协议转化模版）">
        <template #actions>
          <el-select
            v-perm="'developer'"
            v-model="createTarget"
            clearable
            placeholder="选择服务后创建"
            style="width: 200px"
            @change="onCreateIn"
          >
            <el-option v-for="s in services" :key="s.name" :label="s.name" :value="s.name" />
          </el-select>
        </template>
      </PageHeader>

      <div class="page-filter">
        <el-input v-model="keyword" placeholder="工具名/描述" :prefix-icon="Search" clearable style="width: 220px" />
        <el-select v-model="serviceFilter" clearable placeholder="服务: 全部" style="width: 180px">
          <el-option v-for="s in services" :key="s.name" :label="s.name" :value="s.name" />
        </el-select>
        <el-select v-model="enabledOnly" style="width: 130px">
          <el-option label="状态: 全部" value="all" />
          <el-option label="已启用" value="enabled" />
          <el-option label="已停用" value="disabled" />
        </el-select>
        <span class="text-tertiary" style="font-size: var(--text-sm)">共 {{ filtered.length }} 个工具</span>
      </div>
    </div>

    <TableSkeleton v-if="loading && !rows.length" :rows="8" :columns="7" />
    <el-table v-else v-loading="loading" :data="paged" :height="tableHeight">
      <el-table-column label="工具名" min-width="210">
        <template #default="{ row }">
          <a class="tool-name mono" @click="goEditor(row)">{{ row.name }}</a>
        </template>
      </el-table-column>
      <el-table-column label="所属服务" width="170">
        <template #default="{ row }">
          <router-link :to="`/service/${encodeURIComponent(row.service)}`" class="svc-chip mono" :title="row.service">
            {{ row.service }}
          </router-link>
        </template>
      </el-table-column>
      <el-table-column label="运行时注册名" min-width="220">
        <template #default="{ row }">
          <span class="mono text-tertiary">{{ row.runtimeName || `${row.service}_tools_${row.name}` }}</span>
        </template>
      </el-table-column>
      <el-table-column label="描述" min-width="220">
        <template #default="{ row }"><span class="text-secondary">{{ display(row.description) }}</span></template>
      </el-table-column>
      <el-table-column label="状态" width="150">
        <template #default="{ row }">
          <div class="status-cell">
            <el-switch
              v-perm="'developer'"
              :model-value="row.enabled !== false"
              :before-change="() => requestToggle(row)"
              :title="row.enabled !== false ? '点击停用' : '点击启用'"
            />
            <span v-if="row.enabled !== false" class="text-success">启用</span>
            <span v-else class="text-tertiary">停用</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button v-perm="'developer'" text size="small" class="op-btn" :icon="Edit" title="编辑" aria-label="编辑" @click="goEditor(row)" />
          <el-button v-perm="'developer'" text size="small" class="op-btn op-btn--danger" :icon="Delete" title="删除" aria-label="删除" @click="onDelete(row)" />
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState v-if="!loading" title="还没有工具" desc="从 YApi 批量导入，或进入服务详情手动创建。">
          <el-button v-perm="'developer'" type="primary" :icon="Plus" @click="router.push('/yapi')">从 YApi 导入</el-button>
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
.status-cell {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
/* 工具名=主标识：深文字色立主体，hover 才显可点（蓝只留给功能态） */
.tool-name {
  color: var(--text-primary);
  font-weight: 500;
  cursor: pointer;
  transition: color var(--duration-hover) var(--ease-out-expo);
}
.tool-name:hover {
  color: var(--accent-text);
  text-decoration: underline;
  text-underline-offset: 3px;
}
/* 所属服务=次级实体引用：中性 chip，单行省略，hover 微亮提示可跳 */
.svc-chip {
  display: inline-block;
  box-sizing: border-box;
  max-width: 100%;
  padding: 2px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--bg-subtle);
  color: var(--text-secondary);
  font-size: var(--text-xs);
  line-height: 1.6;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  vertical-align: middle;
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.svc-chip:hover {
  background: var(--accent-subtle);
  color: var(--accent-text);
}
</style>
