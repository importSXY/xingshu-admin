<script setup lang="ts">
/**
 * 租户与密钥（原型 07）：隔离边界 + 凭据生命周期 + 限流副作用
 *  - 租户表：分组隔离、成员/密钥数、配额占用
 *  - 密钥表：前缀、权限、最近使用、到期（完整值不可回显）
 *  - 签发卡：明文只展示一次；安全策略常驻
 *  - 底部：限流与配额事件（429/告警），与租户表当前态互补
 * 后端没有租户/密钥表，接口失败时回退示例数据并标注。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { consoleApi } from '@/api/console'
import { demoIssueKey, demoKeys, demoQuotaEvents, demoTenants } from '@/mocks/console'
import { fmtNum } from '@/utils/json'
import type { ApiKeyItem, KeyScope, QuotaEvent, Tenant } from '@/types'

const loading = ref(false)
const demoMode = ref(false)

const tenants = ref<Tenant[]>([])
const keys = ref<ApiKeyItem[]>([])
const events = ref<QuotaEvent[]>([])

const activeTenant = ref<number | 'all'>('all')

function tenantName(id: number | 'all'): string {
  return id === 'all' ? '' : (tenants.value.find((t) => t.id === id)?.name ?? '')
}

const visibleKeys = computed(() =>
  activeTenant.value === 'all' ? keys.value : keys.value.filter((k) => k.tenantName === tenantName(activeTenant.value))
)

function quotaPct(t: Tenant): number {
  return Math.min(100, Math.round((t.monthlyCalls / Math.max(1, t.quota)) * 100))
}

function quotaTone(t: Tenant): string {
  const p = (t.monthlyCalls / Math.max(1, t.quota)) * 100
  return p >= 80 ? 'warn' : p >= 40 ? 'info' : 'ok'
}

const totalCalls = computed(() => tenants.value.reduce((s, t) => s + t.monthlyCalls, 0))
const totalQuota = computed(() => tenants.value.reduce((s, t) => s + t.quota, 0))
const activeKeyCount = computed(() => keys.value.filter((k) => k.status === 'ACTIVE').length)
const warningCount = computed(() => tenants.value.filter((t) => t.status === 'WARNING').length)
const overallPct = computed(() => (totalQuota.value ? Math.round((totalCalls.value / totalQuota.value) * 100) : 0))

/** 1.77M / 3.3M：指标条上用紧凑量级，避免数字撑破卡片 */
function compact(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(2).replace(/\.?0+$/, '')}M`
  if (n >= 1_000) return `${(n / 1_000).toFixed(1).replace(/\.0$/, '')}K`
  return String(n)
}

const expiringSoon = computed(
  () => keys.value.filter((k) => k.status === 'ACTIVE' && daysTo(k.expiresAt) <= 14 && daysTo(k.expiresAt) >= 0).length
)

function daysTo(date?: string): number {
  if (!date) return Number.POSITIVE_INFINITY
  return Math.ceil((new Date(date).getTime() - Date.now()) / 86400000)
}

function keyTone(k: ApiKeyItem): { cls: string; text: string } {
  if (k.status === 'DISABLED') return { cls: '', text: '已吊销' }
  if (k.status === 'EXPIRED') return { cls: 'warn', text: '已过期' }
  const d = daysTo(k.expiresAt)
  if (d <= 14) return { cls: 'warn', text: `活跃 · ${d} 天后到期` }
  return { cls: 'ok', text: '活跃' }
}

function tenantTone(t: Tenant): { cls: string; text: string } {
  if (t.status === 'DISABLED') return { cls: '', text: '已停用' }
  if (t.status === 'WARNING') return { cls: 'warn', text: '接近阈值' }
  return { cls: 'ok', text: '正常' }
}

async function load(): Promise<void> {
  loading.value = true
  try {
    const [t, k, e] = await Promise.all([consoleApi.tenants(), consoleApi.apiKeys(), consoleApi.quotaEvents()])
    tenants.value = t
    keys.value = k
    events.value = e
    demoMode.value = false
  } catch {
    tenants.value = demoTenants
    keys.value = demoKeys
    events.value = demoQuotaEvents
    demoMode.value = true
  } finally {
    loading.value = false
  }
}

/* ---------------- 签发 ---------------- */

const form = reactive({
  name: '',
  tenantId: 1,
  scope: 'tools:call' as KeyScope,
  days: 90
})

const issued = ref<{ plaintext: string; expiresAt: string; name: string } | null>(null)
const issuing = ref(false)

async function issue(): Promise<void> {
  const name = form.name.trim()
  if (!name) {
    ElMessage.warning('先给密钥起个名字，便于日后审计对账')
    return
  }
  issuing.value = true
  const tenant = tenants.value.find((t) => t.id === form.tenantId)
  try {
    const res = await consoleApi.issueKey({
      name,
      tenantId: form.tenantId,
      scopes: [form.scope],
      expiresInDays: form.days
    })
    issued.value = { plaintext: res.plaintext, expiresAt: res.expiresAt, name: res.name }
  } catch {
    // 接口未上线：本地生成示例明文，只为走通交互
    const expires = new Date(Date.now() + form.days * 86400000).toISOString().slice(0, 10)
    issued.value = { plaintext: demoIssueKey(name), expiresAt: expires, name }
    demoMode.value = true
  } finally {
    issuing.value = false
  }

  if (issued.value && tenant) {
    keys.value = [
      {
        id: Date.now(),
        name: issued.value.name,
        tenantName: tenant.name,
        serverGroup: tenant.serverGroup,
        prefix: issued.value.plaintext.slice(0, 12),
        scopes: [form.scope],
        lastUsedAt: undefined,
        expiresAt: issued.value.expiresAt,
        status: 'ACTIVE'
      },
      ...keys.value
    ]
    form.name = ''
  }
}

async function copyPlaintext(): Promise<void> {
  if (!issued.value) return
  try {
    await navigator.clipboard.writeText(issued.value.plaintext)
    ElMessage.success('已复制，请立刻交给调用方')
  } catch {
    ElMessage.warning('浏览器未授权剪贴板，请手动选中复制')
  }
}

function dismissIssued(): void {
  issued.value = null
}

/* ---------------- 吊销 ---------------- */

async function revoke(k: ApiKeyItem): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `吊销后 ${k.name} 将在 5s 内失去所有实例的调用权限，且不可恢复。确认吊销？`,
      '吊销密钥',
      { type: 'warning', confirmButtonText: '吊销', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await consoleApi.revokeKey(k.id)
    ElMessage.success('已吊销')
  } catch {
    demoMode.value = true
    ElMessage.success('已吊销（示例数据）')
  }
  const target = keys.value.find((x) => x.id === k.id)
  if (target) target.status = 'DISABLED'
}

onMounted(load)
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>租户与密钥</h1>
        <div class="sub">
          租户即隔离边界（绑定虚拟 Server 分组），密钥只在前缀层面可见
          <span v-if="demoMode" class="chip" style="margin-left: 8px">示例数据</span>
        </div>
      </div>
      <div class="acts">
        <button type="button" class="btn" :disabled="loading" @click="load()">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">租户 <span>TENANT</span></div>
        <span class="val">{{ tenants.length }}<small>个</small></span>
        <div class="ft">{{ tenants.reduce((s, t) => s + t.members, 0) }} 名成员 · 分组隔离</div>
      </div>
      <div class="metric">
        <div class="lb">活跃密钥 <span>API KEY</span></div>
        <span class="val">{{ activeKeyCount }}<small>把</small></span>
        <div class="ft">{{ expiringSoon }} 把 14 天内到期</div>
      </div>
      <div class="metric">
        <div class="lb">本月调用 <span>QUOTA</span></div>
        <span class="val">{{ compact(totalCalls) }}<small>次</small></span>
        <div class="ft">配额总量 {{ compact(totalQuota) }} · 占比 {{ overallPct }}%</div>
      </div>
      <div class="metric">
        <div class="lb">配额告警 <span>ALERT</span></div>
        <span class="val" :style="{ color: warningCount ? 'var(--warning-text)' : undefined }">
          {{ warningCount }}<small>个</small>
        </span>
        <div class="ft">超过 60% 告警线即计入</div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>租户</h2>
        <span class="hint">点行只看该租户的密钥</span>
        <div class="r">
          <button v-if="activeTenant !== 'all'" type="button" class="btn ghost" @click="activeTenant = 'all'">
            显示全部
          </button>
        </div>
      </div>
      <table>
        <thead>
          <tr>
            <th>租户</th>
            <th>分组</th>
            <th style="text-align: right">成员</th>
            <th style="text-align: right">密钥</th>
            <th style="text-align: right">本月调用</th>
            <th>配额占用</th>
            <th>状态</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="t in tenants"
            :key="t.id"
            :class="{ on: activeTenant === t.id }"
            @click="activeTenant = activeTenant === t.id ? 'all' : t.id"
          >
            <td><span class="sname">{{ t.name }}</span></td>
            <td class="mono">{{ t.serverGroup }}</td>
            <td class="num">{{ t.members }}</td>
            <td class="num">{{ t.keyCount }}</td>
            <td class="num">{{ fmtNum(t.monthlyCalls) }}</td>
            <td>
              <div class="pbar">
                <div class="t"><i :class="quotaTone(t)" :style="{ width: quotaPct(t) + '%' }"></i></div>
                <span>{{ quotaPct(t) }}%</span>
              </div>
            </td>
            <td>
              <span class="st" :class="tenantTone(t).cls"><i></i>{{ tenantTone(t).text }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div class="grid2 wide2">
      <div class="card">
        <div class="ch pad">
          <h2>API 密钥</h2>
          <span class="hint">{{ activeTenant === 'all' ? '全部租户' : tenantName(activeTenant) }}</span>
          <div class="r">{{ visibleKeys.length }} 把</div>
        </div>
        <table>
          <thead>
            <tr>
              <th>名称</th>
              <th>租户 / 分组</th>
              <th>前缀</th>
              <th>权限</th>
              <th>最近使用</th>
              <th>到期</th>
              <th>状态</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="k in visibleKeys" :key="k.id">
              <td><span class="sname">{{ k.name }}</span></td>
              <td class="mono">{{ k.tenantName }} / {{ k.serverGroup }}</td>
              <td class="mono">{{ k.prefix }}…</td>
              <td>
                <span v-for="s in k.scopes" :key="s" class="chip" style="margin-right: 4px">{{ s }}</span>
              </td>
              <td>{{ k.lastUsedAt || '从未使用' }}</td>
              <td class="mono" :style="{ color: daysTo(k.expiresAt) <= 14 ? 'var(--warning-text)' : undefined }">
                {{ k.expiresAt || '--' }}
              </td>
              <td>
                <span class="st" :class="keyTone(k).cls"><i></i>{{ keyTone(k).text }}</span>
              </td>
              <td style="text-align: right">
                <button
                  v-if="k.status === 'ACTIVE'"
                  type="button"
                  class="btn ghost"
                  style="padding: 2px 6px; font-size: 10px"
                  @click.stop="revoke(k)"
                >
                  吊销
                </button>
              </td>
            </tr>
            <tr v-if="!visibleKeys.length">
              <td colspan="8"><div class="empty">该租户下还没有密钥</div></td>
            </tr>
          </tbody>
        </table>
        <div class="note" style="margin-top: 12px">
          密钥无法跨租户调用：前缀 → SHA-256 指纹 → 租户/分组绑定，网关在 auth 阶段完成校验。
        </div>
      </div>

      <div class="card">
        <div class="ch pad">
          <h2>签发密钥</h2>
          <div class="r">仅 Admin</div>
        </div>
        <div class="pad" style="display: flex; flex-direction: column; gap: 9px">
          <div class="field">
            <label>名称</label>
            <input v-model="form.name" class="inp" placeholder="例如 fin-report-job" />
          </div>
          <div class="field">
            <label>租户 / 分组</label>
            <select v-model.number="form.tenantId" class="inp">
              <option v-for="t in tenants" :key="t.id" :value="t.id">{{ t.name }} · {{ t.serverGroup }}</option>
            </select>
          </div>
          <div class="field">
            <label>权限范围</label>
            <select v-model="form.scope" class="inp">
              <option value="tools:call">tools:call — 仅调用</option>
              <option value="read:only">read:only — 只读查询</option>
              <option value="debug">debug — 含调试台</option>
            </select>
          </div>
          <div class="field">
            <label>有效期</label>
            <select v-model.number="form.days" class="inp">
              <option :value="30">30 天</option>
              <option :value="90">90 天（推荐）</option>
              <option :value="365">365 天</option>
            </select>
          </div>
          <button type="button" class="btn pri" :disabled="issuing" @click="issue">
            {{ issuing ? '生成中…' : '生成密钥' }}
          </button>
        </div>

        <template v-if="issued">
          <div class="sec" style="display: flex; justify-content: space-between; align-items: center">
            <span>一次性明文</span>
            <button type="button" class="btn ghost" style="padding: 0 5px; font-size: 9.5px" @click="dismissIssued">
              关闭
            </button>
          </div>
          <div class="code" style="margin: 0 15px 8px; word-break: break-all">{{ issued.plaintext }}</div>
          <div class="pad" style="display: flex; gap: 8px; align-items: center; padding-top: 0">
            <button type="button" class="btn" @click="copyPlaintext">复制</button>
            <span class="hint">到期 {{ issued.expiresAt }}</span>
          </div>
          <div class="note">// 关闭此卡片后将不再展示完整值，服务端只保留 SHA-256 指纹</div>
        </template>

        <div class="sec">安全策略</div>
        <div class="kv"><span>存储方式</span><b>SHA-256 指纹</b></div>
        <div class="kv"><span>轮换周期</span><b>90 天</b></div>
        <div class="kv"><span>IP 白名单</span><b>未启用</b></div>
        <div class="kv"><span>越权拦截</span><b>1 次（近 24h）</b></div>
        <div class="note">已吊销或不存在的 Key 一律返回 401，不区分「无效」与「已吊销」，避免被枚举。</div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>限流与配额事件</h2>
        <span class="hint">近 24h · 超额后的处置</span>
        <div class="r">429 不重试，按 Retry-After 退避</div>
      </div>
      <table>
        <thead>
          <tr>
            <th>时间</th>
            <th>租户</th>
            <th>触发规则</th>
            <th style="text-align: right">实际 / 阈值</th>
            <th>处置</th>
            <th>结果</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="e in events" :key="e.id">
            <td class="mono">{{ e.at }}</td>
            <td><span class="sname">{{ e.tenantName }}</span></td>
            <td>{{ e.rule }}</td>
            <td class="num">{{ e.threshold }}</td>
            <td>{{ e.action }}</td>
            <td>
              <span
                class="st"
                :class="e.result === 'BLOCKED' ? 'bad' : e.result === 'WARNED' ? 'warn' : 'ok'"
              >
                <i></i>{{ e.result === 'BLOCKED' ? '已限流' : e.result === 'WARNED' ? '已告警' : '正常' }}
              </span>
            </td>
          </tr>
          <tr v-if="!events.length">
            <td colspan="6"><div class="empty">近 24h 没有触发限流或配额告警</div></td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>
