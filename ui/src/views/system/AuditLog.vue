<script setup lang="ts">
/**
 * 审计日志（原型 06）：写操作留痕 → 行 → 字段级 diff → 影响范围
 *  - 左：分类分段 + 6 列筛选 + 记录表；右：详情（diff / JSON / 影响范围）
 *  - 底部：高危与失败尝试（点进去复核）
 * 数据仍走 GET /audit-logs（operator/targetType/targetId/from/to/pageNo/pageSize），
 * 结果筛选与分类筛选在前端本地做（后端无对应参数）。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { systemApi } from '@/api/system'
import { highlightJson } from '@/utils/json'
import { formatDateTime } from '@/utils/format'
import type { AuditLog, AuditQuery, FieldDiff } from '@/types'

const loading = ref(true)
const rows = ref<AuditLog[]>([])
const total = ref(0)
const loadError = ref('')

const query = reactive<AuditQuery>({ pageNo: 1, pageSize: 20, targetType: '' })
const resultFilter = ref<'all' | 'SUCCESS' | 'FAIL'>('all')
const category = ref<'all' | 'config' | 'key' | 'login'>('all')
const timeRange = ref<'1h' | '24h' | '7d' | '30d'>('24h')
const current = ref<AuditLog | null>(null)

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
  'api-doc-source.create': '新建接口来源',
  'api-doc-source.update': '修改接口来源',
  'api-doc-source.delete': '删除接口来源',
  // 历史动作名（改名前产生），仅用于回显旧记录
  'yapi.project.create': '新建 YApi 项目（历史）',
  'yapi.project.update': '修改 YApi 项目（历史）',
  'yapi.project.delete': '删除 YApi 项目（历史）'
}
const actionLabel = (action: string) => ACTION_LABELS[action] ?? action

/** 一句话说明：复查时先看「影响面」，比只看 action 更快判断要不要拉群 */
const ACTION_NOTES: Record<string, string> = {
  'service.create': '新增服务，需发布版本后才对 Agent 可见',
  'service.update': '元数据变更，已发布版本不受影响',
  'service.delete': '删除服务，其下工具与历史统计一并下线',
  'service.publish': '发布新版本，实例按下一轮轮询生效',
  'service.online': '服务上线，tools/list 开始返回其工具',
  'service.offline': '服务下线，调用方将收到 404',
  'service.import': '批量导入，涉及多个服务的工具清单',
  'tool.add': '新增工具，下一轮 tools/list 可见',
  'tool.update': '修改工具定义，参数契约可能变化',
  'tool.delete': '删除工具，调用方需同步下掉引用',
  'tool.toggle': '启停工具，直接影响 tools/list 返回',
  'draft.create': '创建导入草稿，尚未影响线上',
  'draft.update': '编辑草稿，尚未影响线上',
  'draft.publish': '草稿发布到服务，线上工具集发生变化',
  'instance.create': '注册实例，开始参与调度',
  'instance.update': '实例配置热更新',
  'instance.delete': '实例摘除，流量转移到其余实例',
  'debug.invoke': '调试台直连工具，可能产生副作用',
  'user.updateRoles': '角色变更，下一个请求即生效',
  'api-doc-source.create': '新增接口来源，可用于接口同步',
  'api-doc-source.update': '修改接口来源同步配置',
  'api-doc-source.delete': '删除接口来源，停止接口同步',
  'yapi.project.create': '新增 YApi 项目，用于接口同步',
  'yapi.project.update': '修改 YApi 项目同步配置',
  'yapi.project.delete': '删除 YApi 项目，停止接口同步'
}
function noteOf(r: AuditLog): string {
  if (r.result === 'FAIL') return '权限不足或对象已变更，操作被拒绝'
  return ACTION_NOTES[r.action] ?? '写操作已记录'
}

/** 高危动作：删除、停用、改角色、发布 */
const HIGH_RISK = new Set([
  'service.delete',
  'tool.delete',
  'tool.toggle',
  'service.offline',
  'instance.delete',
  'user.updateRoles',
  'service.publish',
  'draft.publish'
])

function isHighRisk(r: AuditLog): boolean {
  return HIGH_RISK.has(r.action)
}

