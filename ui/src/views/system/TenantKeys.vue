<script setup lang="ts">
/**
 * 租户与密钥（PRD：租户 / API 密钥 / 分组授权 / 分组限流）。
 *
 * - 租户：名称 + 状态，停用后其全部密钥在网关侧立即失效（401 TENANT_DISABLED）
 * - 密钥：只存 SHA-256 指纹，列表仅展示前缀；明文只在签发/轮换时返回一次
 * - 分组限流：显式覆盖优先，未覆盖时按已授权密钥 rpm 之和下发
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { consoleApi } from '@/api/console'
import { copyText as copyToClipboard } from '@/utils/clipboard'
import { fmtNum } from '@/utils/json'
import type { ApiKeyItem, GroupInfo, IssuedKey, Tenant, TenantPayload, TenantStatus } from '@/types'

const loading = ref(false)
const tenants = ref<Tenant[]>([])
const keys = ref<ApiKeyItem[]>([])
const groups = ref<GroupInfo[]>([])
const keyTenantFilter = ref<'all' | number>('all')

const activeKeyCount = computed(
  () => keys.value.filter((k) => k.status === 'ACTIVE' || k.status === 'ROTATING').length
)
const groupRpmTotal = computed(() => groups.value.reduce((sum, g) => sum + g.effectiveRpm, 0))
const visibleKeys = computed(() =>
  keyTenantFilter.value === 'all' ? keys.value : keys.value.filter((k) => k.tenantId === keyTenantFilter.value)
)

function fmtTime(value?: string | null): string {
  return value ? value.replace('T', ' ').slice(0, 19) : '--'
}

async function load(): Promise<void> {
  loading.value = true
  try {
    const [t, k, g] = await Promise.all([consoleApi.tenants(), consoleApi.apiKeys(), consoleApi.groups()])
    tenants.value = t
    keys.value = k
    groups.value = g
  } catch {
    // 全局拦截器已提示（401/403/5xx）
  } finally {
    loading.value = false
  }
}

/* ---------------- 租户 ---------------- */

const tenantDialog = ref(false)
const tenantSaving = ref(false)
const tenantEditing = ref<Tenant | null>(null)
const tenantForm = reactive<TenantPayload>({ name: '', note: '' })

function openTenantDialog(tenant?: Tenant): void {
  tenantEditing.value = tenant ?? null
  tenantForm.name = tenant?.name ?? ''
  tenantForm.note = tenant?.note ?? ''
  tenantDialog.value = true
}

async function saveTenant(): Promise<void> {
  const name = tenantForm.name.trim()
  if (!name) {
    ElMessage.warning('请填写租户名称')
    return
  }
  tenantSaving.value = true
  try {
    const payload: TenantPayload = { name, note: tenantForm.note?.trim() || undefined }
    if (tenantEditing.value) {
      await consoleApi.updateTenant(tenantEditing.value.id, payload)
      ElMessage.success('租户已更新')
    } else {
      await consoleApi.createTenant(payload)
      ElMessage.success('租户已创建')
    }
    tenantDialog.value = false
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    tenantSaving.value = false
  }
}

async function toggleTenant(tenant: Tenant): Promise<void> {
  const next: TenantStatus = tenant.status === 'ENABLED' ? 'DISABLED' : 'ENABLED'
  if (next === 'DISABLED') {
    try {
      await ElMessageBox.confirm(`停用租户「${tenant.name}」后，其全部 API Key 将立即失效，确认继续？`, '停用租户', {
        type: 'warning'
      })
    } catch {
      return
    }
  }
  try {
    await consoleApi.updateTenantStatus(tenant.id, next)
    ElMessage.success(next === 'ENABLED' ? '租户已启用' : '租户已停用')
    await load()
  } catch {
    // 拦截器已提示
  }
}

async function removeTenant(tenant: Tenant): Promise<void> {
  try {
    await ElMessageBox.confirm(`确认删除租户「${tenant.name}」？存在密钥时需先吊销。`, '删除租户', { type: 'warning' })
  } catch {
    return
  }
  try {
    await consoleApi.deleteTenant(tenant.id)
    ElMessage.success('租户已删除')
    if (keyTenantFilter.value === tenant.id) keyTenantFilter.value = 'all'
    await load()
  } catch {
    // 拦截器已提示
  }
}

