<script setup lang="ts">
/**
 * 网关实例 CRUD（§3.6 / §8：CRUD /gateway-instances）
 * CRUD 状态：ENABLED / DISABLED；运行态 ONLINE/OFFLINE 从 monitor/instances 合并展示
 */
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Edit, Plus } from '@element-plus/icons-vue'
import { confirmByName } from '@/composables/operation'
import { systemApi } from '@/api/system'
import { monitorApi } from '@/api/monitor'
import { useAppStore } from '@/stores/app'
import { useTableHeight } from '@/composables/tableHeight'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { display } from '@/utils/format'
import type { GatewayInstance, InstanceMetrics } from '@/types'

const app = useAppStore()
const loading = ref(true)
const rows = ref<GatewayInstance[]>([])
const runtimeMap = ref<Map<number, InstanceMetrics>>(new Map())
/** 运行态接口是否拉取失败：失败时运行状态列降级为 --，避免误报「离线」 */
const runtimeFailed = ref(false)
const loadError = ref('')
const { headRef, tableHeight } = useTableHeight(48) // 无分页控件，少预留底部空间

const dialogVisible = ref(false)
const editing = ref<GatewayInstance | null>(null)
const form = ref({ name: '', baseUrl: '', envTag: 'TEST' as 'TEST' | 'PROD', status: 'ENABLED' as 'ENABLED' | 'DISABLED' })
const saving = ref(false)

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    rows.value = (await systemApi.instances()) ?? []
  } catch {
    loadError.value = '读取网关实例列表失败'
    rows.value = []
  }
  try {
    // 运行态获取失败不阻塞配置列表，运行状态列降级为 --
    runtimeFailed.value = false
    const metrics = await monitorApi.instances()
    runtimeMap.value = new Map((metrics ?? []).map((m) => [m.id, m]))
    await app.loadInstances(true)
  } catch {
    runtimeFailed.value = true
    runtimeMap.value = new Map()
  } finally {
    loading.value = false
  }
}
onMounted(load)

/** 合并展示运行态 */
function runtime(id: number): InstanceMetrics | undefined {
  return runtimeMap.value.get(id)
}

function openDialog(row?: GatewayInstance) {
  editing.value = row ?? null
  form.value = row
    ? { name: row.name, baseUrl: row.baseUrl, envTag: row.envTag ?? 'TEST', status: row.status ?? 'ENABLED' }
    : { name: '', baseUrl: 'http://', envTag: 'TEST', status: 'ENABLED' }
  dialogVisible.value = true
}

async function save() {
  saving.value = true
  try {
    if (editing.value) {
      await systemApi.updateInstance(editing.value.id, { ...form.value })
      ElMessage.success('已保存')
    } else {
      await systemApi.createInstance(form.value)
      ElMessage.success('已创建')
    }
    dialogVisible.value = false
    load()
  } finally {
    saving.value = false
  }
}

/** 开关切换：后端 PUT 为全量登记，必须携带 name/baseUrl，缺字段会触发「参数校验失败」 */
async function requestToggle(row: GatewayInstance): Promise<boolean> {
  const next = row.status !== 'ENABLED'
  // 禁用是高影响操作：暂停轮询后运行状态与清单对账停止更新，需二次确认
  if (!next) {
    try {
      await ElMessageBox.confirm(
        `禁用后平台将暂停轮询实例 ${row.name}，其运行状态与已生效服务清单停止更新。`,
        '禁用网关实例',
        { type: 'warning', confirmButtonText: '禁用', cancelButtonText: '取消' }
      )
    } catch {
      return false
    }
  }
  try {
    await systemApi.updateInstance(row.id, {
      name: row.name,
      baseUrl: row.baseUrl,
      envTag: row.envTag,
      status: next ? 'ENABLED' : 'DISABLED'
    })
    row.status = next ? 'ENABLED' : 'DISABLED'
    ElMessage.success(next ? '已启用' : '已禁用，暂停轮询')
    load()
    return true
  } catch {
    /* 拦截器已提示；before-change 返回 false，开关保持原态 */
    return false
  }
}