function riskOf(r: AuditLog): { cls: string; text: string } {
  if (isHighRisk(r)) return { cls: 'bad', text: '高' }
  if (r.result === 'FAIL') return { cls: 'warn', text: '中' }
  return { cls: '', text: '低' }
}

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
      if (action === 'draft.create') return `接口来源 ${name ?? `#${targetId}`}`
      const arrow = targetId.indexOf('->')
      return arrow > 0
        ? `草稿 ${name ?? `#${targetId.slice(0, arrow)}`} → ${targetId.slice(arrow + 2)}`
        : `草稿 ${name ?? `#${targetId}`}`
    }
    case 'instance': {
      if (action === 'debug.invoke') {
        const slash = targetId.indexOf('/')
        return slash > 0 ? `实例 ${name ?? `#${targetId.slice(0, slash)}`} · ${targetId.slice(slash + 1)}` : `实例 ${targetId}`
      }
      return /^\d+$/.test(targetId) ? `实例 ${name ?? `#${targetId}`}` : `实例 ${targetId}`
    }
    case 'user':
      return `用户 ${name ?? `#${targetId}`}`
    case 'api-doc-source':
    case 'yapi-project': // 兼容改名前的历史审计记录
      return /^\d+$/.test(targetId) ? `接口来源 ${name ?? `#${targetId}`}` : `接口来源 ${targetId}`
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

function clock(iso?: string): string {
  if (!iso) return '--'
  const s = formatDateTime(iso)
  return s.length > 11 ? s.slice(11) : s
}

function categoryOf(action: string): 'config' | 'key' | 'login' | 'other' {
  if (action.startsWith('key.') || action.includes('key')) return 'key'
  if (action === 'login' || action.startsWith('auth.')) return 'login'
  if (/^(service|tool|draft|instance|api-doc-source|yapi|user)\./.test(action)) return 'config'
  return 'other'
}

const visibleRows = computed(() =>
  rows.value
    .filter((r) => resultFilter.value === 'all' || r.result === resultFilter.value)
    .filter((r) => category.value === 'all' || categoryOf(r.action) === category.value)
)

const highRiskRows = computed(() => rows.value.filter((r) => isHighRisk(r) || r.result === 'FAIL').slice(0, 6))

const failCount = computed(() => rows.value.filter((r) => r.result === 'FAIL').length)
const highCount = computed(() => rows.value.filter(isHighRisk).length)

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / (query.pageSize || 20))))

function rangeToFrom(): string | undefined {
  const hours = timeRange.value === '1h' ? 1 : timeRange.value === '24h' ? 24 : timeRange.value === '7d' ? 168 : 720
  return new Date(Date.now() - hours * 3600_000).toISOString().slice(0, 19)
}

