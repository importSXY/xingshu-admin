<script setup lang="ts">
/**
 * 工具索引（跨服务聚合）：名称 / 所属服务 / 运行时注册名 / 描述 / 启停
 * 与「服务与工具」同款控制台皮肤；数据仍按服务逐个拉取后本地过滤分页
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { serviceApi } from '@/api/service'
import { toolApi, fromFlatModel } from '@/api/tool'
import { confirmByName } from '@/composables/operation'
import { display } from '@/utils/format'
import { isDescriptionComplete } from '@/utils/tool-description'
import type { ServiceListItem, ToolDefinition, ToolDescriptionParts } from '@/types'

interface ToolRow {
  name: string
  description?: string
  enabled?: boolean
  service: string
  runtimeName?: string
  descriptionParts?: ToolDescriptionParts
}

const router = useRouter()
const loading = ref(true)
const services = ref<ServiceListItem[]>([])
const rows = ref<ToolRow[]>([])
const keyword = ref('')
const serviceFilter = ref('')
const enabledOnly = ref<'all' | 'enabled' | 'disabled'>('all')
const descFilter = ref<'all' | 'incomplete' | 'complete'>('all')
const createTarget = ref('')

const filtered = computed(() =>
  rows.value.filter((r) => {
    const kw = keyword.value.trim().toLowerCase()
    if (kw && !`${r.name} ${r.description ?? ''}`.toLowerCase().includes(kw)) return false
    if (serviceFilter.value && r.service !== serviceFilter.value) return false
    if (enabledOnly.value === 'enabled' && r.enabled === false) return false
    if (enabledOnly.value === 'disabled' && r.enabled !== false) return false
    const complete = isDescriptionComplete(r.descriptionParts)
    if (descFilter.value === 'incomplete' && complete) return false
    if (descFilter.value === 'complete' && !complete) return false
    return true
  })
)

const enabledCount = computed(() => rows.value.filter((r) => r.enabled !== false).length)
const incompleteCount = computed(() => rows.value.filter((r) => !isDescriptionComplete(r.descriptionParts)).length)
const serviceCount = computed(() => new Set(rows.value.map((r) => r.service)).size)

/* ---- 前端分页 ---- */
const pageNo = ref(1)
const pageSize = ref(20)
const paged = computed(() => filtered.value.slice((pageNo.value - 1) * pageSize.value, pageNo.value * pageSize.value))
const totalPages = computed(() => Math.max(1, Math.ceil(filtered.value.length / pageSize.value)))
watch([keyword, serviceFilter, enabledOnly, descFilter], () => (pageNo.value = 1))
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
                runtimeName: `${s.name}_tools_${d.name}`,
                descriptionParts: d.descriptionParts
              }
            })
          )
        } catch {
          /* 单服务失败不阻塞整体 */
        }
      })
    )
    rows.value = all.sort((a, b) => `${a.service}/${a.name}`.localeCompare(`${b.service}/${b.name}`))
  } finally {
    loading.value = false
  }
}
onMounted(load)

function goEditor(row: ToolRow) {
  router.push(`/service/${encodeURIComponent(row.service)}/tool/${encodeURIComponent(row.name)}`)
}

function goService(row: ToolRow) {
  router.push(`/service/${encodeURIComponent(row.service)}`)
}

/** 页头：选择服务后进入该服务的创建工具页 */
function onCreateIn(name: string) {
  createTarget.value = ''
  if (!name) return
  router.push(`/service/${encodeURIComponent(name)}/tool/create`)
}