/* ---------------- 分组限流 ---------------- */

const groupDialog = ref(false)
const groupSaving = ref(false)
const groupEditing = ref<GroupInfo | null>(null)
const groupRpmInput = ref(60)

function openGroupDialog(group: GroupInfo): void {
  groupEditing.value = group
  groupRpmInput.value = group.effectiveRpm > 0 ? group.effectiveRpm : group.keysRpm
  groupDialog.value = true
}

async function saveGroupLimit(rpm: number | null): Promise<void> {
  if (!groupEditing.value) return
  const value = rpm === null ? null : Math.floor(rpm)
  if (value !== null && value < 1) {
    ElMessage.warning('分组 rpm 至少为 1')
    return
  }
  groupSaving.value = true
  try {
    await consoleApi.updateGroupLimit(groupEditing.value.name, value)
    ElMessage.success(value === null ? '已恢复默认（Σ 密钥 rpm）' : '分组限流已更新，网关将在数秒内生效')
    groupDialog.value = false
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    groupSaving.value = false
  }
}

/* ---------------- 签发 / 轮换 ---------------- */

const issueDialog = ref(false)
const issueSaving = ref(false)
const issueForm = reactive({
  tenantId: undefined as number | undefined,
  name: '',
  rpm: 600,
  expiresInDays: undefined as number | undefined,
  groups: [] as string[],
  note: ''
})

function openIssueDialog(): void {
  issueForm.tenantId = tenants.value[0]?.id
  issueForm.name = ''
  issueForm.rpm = 600
  issueForm.expiresInDays = undefined
  issueForm.groups = groups.value.length ? [groups.value[0].name] : []
  issueForm.note = ''
  issueDialog.value = true
}

async function submitIssue(): Promise<void> {
  if (!issueForm.tenantId) {
    ElMessage.warning('请选择租户')
    return
  }
  const name = issueForm.name.trim()
  if (!name) {
    ElMessage.warning('请填写密钥名称')
    return
  }
  if (!issueForm.groups.length) {
    ElMessage.warning('至少授权一个分组')
    return
  }
  issueSaving.value = true
  try {
    const issuedKey = await consoleApi.issueKey({
      tenantId: issueForm.tenantId,
      name,
      groups: [...issueForm.groups],
      rpm: Math.max(1, Math.floor(issueForm.rpm)),
      expiresInDays: issueForm.expiresInDays ? Math.max(1, Math.floor(issueForm.expiresInDays)) : null,
      note: issueForm.note.trim() || undefined
    })
    issueDialog.value = false
    showIssued(issuedKey)
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    issueSaving.value = false
  }
}

const issued = ref<IssuedKey | null>(null)
const issuedVisible = ref(false)

function showIssued(key: IssuedKey): void {
  issued.value = key
  issuedVisible.value = true
}

async function copyPlaintext(): Promise<void> {
  if (!issued.value) return
  if (await copyToClipboard(issued.value.plaintext)) {
    ElMessage.success('已复制到剪贴板')
  } else {
    ElMessage.warning('浏览器拒绝访问剪贴板，请手动复制')
  }
}

/* ---------------- 密钥授权 / 轮换 / 吊销 ---------------- */

const keyDialog = ref(false)
const keySaving = ref(false)
const keyEditing = ref<ApiKeyItem | null>(null)
const keyGroups = ref<string[]>([])

function openKeyDialog(key: ApiKeyItem): void {
  keyEditing.value = key
  keyGroups.value = [...key.groups]
  keyDialog.value = true
}

async function saveKeyGroups(): Promise<void> {
  if (!keyEditing.value) return
  keySaving.value = true
  try {
    await consoleApi.updateKeyGroups(keyEditing.value.id, { groups: [...keyGroups.value] })
    ElMessage.success('授权已更新，网关将在数秒内生效')
    keyDialog.value = false
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    keySaving.value = false
  }
}