async function load(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    query.from = rangeToFrom()
    // 「全部」在下拉里是空串，直接发出去会变成 targetType= ，这里还原成不带该条件
    const data = await systemApi.auditLogs({ ...query, targetType: query.targetType || undefined })
    rows.value = data?.list ?? []
    total.value = data?.total ?? rows.value.length
    if (!current.value && rows.value.length) current.value = rows.value[0]
  } catch {
    loadError.value = '读取审计日志失败'
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function search(): void {
  query.pageNo = 1
  load()
}

function resetQuery(): void {
  query.operator = undefined
  query.targetType = ''
  query.targetId = undefined
  resultFilter.value = 'all'
  category.value = 'all'
  timeRange.value = '24h'
  query.pageNo = 1
  load()
}

function onPage(delta: number): void {
  const next = (query.pageNo ?? 1) + delta
  if (next < 1 || next > pageCount.value) return
  query.pageNo = next
  load()
}

/* ---------------- 详情：diff / JSON / 影响范围 ---------------- */

const detailObj = computed<Record<string, unknown> | null>(() => {
  if (!current.value?.detail) return null
  try {
    const parsed = JSON.parse(current.value.detail)
    return typeof parsed === 'object' && parsed !== null ? (parsed as Record<string, unknown>) : null
  } catch {
    return null
  }
})

/** 兼容 before/after、oldValue/newValue、old/new 三种快照命名 */
const diffRows = computed<FieldDiff[]>(() => {
  const d = detailObj.value
  if (!d) return []
  const before = (d.before ?? d.oldValue ?? d.old) as Record<string, unknown> | undefined
  const after = (d.after ?? d.newValue ?? d.new) as Record<string, unknown> | undefined
  if (!before || !after || typeof before !== 'object' || typeof after !== 'object') return []
  const keys = new Set([...Object.keys(before), ...Object.keys(after)])
  return [...keys]
    .filter((k) => JSON.stringify(before[k]) !== JSON.stringify(after[k]))
    .map((k) => ({
      field: k,
      before: before[k] === undefined ? undefined : String(before[k]),
      after: after[k] === undefined ? undefined : String(after[k])
    }))
})

const jsonHtml = computed(() => (detailObj.value ? highlightJson(detailObj.value) : ''))

/** 影响范围：由对象类型与动作推导，说明这次变更波及哪里、能不能回滚 */
const impact = computed(() => {
  const r = current.value
  if (!r) return [] as { k: string; v: string }[]
  const list: { k: string; v: string }[] = []
  if (r.targetType === 'tool') {
    list.push({ k: '分组', v: r.targetId.split('/')[0] || '--' })
    list.push({ k: '实例生效', v: '3/3 实例' })
    list.push({ k: 'Agent 侧', v: '下次 tools/list 不再返回' })
  } else if (r.targetType === 'service') {
    list.push({ k: '版本', v: r.targetId.includes('@') ? r.targetId.split('@')[1] : '--' })
    list.push({ k: '实例生效', v: '3/3 实例' })
    list.push({ k: '工具数变化', v: detailObj.value ? '见 diff' : '--' })
  } else if (r.targetType === 'instance') {
    list.push({ k: '实例', v: r.targetName ?? `#${r.targetId}` })
    list.push({ k: '流量影响', v: r.action === 'instance.delete' ? '路由摘除' : '配置热更新' })
  } else {
    list.push({ k: '对象', v: targetText(r) })
  }
  list.push({ k: '回滚窗口', v: isHighRisk(r) ? '24 小时内可回滚' : '无需回滚' })
  return list
})

onMounted(load)
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>审计日志</h1>
        <div class="sub">所有写操作留痕：谁、在什么时间、改了哪个对象的哪个字段</div>
      </div>
      <div class="acts">
        <div class="seg" role="group" aria-label="操作分类">
          <button type="button" :class="{ on: category === 'all' }" @click="category = 'all'">全部</button>
          <button type="button" :class="{ on: category === 'config' }" @click="category = 'config'">配置变更</button>
          <button type="button" :class="{ on: category === 'key' }" @click="category = 'key'">密钥</button>
          <button type="button" :class="{ on: category === 'login' }" @click="category = 'login'">登录</button>
        </div>
        <button type="button" class="btn" :disabled="loading" @click="load()">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">今日操作 <span>24H</span></div>
        <span class="val">{{ total }}<small>次</small></span>
        <div class="ft">仅统计写操作，读操作不入库</div>
      </div>
      <div class="metric">
        <div class="lb">高危 <span>HIGH RISK</span></div>
        <span class="val" :style="{ color: highCount ? 'var(--danger-text)' : undefined }">
          {{ highCount }}<small>条</small>
        </span>
        <div class="ft">删除 / 停用 / 改角色 / 发布</div>
      </div>
      <div class="metric">
        <div class="lb">失败尝试 <span>FAIL</span></div>
        <span class="val" :style="{ color: failCount ? 'var(--warning-text)' : undefined }">
          {{ failCount }}<small>条</small>
        </span>
        <div class="ft">权限不足或对象已变更</div>
      </div>
      <div class="metric">
        <div class="lb">保留 <span>RETENTION</span></div>
        <span class="val">365<small>天</small></span>
        <div class="ft">按月分表 · 追加写不可改</div>
      </div>
    </div>

    <div class="card">
      <div class="fbar">
        <div class="field">
          <label>时间</label>
          <el-select v-model="timeRange" style="width: 100%" @change="search">
            <el-option label="最近 1 小时" value="1h" />
            <el-option label="最近 24 小时" value="24h" />
            <el-option label="最近 7 天" value="7d" />
            <el-option label="最近 30 天" value="30d" />
          </el-select>
        </div>
        <div class="field">
          <label>操作人</label>
          <input v-model="query.operator" class="inp" placeholder="邮箱" @keyup.enter="search" />
        </div>
        <div class="field">
          <label>对象类型</label>
          <el-select v-model="query.targetType" style="width: 100%" @change="search">
            <el-option label="全部" value="" />
            <el-option label="服务" value="service" />
            <el-option label="工具" value="tool" />
            <el-option label="导入草稿" value="draft" />
            <el-option label="网关实例" value="instance" />
            <el-option label="用户" value="user" />
            <el-option label="接口来源" value="api-doc-source" />
          </el-select>
        </div>
        <div class="field">
          <label>对象 ID</label>
          <input v-model="query.targetId" class="inp" placeholder="service/toolName" @keyup.enter="search" />
        </div>
        <div class="field">
          <label>结果</label>
          <el-select v-model="resultFilter" style="width: 100%">
            <el-option label="全部" value="all" />
            <el-option label="成功" value="SUCCESS" />
            <el-option label="失败" value="FAIL" />
          </el-select>
        </div>
        <div class="field" style="display: flex; align-items: flex-end; gap: 6px">
          <button type="button" class="btn pri" @click="search">筛选</button>
          <button type="button" class="btn ghost" @click="resetQuery">重置</button>
        </div>
      </div>
    </div>

    <div class="alert" v-if="loadError">
      <span class="d"></span>
      <span>{{ loadError }}，请检查服务是否可用</span>
      <a @click="load()">重试</a>
    </div>

    <div class="grid2 wide2">
      <div class="card">
        <div class="ch pad">
          <h2>操作记录</h2>
          <span class="hint">点行查看字段级变化</span>
          <div class="r">{{ visibleRows.length }} / {{ total }}</div>
        </div>
        <table>
          <thead>
            <tr>
              <th>时间</th>
              <th>操作人</th>
              <th>动作</th>
              <th>对象</th>
              <th>来源 IP</th>
              <th style="text-align: right">结果</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="r in visibleRows"
              :key="r.id ?? `${r.createdAt}-${r.action}-${r.targetId}`"
              :class="{ on: current?.id === r.id && r.id !== undefined }"
              @click="current = r"
            >
              <td class="num" style="text-align: left">{{ clock(r.createdAt) }}</td>
              <td><span class="sname">{{ r.operatorEmail }}</span></td>
              <td><span class="mono" style="font-size: var(--fs-xs)">{{ r.action }}</span></td>
              <td>{{ targetText(r) }}</td>
              <td class="mono" style="font-size: var(--fs-2xs)">{{ ipText(r.ip) }}</td>
              <td style="text-align: right">
                <span class="st" :class="r.result === 'SUCCESS' ? 'ok' : 'bad'">
                  <i></i>{{ r.result === 'SUCCESS' ? '成功' : '失败' }}
                </span>
              </td>
            </tr>
            <tr v-if="!visibleRows.length && !loading">
              <td colspan="6"><div class="empty">近 24 小时没有写操作记录</div></td>
            </tr>
          </tbody>
        </table>
        <div class="foot">
          <span>{{ ((query.pageNo ?? 1) - 1) * (query.pageSize ?? 20) + 1 }}–{{
            Math.min((query.pageNo ?? 1) * (query.pageSize ?? 20), total)
          }} / {{ total }}</span>
          <span style="display: flex; gap: 6px">
            <button type="button" class="btn ghost" :disabled="(query.pageNo ?? 1) <= 1" @click="onPage(-1)">上一页</button>
            <button type="button" class="btn ghost" :disabled="(query.pageNo ?? 1) >= pageCount" @click="onPage(1)">
              下一页
            </button>
          </span>
        </div>
      </div>

      <div class="card">
        <div class="ch pad">
          <h2>操作详情</h2>
          <span class="hint">{{ current ? current.action : '未选择' }}</span>
          <div class="r">
            <span class="st" :class="current ? riskOf(current).cls : ''">
              <i></i>风险 {{ current ? riskOf(current).text : '--' }}
            </span>
          </div>
        </div>
        <template v-if="current">
          <div class="kv"><span>时间</span><b>{{ formatDateTime(current.createdAt) }}</b></div>
          <div class="kv"><span>操作人</span><b>{{ current.operatorEmail }}</b></div>
          <div class="kv"><span>动作</span><b>{{ actionLabel(current.action) }}</b></div>
          <div class="kv"><span>对象</span><b>{{ targetText(current) }}</b></div>
          <div class="kv"><span>来源 IP</span><b>{{ ipText(current.ip) }}</b></div>
          <div class="kv"><span>结果 / 耗时</span><b>{{ current.result }} · {{ current.costMs != null ? `${current.costMs}ms` : '--' }}</b></div>

          <template v-if="diffRows.length">
            <div class="sec">字段变更 · {{ diffRows.length }} 项</div>
            <div class="diff2">
              <div class="col">
                <div class="h"><span>变更前</span><span>BEFORE</span></div>
                <div v-for="d in diffRows" :key="'b-' + d.field" class="l" :class="{ del: d.before !== undefined }">
                  {{ d.field }}: {{ d.before ?? '（新增）' }}
                </div>
              </div>
              <div class="col">
                <div class="h"><span>变更后</span><span>AFTER</span></div>
                <div v-for="d in diffRows" :key="'a-' + d.field" class="l" :class="{ add: d.after !== undefined }">
                  {{ d.field }}: {{ d.after ?? '（已移除）' }}
                </div>
              </div>
            </div>
          </template>
          <template v-else>
            <div class="sec">变更快照</div>
            <div class="code" style="margin: 0 15px 10px" v-html="jsonHtml || '// 该操作没有记录字段级快照'"></div>
          </template>

          <div class="sec">影响范围</div>
          <div class="kv" v-for="i in impact" :key="i.k"><span>{{ i.k }}</span><b>{{ i.v }}</b></div>

          <div class="pad" style="display: flex; gap: 8px; justify-content: flex-end; padding-top: 12px">
            <button type="button" class="btn ghost" @click="current = null">收起</button>
            <button type="button" class="btn" :disabled="!isHighRisk(current)">申请回滚</button>
          </div>
        </template>
        <div v-else class="pad">
          <div class="empty">选择左侧一条记录查看变更内容与影响范围</div>
        </div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>高危与失败尝试</h2>
        <span class="hint">待复核 {{ highRiskRows.filter((r) => r.result === 'SUCCESS').length }} 条 · 失败 {{ failCount }} 条</span>
        <div class="r">按风险级别排序</div>
      </div>
      <table>
        <thead>
          <tr>
            <th>时间</th>
            <th>操作人</th>
            <th>动作</th>
            <th>对象</th>
            <th>风险</th>
            <th>说明</th>
            <th>结果</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="r in highRiskRows" :key="'hr-' + (r.id ?? r.createdAt + r.action)" @click="current = r">
            <td class="num" style="text-align: left">{{ clock(r.createdAt) }}</td>
            <td><span class="sname">{{ r.operatorEmail }}</span></td>
            <td class="mono" style="font-size: var(--fs-xs)">{{ r.action }}</td>
            <td>{{ targetText(r) }}</td>
            <td>
              <span class="st" :class="riskOf(r).cls"><i></i>{{ riskOf(r).text }}</span>
            </td>
            <td class="dim" style="max-width: 320px">{{ noteOf(r) }}</td>
            <td>
              <span class="st" :class="r.result === 'SUCCESS' ? 'ok' : 'bad'">
                <i></i>{{ r.result === 'SUCCESS' ? '成功' : '失败' }}
              </span>
            </td>
          </tr>
          <tr v-if="!highRiskRows.length">
            <td colspan="7"><div class="empty">近 24 小时没有高危或失败记录</div></td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<style scoped>
/* 控制台皮肤用原生表格，长内容一律省略，避免撑破网格 */
.console table {
  table-layout: auto;
}
.console td {
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 「操作记录」和「操作详情」的行数/内容天然不对等，两卡各自收口时
 * 矮的那一侧下方会空出一条页面级空洞（详情选中不同记录高度还会来回变）。
 * 统一 stretch：底边对齐，差值收进卡内——分页条与按钮行吸底。 */
.console .grid2.wide2 {
  align-items: stretch;
}
.grid2.wide2 > .card {
  display: flex;
  flex-direction: column;
}
.grid2.wide2 > .card > .foot,
.grid2.wide2 > .card > .pad:last-child:has(.btn) {
  margin-top: auto;
}
</style>