async function requestToggle(row: ToolRow) {
  const next = row.enabled === false
  try {
    await toolApi.toggle(row.service, row.name, next)
    row.enabled = next
    ElMessage.success(next ? '已启用' : '已停用')
  } catch {
    /* 拦截器已提示 */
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
  <div class="console">
    <div class="head">
      <div>
        <h1>工具</h1>
        <div class="sub">维护各服务的 MCP 工具（Schema / 协议转化模版），运行时按「服务名_tools_工具名」暴露</div>
      </div>
      <div class="acts">
        <input v-model="keyword" class="inp" placeholder="搜索工具名 / 描述" style="width: 180px" />
        <select v-model="serviceFilter" class="inp" style="width: 160px">
          <option value="">服务：全部</option>
          <option v-for="s in services" :key="s.name" :value="s.name">{{ s.name }}</option>
        </select>
        <select v-model="enabledOnly" class="inp" style="width: 120px">
          <option value="all">状态：全部</option>
          <option value="enabled">已启用</option>
          <option value="disabled">已停用</option>
        </select>
        <select v-model="descFilter" class="inp" style="width: 130px" :title="`共 ${incompleteCount} 个工具描述待完善`">
          <option value="all">描述：全部</option>
          <option value="incomplete">描述：待完善</option>
          <option value="complete">描述：已完整</option>
        </select>
        <button class="btn" type="button" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
        <button v-perm="'developer'" class="btn" type="button" @click="router.push('/apidoc')">从接口来源导入</button>
        <select v-model="createTarget" class="inp" style="width: 150px" @change="onCreateIn(createTarget)">
          <option value="">新建工具到服务…</option>
          <option v-for="s in services" :key="s.name" :value="s.name">{{ s.name }}</option>
        </select>
      </div>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">工具<span>全部服务</span></div>
        <div class="val">{{ rows.length }}<small>个</small></div>
        <div class="ft">{{ enabledCount }} 启用 · {{ rows.length - enabledCount }} 停用</div>
      </div>
      <div class="metric">
        <div class="lb">覆盖服务<span>已注册</span></div>
        <div class="val">{{ serviceCount }}<small>个</small></div>
        <div class="ft">Nacos 中共 {{ services.length }} 个服务</div>
      </div>
      <div class="metric">
        <div class="lb">当前筛选<span>结果</span></div>
        <div class="val">{{ filtered.length }}<small>个</small></div>
        <div class="ft">第 {{ pageNo }} / {{ totalPages }} 页</div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>工具索引</h2>
        <span class="hint">点击工具名进入编辑 · 开关即时生效于网关</span>
        <div class="r"><span>{{ filtered.length }} 条</span></div>
      </div>
      <table>
        <thead>
          <tr>
            <th>工具名</th>
            <th>所属服务</th>
            <th>运行时注册名</th>
            <th style="width: 96px">描述状态</th>
            <th>描述</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in paged" :key="`${row.service}/${row.name}`" class="row-click" @click="goEditor(row)">
            <td class="sname">{{ row.name }}</td>
            <td>
              <span class="chip" @click.stop="goService(row)">{{ row.service }}</span>
            </td>
            <td class="mono dim wrap-mono">{{ row.runtimeName || `${row.service}_tools_${row.name}` }}</td>
            <td>
              <span class="desc-state">
                <span class="dot" :class="isDescriptionComplete(row.descriptionParts) ? 'ok' : 'warn'"></span>
                {{ isDescriptionComplete(row.descriptionParts) ? '完整' : '待完善' }}
              </span>
            </td>
            <td class="dim wrap">{{ display(row.description) }}</td>
            <td @click.stop>
              <div class="inline-ctl">
                <button
                  v-perm="'developer'"
                  class="sw"
                  type="button"
                  :class="{ on: row.enabled !== false }"
                  :aria-label="`${row.name} 启停`"
                  @click="requestToggle(row)"
                ></button>
                <span>{{ row.enabled !== false ? '启用' : '停用' }}</span>
              </div>
            </td>
            <td @click.stop>
              <div class="row-act txt">
                <button v-perm="'developer'" type="button" @click="goEditor(row)">编辑</button>
                <button v-perm="'developer'" class="danger" type="button" @click="onDelete(row)">删除</button>
              </div>
            </td>
          </tr>
          <tr v-if="loading && !rows.length">
            <td colspan="7"><div class="empty">正在聚合各服务工具…</div></td>
          </tr>
          <tr v-else-if="!paged.length">
            <td colspan="7">
              <div class="empty">
                {{ rows.length ? '没有匹配的工具' : '还没有工具 · 从接口来源批量导入，或进入服务详情手动创建' }}
                <div v-if="!rows.length" style="margin-top: 10px">
                  <button v-perm="'developer'" class="btn pri" type="button" @click="router.push('/apidoc')">
                    从接口来源导入
                  </button>
                </div>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <div class="pager">
        <span>第 {{ pageNo }} / {{ totalPages }} 页 · 共 {{ filtered.length }} 个</span>
        <button class="btn sm" type="button" :disabled="pageNo <= 1" @click="pageNo--">上一页</button>
        <button class="btn sm" type="button" :disabled="pageNo >= totalPages" @click="pageNo++">下一页</button>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 描述完整度：绿点=四段齐全，黄点=待完善 */
.desc-state {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: var(--fs-xs);
  color: var(--c-muted);
}
.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
}
.dot.ok {
  background: var(--c-ok, #52c41a);
}
.dot.warn {
  background: var(--c-warn, #faad14);
}
</style>
