<script setup lang="ts">
/**
 * 用户管理（§3.6 / §8：GET /users · POST /users · PUT /users/{id}/roles）
 * local 模式支持管理员开号与重置密码；SSO 模式账号由首次登录自动建档。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import { systemApi } from '@/api/system'
import { useAuthStore } from '@/stores/auth'
import { useTableHeight } from '@/composables/tableHeight'
import PageHeader from '@/components/PageHeader.vue'
import EmptyState from '@/components/EmptyState.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { display, timeText } from '@/utils/format'
import type { RoleCode, UserInfo } from '@/types'

const auth = useAuthStore()
/** 仅本地账号密码模式需要人工开号 */
const isLocal = computed(() => auth.mode === 'local')

const loading = ref(true)
const rows = ref<UserInfo[]>([])
const keyword = ref('')
const loadError = ref('')
const { headRef, tableHeight } = useTableHeight() // 有分页控件，用默认预留 96

const ROLE_LABEL: Record<RoleCode, string> = { admin: '管理员', developer: '研发', viewer: '只读' }
const ROLE_TAG: Record<RoleCode, string> = { admin: 'danger', developer: 'primary', viewer: 'info' }

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return rows.value
  return rows.value.filter((u) => `${u.name} ${u.email} ${u.department ?? ''}`.toLowerCase().includes(kw))
})

/* ---- 前端分页（全量拉取 + 本地过滤，分页在过滤结果上切片） ---- */
const pageNo = ref(1)
const pageSize = ref(20)
const paged = computed(() =>
  filtered.value.slice((pageNo.value - 1) * pageSize.value, pageNo.value * pageSize.value)
)
/* 过滤条件变化回到第 1 页；数据减少时收拢到合法页码 */
watch(keyword, () => (pageNo.value = 1))
watch(filtered, (list) => {
  const max = Math.max(1, Math.ceil(list.length / pageSize.value))
  if (pageNo.value > max) pageNo.value = max
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await systemApi.users(1, 500)
    rows.value = data?.list ?? []
  } catch {
    loadError.value = '读取用户列表失败'
    rows.value = []
  } finally {
    loading.value = false
  }
}
onMounted(load)

async function changeRole(row: UserInfo, role: RoleCode) {
  const from = primaryRole(row)
  // 角色即权限边界：调整前二次确认，涉及管理员时强化提示
  try {
    await ElMessageBox.confirm(
      role === 'admin'
        ? `将 ${row.name} 提升为「管理员」：可管理用户、网关实例与所有服务，确定吗？`
        : from === 'admin'
          ? `将 ${row.name} 从「管理员」降为「${ROLE_LABEL[role]}」，其管理权限立即失效，确定吗？`
          : `将 ${row.name} 的角色调整为「${ROLE_LABEL[role]}」，确定吗？`,
      '调整角色',
      {
        type: role === 'admin' || from === 'admin' ? 'warning' : 'info',
        confirmButtonText: '确认调整',
        cancelButtonText: '取消'
      }
    )
  } catch {
    // 取消：角色下拉为受控模式（:model-value 单向绑定），界面保持原值
    return
  }
  try {
    await systemApi.updateRole(row.id, [role])
    // 更新 roles 数组
    row.roles = [role]
    row.role = role
    ElMessage.success(`已将 ${row.name} 调整为「${ROLE_LABEL[role]}」`)
  } catch {
    /* 拦截器已提示；还原 UI */
    load()
  }
}

/** 从 roles 数组取主角色 */
function primaryRole(row: UserInfo): RoleCode {
  if (row.roles?.length) return row.roles[0] as RoleCode
  return row.role ?? 'viewer'
}

/* ---- 新建账号（local 模式） ---- */
const createVisible = ref(false)
const creating = ref(false)
const createFormRef = ref<FormInstance>()
const createForm = reactive({
  username: '',
  name: '',
  email: '',
  password: '',
  role: 'viewer' as RoleCode
})
const createRules: FormRules = {
  username: [{ required: true, message: '请输入登录名', trigger: 'blur' }],
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不正确', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入初始密码', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度需在 6-64 位之间', trigger: 'blur' }
  ]
}

function openCreate() {
  createForm.username = ''
  createForm.name = ''
  createForm.email = ''
  createForm.password = ''
  createForm.role = 'viewer'
  createVisible.value = true
}