async function rotateKey(key: ApiKeyItem): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `轮换后「${key.prefix}…」进入 24 小时宽限期，之后失效，调用方需更换新 Key。确认继续？`,
      '轮换密钥',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    const issuedKey = await consoleApi.rotateKey(key.id)
    showIssued(issuedKey)
    await load()
  } catch {
    // 拦截器已提示
  }
}

async function revokeKey(key: ApiKeyItem): Promise<void> {
  try {
    await ElMessageBox.confirm(`吊销后「${key.prefix}…」不可恢复，网关将在数秒内拒绝其请求。确认继续？`, '吊销密钥', {
      type: 'warning',
      confirmButtonText: '吊销'
    })
  } catch {
    return
  }
  try {
    await consoleApi.revokeKey(key.id)
    ElMessage.success('密钥已吊销，网关将在数秒内生效')
    await load()
  } catch {
    // 拦截器已提示
  }
}

async function publishAuthz(): Promise<void> {
  try {
    const res = await consoleApi.publishAuthz()
    ElMessage.success(res.published ? '鉴权快照已推送，网关将在数秒内生效' : '未配置 Nacos，快照未推送')
  } catch {
    // 拦截器已提示
  }
}

function keyStatus(key: ApiKeyItem): { cls: string; text: string } {
  if (key.status === 'REVOKED') return { cls: 'bad', text: '已吊销' }
  if (key.status === 'EXPIRED') return { cls: 'warn', text: '已过期' }
  if (key.status === 'ROTATING') return { cls: 'warn', text: '轮换宽限期' }
  return { cls: 'ok', text: '活跃' }
}

