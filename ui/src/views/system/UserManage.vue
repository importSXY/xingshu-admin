<script setup lang="ts">
/**
 * 用户管理（§3.6 / §8：GET /users · POST /users · PUT /users/{id}/roles）
 * local 模式支持管理员开号与重置密码。
 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { systemApi } from '@/api/system'
import { useAuthStore } from '@/stores/auth'
import { display, timeText } from '@/utils/format'
import type { RoleCode, UserInfo } from '@/types'

const auth = useAuthStore()
/** 仅本地账号密码模式需要人工开号 */
const isLocal = computed(() => auth.mode === 'local')

const loading = ref(true)
const rows = ref<UserInfo[]>([])
const keyword = ref('')
const loadError = ref('')

const ROLE_LABEL: Record<RoleCode, string> = { admin: '管理员', developer: '研发', viewer: '只读' }
const ROLE_LIST = Object.keys(ROLE_LABEL) as RoleCode[]
/** 取消确认后重建下拉，让它显示真实角色（el-select 不会自动回退到 model-value） */
const roleRev = ref(0)

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return rows.value
  return rows.value.filter((u) => `${u.name} ${u.email}`.toLowerCase().includes(kw))
})

const adminCount = computed(() => rows.value.filter((u) => primaryRole(u) === 'admin').length)
const disabledCount = computed(() => rows.value.filter((u) => u.status === 'DISABLED').length)

/* ---- 前端分页 ---- */
const pageNo = ref(1)
const pageSize = ref(20)
const paged = computed(() => filtered.value.slice((pageNo.value - 1) * pageSize.value, pageNo.value * pageSize.value))
const totalPages = computed(() => Math.max(1, Math.ceil(filtered.value.length / pageSize.value)))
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
  if (role === from) return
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
    roleRev.value++
    return
  }
  try {
    await systemApi.updateRole(row.id, [role])
    row.roles = [role]
    row.role = role
    ElMessage.success(`已将 ${row.name} 调整为「${ROLE_LABEL[role]}」`)
  } catch {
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

/* ---- 禁用 / 启用用户 ---- */
async function toggleStatus(row: UserInfo) {
  const disabling = row.status !== 'DISABLED'
  try {
    await ElMessageBox.confirm(
      disabling
        ? `禁用「${row.name}」后，该用户将无法登录，已登录会话立即失效，确定吗？`
        : `启用「${row.name}」后，该用户可恢复正常登录，确定吗？`,
      disabling ? '禁用用户' : '启用用户',
      {
        type: disabling ? 'warning' : 'info',
        confirmButtonText: disabling ? '确认禁用' : '确认启用',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }
  const next = disabling ? 'DISABLED' : 'ACTIVE'
  try {
    await systemApi.updateUserStatus(row.id, next)
    row.status = next
    ElMessage.success(disabling ? `已禁用「${row.name}」` : `已启用「${row.name}」`)
  } catch {
    load()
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
  <div class="console">
    <div class="head">
      <div>
        <h1>用户管理</h1>
        <div class="sub">本地账号由管理员开号，此处可调整角色</div>
      </div>
      <div class="acts">
        <input v-model="keyword" class="inp" placeholder="搜索姓名 / 邮箱" style="width: 200px" />
        <button class="btn" type="button" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
        <button v-if="isLocal" v-perm="'admin'" class="btn pri" type="button" @click="openCreate">新建用户</button>
      </div>
    </div>

    <div v-if="loadError" class="alert">
      <span class="d"></span>
      <b>{{ loadError }}</b>
      <em>确认管理服务可访问后重试</em>
      <button class="btn" type="button" @click="load">重试</button>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">用户<span>全部</span></div>
        <div class="val">{{ rows.length }}<small>人</small></div>
        <div class="ft">本地账号模式</div>
      </div>
      <div class="metric">
        <div class="lb">管理员<span>admin</span></div>
        <div class="val">{{ adminCount }}<small>人</small></div>
        <div class="ft">{{ adminCount ? '可管理用户 / 实例 / 全部服务' : '尚无管理员，权限可能无人可授' }}</div>
      </div>
      <div class="metric">
        <div class="lb">已禁用<span>账号</span></div>
        <div class="val">{{ disabledCount }}<small>人</small></div>
        <div class="ft">{{ disabledCount ? '禁用后无法登录，令牌立即失效' : '无禁用账号' }}</div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>账号列表</h2>
        <span class="hint">角色即权限边界 · 调整需二次确认</span>
        <div class="r">
          <span>{{ filtered.length }} 条</span>
          <button v-if="isLocal" v-perm="'admin'" class="btn sm" type="button" @click="openCreate">新建用户</button>
        </div>
      </div>
      <table>
        <thead>
          <tr>
            <th>姓名</th>
            <th>邮箱</th>
            <th>角色</th>
            <th>状态</th>
            <th>最近登录</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in paged" :key="row.id">
            <td class="sname">{{ display(row.name) }}</td>
            <td class="mono dim">{{ row.email }}</td>
            <td>
              <el-select
                v-perm="'admin'"
                :key="`${row.id}-${primaryRole(row)}-${roleRev}`"
                :model-value="primaryRole(row)"
                size="small"
                style="width: 104px"
                @change="(v: string) => changeRole(row, v as RoleCode)"
              >
                <el-option v-for="r in ROLE_LIST" :key="r" :label="ROLE_LABEL[r]" :value="r" />
              </el-select>
            </td>
            <td>
              <span class="st" :class="row.status === 'DISABLED' ? 'dim' : 'ok'">
                <i></i>{{ row.status === 'DISABLED' ? '已禁用' : '正常' }}
              </span>
            </td>
            <td class="dim">{{ timeText(row.lastLoginAt) }}</td>
            <td>
              <div class="row-act txt">
                <button v-if="isLocal && row.hasPassword" v-perm="'admin'" type="button" @click="resetPassword(row)">重置密码</button>
                <button
                  v-if="row.id !== auth.user?.id"
                  v-perm="'admin'"
                  type="button"
                  :class="{ danger: row.status !== 'DISABLED' }"
                  @click="toggleStatus(row)"
                >
                  {{ row.status === 'DISABLED' ? '启用' : '禁用' }}
                </button>
              </div>
            </td>
          </tr>
          <tr v-if="loading && !rows.length">
            <td colspan="6"><div class="empty">正在读取用户列表…</div></td>
          </tr>
          <tr v-else-if="!paged.length">
            <td colspan="6">
              <div class="empty">
                {{ loadError ? '读取失败' : '暂无用户' }}
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <div class="pager">
        <span>第 {{ pageNo }} / {{ totalPages }} 页 · 共 {{ filtered.length }} 人</span>
        <button class="btn sm" type="button" :disabled="pageNo <= 1" @click="pageNo--">上一页</button>
        <button class="btn sm" type="button" :disabled="pageNo >= totalPages" @click="pageNo++">下一页</button>
      </div>
    </div>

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
          <el-input
            v-model="createForm.password"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="6-64 位，创建后请通知本人修改"
          />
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