async function remove(row: GatewayInstance) {
  try {
    await confirmByName({
      name: row.name,
      tip: `删除后平台不再轮询该实例。请输入实例名 ${row.name} 确认。`,
      title: '删除网关实例',
      confirmText: '删除实例'
    })
    await systemApi.removeInstance(row.id)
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
      <PageHeader title="网关实例" desc="登记运行中的 mcp-gateway 实例，平台定时轮询服务清单">
        <template #actions>
          <el-button type="primary" :icon="Plus" @click="openDialog()">添加实例</el-button>
        </template>
      </PageHeader>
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
    <el-table v-loading="loading" :data="rows" :max-height="tableHeight">
      <el-table-column label="实例名" prop="name" min-width="150" />
      <el-table-column label="地址" prop="baseUrl" min-width="220">
        <template #default="{ row }"><span class="mono text-secondary">{{ row.baseUrl }}</span></template>
      </el-table-column>
      <el-table-column label="环境" width="110">
        <template #default="{ row }">
          <StatusBadge :text="row.envTag || '--'" :kind="row.envTag === 'PROD' ? 'danger' : 'success'" />
        </template>
      </el-table-column>
      <el-table-column label="配置状态" width="150">
        <template #default="{ row }">
          <div class="status-cell">
            <el-switch
              :model-value="row.status === 'ENABLED'"
              :before-change="() => requestToggle(row)"
              :title="row.status === 'ENABLED' ? '点击禁用' : '点击启用'"
            />
            <span v-if="row.status === 'ENABLED'" class="text-success">启用</span>
            <span v-else class="text-tertiary">禁用</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="运行状态" width="110">
        <template #default="{ row }">
          <StatusBadge v-if="row.status !== 'ENABLED'" kind="neutral-outline" text="已禁用" />
          <span v-else-if="runtimeFailed" class="text-tertiary" title="运行态拉取失败，请刷新重试">--</span>
          <StatusBadge v-else-if="runtime(row.id)?.status === 'ONLINE'" kind="success" text="在线" dot />
          <StatusBadge v-else-if="runtime(row.id)" kind="danger" text="离线" dot />
          <span v-else class="text-tertiary" title="运行态中无该实例记录">--</span>
        </template>
      </el-table-column>
      <el-table-column label="已生效服务" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span v-if="runtime(row.id)?.serviceList?.length" class="mono text-secondary" style="font-size: var(--text-xs)">
            {{ runtime(row.id)?.serviceList?.join(', ') }}
          </span>
          <span v-else class="text-tertiary">--</span>
        </template>
      </el-table-column>
      <el-table-column label="最近错误" min-width="160" show-overflow-tooltip>
        <template #default="{ row }">{{ display(runtime(row.id)?.lastError) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button text size="small" class="op-btn" :icon="Edit" title="编辑" aria-label="编辑" @click="openDialog(row)" />
          <el-button text size="small" class="op-btn op-btn--danger" :icon="Delete" title="删除" aria-label="删除" @click="remove(row)" />
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState v-if="!loading && !loadError" title="未配置网关实例" desc="登记实例后即可做清单对账与在线调试。">
          <el-button type="primary" @click="openDialog()">添加实例</el-button>
        </EmptyState>
      </template>
    </el-table>

    <el-dialog v-model="dialogVisible" :title="editing ? '编辑实例' : '添加网关实例'" width="520px">
      <el-form label-position="top">
        <el-form-item label="实例名" required>
          <el-input v-model="form.name" placeholder="gateway-sh01" />
        </el-form-item>
        <el-form-item label="地址" required>
          <el-input v-model="form.baseUrl" placeholder="http://10.0.0.1:8090" class="mono-input" />
        </el-form-item>
        <el-form-item label="环境" required>
          <el-radio-group v-model="form.envTag">
            <el-radio value="TEST">TEST</el-radio>
            <el-radio value="PROD">PROD</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="初始状态">
          <el-radio-group v-model="form.status">
            <el-radio value="ENABLED">启用（开始轮询）</el-radio>
            <el-radio value="DISABLED">禁用（暂停轮询）</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存修改' : '添加实例' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 单元格一律单行省略，行高整齐（同其他列表页） */
.page :deep(.el-table .cell) {
  white-space: nowrap;
}
.status-cell {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
</style>