onMounted(load)
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>租户与密钥</h1>
        <div class="sub">租户为隔离边界，密钥授权到具体分组；网关按前缀 + SHA-256 指纹在线校验</div>
      </div>
      <div class="acts">
        <button type="button" class="btn" :disabled="loading" @click="load()">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button type="button" class="btn ghost" @click="publishAuthz">推送快照</button>
        <button type="button" class="btn ghost" @click="openTenantDialog()">新建租户</button>
      </div>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">租户 <span>TENANT</span></div>
        <span class="val">{{ tenants.length }}<small>个</small></span>
        <div class="ft">停用即吊销其全部密钥</div>
      </div>
      <div class="metric">
        <div class="lb">可用密钥 <span>API KEY</span></div>
        <span class="val">{{ activeKeyCount }}<small>把</small></span>
        <div class="ft">明文仅在签发 / 轮换时返回一次</div>
      </div>
      <div class="metric">
        <div class="lb">分组总阀 <span>RPM</span></div>
        <span class="val">{{ fmtNum(groupRpmTotal) }}<small>/min</small></span>
        <div class="ft">{{ groups.length }} 个分组参与限流</div>
      </div>
      <div class="metric">
        <div class="lb">密钥上限 <span>RPM</span></div>
        <span class="val">{{ fmtNum(keys.reduce((s, k) => s + k.rpm, 0)) }}<small>/min</small></span>
        <div class="ft">单密钥额度之和</div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>租户</h2>
        <span class="hint">点击行筛选下方密钥</span>
        <div class="r">
          <button v-if="keyTenantFilter !== 'all'" type="button" class="btn ghost" @click="keyTenantFilter = 'all'">
            显示全部
          </button>
        </div>
      </div>
      <table>
        <thead>
          <tr>
            <th>租户</th>
            <th style="text-align: right">密钥</th>
            <th>状态</th>
            <th>创建时间</th>
            <th>备注</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="t in tenants"
            :key="t.id"
            :class="{ on: keyTenantFilter === t.id }"
            @click="keyTenantFilter = keyTenantFilter === t.id ? 'all' : t.id"
          >
            <td><span class="sname">{{ t.name }}</span></td>
            <td class="num">{{ t.keyCount }}</td>
            <td>
              <span class="st" :class="t.status === 'ENABLED' ? 'ok' : 'bad'">
                <i></i>{{ t.status === 'ENABLED' ? '正常' : '已停用' }}
              </span>
            </td>
            <td class="mono">{{ fmtTime(t.createdAt) }}</td>
            <td class="mono">{{ t.note || '--' }}</td>
            <td style="text-align: right; white-space: nowrap" @click.stop>
              <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="openTenantDialog(t)">
                编辑
              </button>
              <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="toggleTenant(t)">
                {{ t.status === 'ENABLED' ? '停用' : '启用' }}
              </button>
              <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="removeTenant(t)">
                删除
              </button>
            </td>
          </tr>
          <tr v-if="!tenants.length">
            <td colspan="6"><div class="empty">还没有租户，先创建一个再签发密钥</div></td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>分组限流</h2>
        <span class="hint">分组总阀对同分组下所有租户共享；留空时按授权密钥额度之和计算</span>
        <div class="r">Redis 固定窗口 · 60s</div>
      </div>
      <table>
        <thead>
          <tr>
            <th>分组</th>
            <th>端点</th>
            <th style="text-align: right">服务数</th>
            <th style="text-align: right">已授权密钥</th>
            <th style="text-align: right">Σ 密钥 rpm</th>
            <th style="text-align: right">生效 rpm</th>
            <th>来源</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="g in groups" :key="g.name">
            <td><span class="sname">{{ g.name }}</span></td>
            <td class="mono">{{ g.endpoint || '--' }}</td>
            <td class="num">{{ g.serviceCount }}</td>
            <td class="num">{{ g.activeKeys }}</td>
            <td class="num">{{ fmtNum(g.keysRpm) }}</td>
            <td class="num">{{ fmtNum(g.effectiveRpm) }}</td>
            <td>
              <span class="chip" :class="g.overridden ? 'ok' : ''">{{ g.overridden ? '显式配置' : '密钥额度之和' }}</span>
            </td>
            <td style="text-align: right">
              <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="openGroupDialog(g)">
                调整
              </button>
            </td>
          </tr>
          <tr v-if="!groups.length">
            <td colspan="8"><div class="empty">服务清单尚未同步或还没有授权分组</div></td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="grid2 wide2">
      <div class="card keys">
        <div class="ch pad">
          <h2>API 密钥</h2>
          <span class="hint">
            {{ keyTenantFilter === 'all' ? '全部租户' : tenants.find((t) => t.id === keyTenantFilter)?.name }}
          </span>
          <div class="r">{{ visibleKeys.length }} 把</div>
        </div>
        <table>
          <thead>
            <tr>
              <th>名称</th>
              <th>租户</th>
              <th>前缀</th>
              <th>授权分组</th>
              <th style="text-align: right">rpm</th>
              <th>最近使用</th>
              <th>到期</th>
              <th>状态</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="k in visibleKeys" :key="k.id">
              <td><span class="sname">{{ k.name }}</span></td>
              <td class="mono">{{ k.tenantName }}</td>
              <td class="mono">{{ k.prefix }}…</td>
              <td>
                <span v-for="g in k.groups" :key="g" class="chip" style="margin-right: 4px">{{ g }}</span>
                <span v-if="!k.groups.length" class="hint">未授权</span>
              </td>
              <td class="num">{{ fmtNum(k.rpm) }}</td>
              <td class="mono">{{ fmtTime(k.lastUsedAt) }}</td>
              <td class="mono">{{ k.expiresAt ? fmtTime(k.expiresAt) : '长期' }}</td>
              <td>
                <span class="st" :class="keyStatus(k).cls"><i></i>{{ keyStatus(k).text }}</span>
              </td>
              <td style="text-align: right; white-space: nowrap">
                <template v-if="k.status === 'ACTIVE' || k.status === 'ROTATING'">
                  <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="openKeyDialog(k)">
                    授权
                  </button>
                  <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="rotateKey(k)">
                    轮换
                  </button>
                  <button type="button" class="btn ghost" style="padding: 2px 6px; font-size: var(--fs-2xs)" @click="revokeKey(k)">
                    吊销
                  </button>
                </template>
                <span v-else class="hint">不可再使用</span>
              </td>
            </tr>
            <tr v-if="!visibleKeys.length">
              <td colspan="9"><div class="empty">该租户下还没有密钥</div></td>
            </tr>
          </tbody>
        </table>
        <div class="note">
          网关只保存 SHA-256 指纹：请求携带 Bearer Key → 展示前缀查表 → 指纹比对 → 分组授权校验。已吊销或不存在的 Key
          统一返回 401，避免被枚举。
        </div>
      </div>

      <div class="card">
        <div class="ch pad">
          <h2>签发密钥</h2>
          <div class="r">仅 Admin</div>
        </div>
        <div class="pad issue-form">
          <div class="field">
            <label>租户</label>
            <el-select v-model="issueForm.tenantId" placeholder="选择租户" style="width: 100%">
              <el-option v-for="t in tenants" :key="t.id" :label="t.name" :value="t.id" />
            </el-select>
          </div>
          <div class="field">
            <label>名称</label>
            <input v-model="issueForm.name" class="inp" placeholder="例如 fin-report-job" />
          </div>
          <div class="field">
            <label>每分钟额度（rpm）</label>
            <input v-model.number="issueForm.rpm" type="number" min="1" class="inp" />
          </div>
          <div class="field">
            <label>有效期（天，留空为长期）</label>
            <input v-model.number="issueForm.expiresInDays" type="number" min="1" class="inp" placeholder="长期有效" />
          </div>
          <div class="field full">
            <label>授权分组</label>
            <el-select v-model="issueForm.groups" multiple placeholder="选择可访问的分组" style="width: 100%">
              <el-option v-for="g in groups" :key="g.name" :label="g.name" :value="g.name" />
            </el-select>
          </div>
          <div class="field">
            <label>备注</label>
            <input v-model="issueForm.note" class="inp" placeholder="可选" />
          </div>
          <button type="button" class="btn pri" :disabled="issueSaving || !tenants.length" @click="submitIssue">
            {{ issueSaving ? '生成中…' : '生成密钥' }}
          </button>
        </div>
      </div>
    </div>

    <el-dialog v-model="tenantDialog" :title="tenantEditing ? '编辑租户' : '新建租户'" width="440px">
      <div class="field" style="margin-bottom: 12px">
        <label>名称</label>
        <input v-model="tenantForm.name" class="inp" placeholder="例如 财务部" />
      </div>
      <div class="field">
        <label>备注</label>
        <input v-model="tenantForm.note" class="inp" placeholder="可选" />
      </div>
      <template #footer>
        <button type="button" class="btn" @click="tenantDialog = false">取消</button>
        <button type="button" class="btn pri" :disabled="tenantSaving" @click="saveTenant">
          {{ tenantSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </el-dialog>

    <el-dialog v-model="groupDialog" title="调整分组限流" width="420px">
      <div class="field">
        <label>分组</label>
        <input class="inp" :value="groupEditing?.name" disabled />
      </div>
      <div class="field" style="margin-top: 12px">
        <label>分组级 rpm（同分组共享）</label>
        <el-input-number v-model="groupRpmInput" :min="1" :max="10000000" style="width: 100%" />
      </div>
      <div class="note" style="margin-top: 10px">
        当前生效 {{ groupEditing?.effectiveRpm ?? 0 }} rpm（Σ 密钥 rpm = {{ groupEditing?.keysRpm ?? 0 }}）。
      </div>
      <template #footer>
        <button type="button" class="btn" @click="groupDialog = false">取消</button>
        <button type="button" class="btn ghost" :disabled="groupSaving" @click="saveGroupLimit(null)">恢复默认</button>
        <button type="button" class="btn pri" :disabled="groupSaving" @click="saveGroupLimit(groupRpmInput)">
          {{ groupSaving ? '保存中…' : '保存并推送' }}
        </button>
      </template>
    </el-dialog>

    <el-dialog v-model="issueDialog" title="签发 API Key" width="480px">
      <div class="field" style="margin-bottom: 12px">
        <label>租户</label>
        <el-select v-model="issueForm.tenantId" style="width: 100%">
          <el-option v-for="t in tenants" :key="t.id" :label="t.name" :value="t.id" />
        </el-select>
      </div>
      <div class="field" style="margin-bottom: 12px">
        <label>名称</label>
        <input v-model="issueForm.name" class="inp" placeholder="例如 fin-report-job" />
      </div>
      <div class="field" style="margin-bottom: 12px">
        <label>每分钟额度（rpm）</label>
        <el-input-number v-model="issueForm.rpm" :min="1" :max="10000000" style="width: 100%" />
      </div>
      <div class="field" style="margin-bottom: 12px">
        <label>有效期（天）</label>
        <el-input-number v-model="issueForm.expiresInDays" :min="1" :max="3650" style="width: 100%" />
        <div class="note">留空表示永久有效</div>
      </div>
      <div class="field">
        <label>授权分组</label>
        <el-select v-model="issueForm.groups" multiple placeholder="选择可访问的分组" style="width: 100%">
          <el-option v-for="g in groups" :key="g.name" :label="g.name" :value="g.name" />
        </el-select>
      </div>
      <template #footer>
        <button type="button" class="btn" @click="issueDialog = false">取消</button>
        <button type="button" class="btn pri" :disabled="issueSaving" @click="submitIssue">
          {{ issueSaving ? '生成中…' : '生成密钥' }}
        </button>
      </template>
    </el-dialog>

    <el-dialog v-model="keyDialog" title="调整密钥授权" width="480px">
      <div class="kv"><span>密钥</span><b>{{ keyEditing?.prefix }}…</b></div>
      <div class="kv"><span>租户</span><b>{{ keyEditing?.tenantName }}</b></div>
      <div class="kv" style="border-bottom: 1px solid var(--border-default)"><span>rpm</span><b>{{ keyEditing?.rpm }}</b></div>
      <div class="field" style="margin-top: 12px">
        <label>授权分组（覆盖式，空 = 全部拒绝）</label>
        <el-select v-model="keyGroups" multiple placeholder="选择可访问的分组" style="width: 100%">
          <el-option v-for="g in groups" :key="g.name" :label="g.name" :value="g.name" />
        </el-select>
      </div>
      <template #footer>
        <button type="button" class="btn" @click="keyDialog = false">取消</button>
        <button type="button" class="btn pri" :disabled="keySaving" @click="saveKeyGroups">
          {{ keySaving ? '保存中…' : '保存并推送' }}
        </button>
      </template>
    </el-dialog>

    <el-dialog v-model="issuedVisible" title="API Key 已生成" width="560px" @closed="issued = null">
      <div class="note">完整密钥只展示这一次，请立即交给调用方并妥善保存；服务端只保留指纹。</div>
      <div class="code" style="margin: 12px 0; word-break: break-all">{{ issued?.plaintext }}</div>
      <div class="kv"><span>名称</span><b>{{ issued?.name }}</b></div>
      <div class="kv"><span>租户</span><b>{{ issued?.tenantName }}</b></div>
      <div class="kv"><span>rpm</span><b>{{ issued?.rpm }}</b></div>
      <div class="kv"><span>到期</span><b>{{ issued?.expiresAt ? fmtTime(issued.expiresAt) : '长期有效' }}</b></div>
      <div class="kv">
        <span>授权分组</span>
        <b>{{ issued?.groups.join('、') || '--' }}</b>
      </div>
      <template #footer>
        <button type="button" class="btn" @click="issuedVisible = false">我已保存</button>
        <button type="button" class="btn pri" @click="copyPlaintext">复制密钥</button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 「API 密钥」与「签发密钥」同处一行，两卡必须等高。
 * console.scss 里 .grid2 是 align-items: start（各按内容高度收口），
 * 密钥少的时候左卡只剩一百多像素，右卡的表单却要撑到几百像素，
 * 于是左卡下方留出断口，看起来像少加载了一块。
 * 这里改成 stretch：差值落在卡内——左卡多出来的高度停在注脚上方（注脚吸底），
 * 有边框和分隔收口，读起来是列表留白，而不是页面空洞。 */
.console .grid2.wide2 {
  align-items: stretch;
}
.card.keys {
  display: flex;
  flex-direction: column;
}
.card.keys .note {
  margin-top: auto;
}

/* 签发表单：430px 一列排 7 个控件会把右卡拉到左卡的 2~3 倍高。
 * 改成两列后高度回落到与左卡同一量级；授权分组要放下多选标签，占整行。 */
.console .pad.issue-form {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 9px 13px;
}
.pad.issue-form .full {
  grid-column: 1 / -1;
}
.pad.issue-form .btn.pri {
  align-self: end;
}
</style>