async function submitCreate() {
  if (!createFormRef.value) return
  const valid = await createFormRef.value.validate().catch(() => false)
  if (!valid) return
  creating.value = true
  try {
    await systemApi.createUser({
      username: createForm.username.trim(),
      name: createForm.name.trim() || undefined,
      email: createForm.email.trim(),
      password: createForm.password,
      roles: [createForm.role]
    })
    ElMessage.success('账号已创建')
    createVisible.value = false
    await load()
  } catch {
    /* 拦截器已提示 */
  } finally {
    creating.value = false
  }
}

/* ---- 重置密码（local 模式） ---- */
async function resetPassword(row: UserInfo) {
  let value: string
  try {
    const result = await ElMessageBox.prompt(`为用户「${row.name}」设置新密码（6-64 位）`, '重置密码', {
      confirmButtonText: '确认重置',
      cancelButtonText: '取消',
      inputType: 'password',
      inputPattern: /^.{6,64}$/,
      inputErrorMessage: '密码长度需在 6-64 位之间'
    })
    value = result.value
  } catch {
    return
  }
  try {
    await systemApi.resetPassword(row.id, value)
    ElMessage.success('密码已重置')
  } catch {
    /* 拦截器已提示 */
  }
}
</script>

<template>
  <div class="page">
    <div ref="headRef" class="sticky-head">
      <PageHeader
        title="用户管理"
        desc="首次 SSO 登录自动建档（默认只读）；本地账号模式可由管理员开号，此处调整角色"
      />

      <div class="page-filter">
        <el-input v-model="keyword" placeholder="姓名 / 邮箱 / 部门" :prefix-icon="Search" clearable style="width: 260px" />
        <el-button v-if="isLocal" type="primary" style="margin-left: auto" @click="openCreate">新建用户</el-button>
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

    <!-- max-height 封顶：行少时高度随内容收缩，分页栏跟在表格下方 -->
    <el-table v-loading="loading" :data="paged" :max-height="tableHeight">
      <el-table-column label="姓名" prop="name" min-width="120" />
      <el-table-column label="邮箱" prop="email" min-width="220" show-overflow-tooltip>
        <template #default="{ row }"><span class="mono text-secondary">{{ row.email }}</span></template>
      </el-table-column>
      <el-table-column label="部门" prop="department" min-width="160">
        <template #default="{ row }">{{ display(row.department) }}</template>
      </el-table-column>
      <el-table-column label="角色" width="160">
        <template #default="{ row }">
          <el-select
            :model-value="primaryRole(row)"
            size="small"
            style="width: 120px"
            @update:model-value="(v: string) => changeRole(row, v as RoleCode)"
          >
            <el-option v-for="(label, code) in ROLE_LABEL" :key="code" :label="label" :value="code" />
          </el-select>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <StatusBadge
            :kind="row.status === 'DISABLED' ? 'neutral-outline' : 'success'"
            :text="row.status === 'DISABLED' ? '已禁用' : '正常'"
          />
        </template>
      </el-table-column>
      <el-table-column label="最近登录" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ timeText(row.lastLoginAt) }}</template>
      </el-table-column>
      <el-table-column v-if="isLocal" label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click="resetPassword(row)">重置密码</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <EmptyState v-if="!loading && !loadError" title="暂无用户" desc="本地账号模式可点击右上角「新建用户」；SSO 模式用户首次登录后自动出现。" />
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

    <el-dialog v-model="createVisible" title="新建用户" width="460px">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="88px">
        <el-form-item label="登录名" prop="username">
          <el-input v-model="createForm.username" placeholder="用于登录，创建后不可修改" autocomplete="off" />
        </el-form-item>
        <el-form-item label="姓名" prop="name">
          <el-input v-model="createForm.name" placeholder="选填，默认取登录名" />
        </el-form-item>
        <el-form-item label="邮箱" prop="email">
          <el-input v-model="createForm.email" placeholder="也支持用邮箱登录" autocomplete="off" />
        </el-form-item>
        <el-form-item label="初始密码" prop="password">
          <el-input v-model="createForm.password" type="password" show-password autocomplete="new-password"
                    placeholder="6-64 位，创建后请通知本人修改" />
        </el-form-item>
        <el-form-item label="角色" prop="role">
          <el-select v-model="createForm.role" style="width: 100%">
            <el-option v-for="(label, code) in ROLE_LABEL" :key="code" :label="label" :value="code" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 单元格一律单行省略，行高整齐（同其他列表页） */
.page :deep(.el-table .cell) {
  white-space: nowrap;
}
</style>
