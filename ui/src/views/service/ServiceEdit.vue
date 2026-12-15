<script setup lang="ts">
/**
 * 服务创建/编辑 3 步向导（§3.1）
 * ① 基本信息 → ② 端点绑定（REF / DIRECT）→ ③ 确认提交
 * 使用 ServiceFormModel（tags 数组），api 层转逗号串
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { serviceApi } from '@/api/service'
import { versionText } from '@/utils/format'
import type { EndpointType, NamingInstance, NamingInstanceStatus } from '@/types'

const route = useRoute()
const router = useRouter()

const isEdit = computed(() => !!route.params.name)
const serviceName = computed(() => String(route.params.name ?? ''))

const step = ref(1)
const saving = ref(false)
const loading = ref(false)

const form = ref({
  name: '',
  description: '',
  /** 对外 MCP 协议（控制台「协议类型」）：mcp-streamable / mcp-sse */
  frontProtocol: 'mcp-streamable',
  /** 版本号只填数字（如 1.0.0），Nacos 展示层会自动加 v 前缀 */
  version: '1.0.0',
  owner: '',
  bizDesc: '',
  tags: [] as string[],
  /** 网关虚拟 MCP Server 分组：default → /mcp，其余 → /mcp/{group}；空 = default */
  serverGroup: ''
})

const endpoint = ref({
  type: 'REF' as EndpointType,
  /** 后端传输协议（控制台「传输协议」）：http/https */
  transportProtocol: 'http',
  /** MCP 导出路径（remoteServerConfig.exportPath），仅 MCP 代理场景需要，HTTP 转 MCP 留空 */
  exportPath: '',
  namespaceId: '',
  groupName: 'DEFAULT_GROUP',
  serviceName: '',
  address: '',
  port: 80
})

/**
 * 导出路径只对「代理已有 MCP 服务」有意义，而新建流程固定是 HTTP 转 MCP，填了也没有消费方。
 * 因此仅在编辑、且存量声明里本来就带 remoteServerConfig.exportPath 时露出这一行，
 * 避免新建时出现一个永远该留空的输入框误导用户。
 */
const exportPathInitiallySet = ref(false)
const showExportPath = computed(() => exportPathInitiallySet.value)

/** 传输协议默认端口：http→80，https→443 */
const defaultPort = (p: string) => (p === 'https' ? 443 : 80)

/* REF 下拉候选：Nacos 命名服务 */
const namingOptions = ref<Array<{ namespaceId: string; groupName: string; serviceName: string }>>([])
const namingLoading = ref(false)
async function searchNaming(keyword: string) {
  namingLoading.value = true
  try {
    // 按当前 group 查询候选：不传 group 时后端固定查 DEFAULT_GROUP，
    // 非默认分组（如 TECH）的存量命名服务会被漏掉并误判成「新命名服务」
    const group =
      endpoint.value.type === 'REF' ? endpoint.value.groupName.trim() || undefined : undefined
    namingOptions.value = await serviceApi.namingServices(keyword, group)
  } catch {
    namingOptions.value = []
  } finally {
    namingLoading.value = false
  }
}

/* REF 后端实例：待注册行 + 已存在实例展示 */
const instances = ref<NamingInstance[]>([])
const existingInstances = ref<NamingInstanceStatus[]>([])
const instancesLoading = ref(false)

/* 切换传输协议时自动匹配默认端口；仅当端口仍是旧协议默认值才跟随，保留用户手改的值 */
watch(
  () => endpoint.value.transportProtocol,
  (now, prev) => {
    if (endpoint.value.port === defaultPort(prev)) endpoint.value.port = defaultPort(now)
    instances.value.forEach((row) => {
      if (row.port === defaultPort(prev)) row.port = defaultPort(now)
    })
  }
)

/**
 * 服务名既不在候选列表里、当前也没有任何已存在实例 → 视为新建命名服务（首个实例注册时自动创建）。
 * 不能只看候选列表：分页截断、group 不一致或列表加载失败时，已有命名服务会被误判为新服务，
 * 进而强制要求重新填实例导致编辑时无法进入下一步。
 */
const isNewNamingService = computed(
  () =>
    endpoint.value.type === 'REF' &&
    !!endpoint.value.serviceName &&
    existingInstances.value.length === 0 &&
    !namingOptions.value.some(
      (o) =>
        o.serviceName === endpoint.value.serviceName &&
        (!o.groupName || o.groupName === (endpoint.value.groupName || 'DEFAULT_GROUP'))
    )
)

async function fetchExistingInstances() {
  if (endpoint.value.type !== 'REF' || !endpoint.value.serviceName) {
    existingInstances.value = []
    return
  }
  instancesLoading.value = true
  try {
    // 直接按当前命名服务查询；不存在的命名服务后端会报错，静默兜底为空列表
    // （不能依赖 isNewNamingService 判断，它依赖异步加载的 namingOptions，存在竞态）
    existingInstances.value = await serviceApi.namingInstances(
      endpoint.value.serviceName,
      endpoint.value.groupName
    )
  } catch {
    existingInstances.value = []
  } finally {
    instancesLoading.value = false
  }
}

function onNamingChange(v: string) {
  const hit = namingOptions.value.find((o) => o.serviceName === v)
  if (hit) {
    endpoint.value.namespaceId = hit.namespaceId
    endpoint.value.groupName = hit.groupName
  }
  fetchExistingInstances()
}

/** 切换 group 后同时刷新实例与命名服务候选，避免沿用旧分组的列表误判 */
function onGroupChange() {
  fetchExistingInstances()
  searchNaming('')
}

function addInstance() {
  instances.value.push({ ip: '', port: defaultPort(endpoint.value.transportProtocol), weight: 1 })
}
function removeInstance(index: number) {
  instances.value.splice(index, 1)
}

/** 实例状态展示：enabled=false 优先于健康检查（下线中的实例不再接流量） */
function instanceTagType(ins: NamingInstanceStatus) {
  if (ins.enabled === false) return 'info'
  return ins.healthy === false ? 'danger' : 'success'
}
function instanceStatusText(ins: NamingInstanceStatus) {
  if (ins.enabled === false) return '已下线'
  return ins.healthy === false ? '不健康' : '健康'
}

/** 注销已存在的 Nacos 实例（需确认），成功后刷新列表 */
const removingInstance = ref('')
async function removeExistingInstance(ins: NamingInstanceStatus) {
  try {
    await ElMessageBox.confirm(
      `确定注销实例 ${ins.ip}:${ins.port} 吗？注销后该实例立即从 Nacos 摘除，不可恢复。`,
      '注销实例',
      { type: 'warning', confirmButtonText: '注销', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  const key = `${ins.ip}:${ins.port}`
  removingInstance.value = key
  try {
    await serviceApi.deleteNamingInstance({
      serviceName: endpoint.value.serviceName,
      groupName: endpoint.value.groupName,
      ip: ins.ip,
      port: ins.port
    })
    // 本地立即摘除：Nacos 实例列表有秒级一致性延迟，删除后立刻刷新会拿到旧数据
    existingInstances.value = existingInstances.value.filter((x) => `${x.ip}:${x.port}` !== key)
    ElMessage.success(`已注销 ${key}`)
    // 延迟对账一次，与服务端最终状态保持一致
    window.setTimeout(() => fetchExistingInstances(), 3000)
  } finally {
    removingInstance.value = ''
  }
}

const instanceRowsInvalid = computed(() =>
  instances.value.some((i) => !i.ip?.trim() || !i.port || i.port < 1 || i.port > 65535)
)
const validInstances = computed(() =>
  instances.value.filter((i) => i.ip?.trim() && i.port >= 1 && i.port <= 65535)
)

/* 编辑态回填 */
onMounted(async () => {
  window.addEventListener('beforeunload', onBeforeUnload)
  if (!isEdit.value) {
    // 新建：先等命名服务列表就绪，保证 isNewNamingService 判断准确
    await searchNaming('')
    takeSnapshot()
    return
  }
  loading.value = true
  try {
    const d = await serviceApi.detail(serviceName.value)
    form.value = {
      name: d.name,
      description: d.description ?? '',
      frontProtocol: d.frontProtocol || 'mcp-streamable',
      // 回填时剥掉 Nacos 自动加的 v 前缀，编辑框只呈现数字版本
      version: stripVersionPrefix(versionText(d.versionDetail)),
      owner: d.binding?.owner ?? '',
      bizDesc: d.binding?.bizDesc ?? '',
      // binding.tags 是逗号串，转数组
      tags: d.binding?.tags ? d.binding.tags.split(',').map((t) => t.trim()).filter(Boolean) : [],
      serverGroup: d.binding?.serverGroup ?? ''
    }
    if (d.endpointSpec) {
      // Nacos 官方结构：endpointSpec = { type, data: {...} }
      const data = d.endpointSpec.data ?? {}
      const existingExportPath = d.remoteServerConfig?.exportPath ?? ''
      exportPathInitiallySet.value = !!existingExportPath
      endpoint.value = {
        type: d.endpointSpec.type,
        transportProtocol:
          data.transportProtocol || (d.protocol === 'https' ? 'https' : 'http'),
        exportPath: existingExportPath,
        namespaceId: data.namespaceId ?? '',
        groupName: data.groupName ?? 'DEFAULT_GROUP',
        serviceName: data.serviceName ?? '',
        address: data.address ?? '',
        port: data.port ? Number(data.port) : 80
      }
    }
    // 回填后再按服务所在 group 拉候选与实例，避免拿 DEFAULT_GROUP 的候选列表做判断
    await Promise.all([searchNaming(''), fetchExistingInstances()])
  } finally {
    loading.value = false
    // 回填完成后记录快照，作为「未保存」判断基线
    takeSnapshot()
  }
})

/** 版本号只保留数字与点；Nacos 展示层自动加 v 前缀，输入侧禁掉 v */
function stripVersionPrefix(v: string) {
  const stripped = v.replace(/^[vV]/, '')
  return /^\d/.test(stripped) ? stripped : '1.0.0'
}
function onVersionInput(v: string) {
  form.value.version = v.replace(/[^0-9.]/g, '')
}

/* ---- 未保存保护 ---- */
const savedSnapshot = ref('')
function takeSnapshot() {
  savedSnapshot.value = JSON.stringify({ form: form.value, endpoint: endpoint.value, instances: instances.value })
}
const dirty = computed(
  () =>
    savedSnapshot.value !== '' &&
    JSON.stringify({ form: form.value, endpoint: endpoint.value, instances: instances.value }) !== savedSnapshot.value
)

function onBeforeUnload(e: BeforeUnloadEvent) {
  if (dirty.value) e.preventDefault()
}
onBeforeUnmount(() => window.removeEventListener('beforeunload', onBeforeUnload))

onBeforeRouteLeave(async () => {
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm('有未保存的修改，离开后将丢失。', '未保存的修改', {
      type: 'warning',
      confirmButtonText: '放弃修改并离开',
      cancelButtonText: '继续填写'
    })
    return true
  } catch {
    return false
  }
})

/* ---- 步骤校验 ---- */
/** 分组名规则与后端 ServiceListPublisher 保持一致：字母/数字开头，字母数字下划线中划线，≤64 */
const groupValid = computed(
  () => !form.value.serverGroup || /^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(form.value.serverGroup)
)
const step1Valid = computed(
  () =>
    /^[a-zA-Z0-9_-]+$/.test(form.value.name) &&
    /^\d+\.\d+\.\d+$/.test(form.value.version) &&
    !!form.value.description?.trim() &&
    groupValid.value
)
const step2Valid = computed(() =>
  endpoint.value.type === 'REF'
    ? !!endpoint.value.serviceName &&
      !!endpoint.value.groupName &&
      !instanceRowsInvalid.value &&
      (!isNewNamingService.value ||
        validInstances.value.length > 0 ||
        existingInstances.value.length > 0)
    : !!endpoint.value.address && endpoint.value.port > 0
)

function next() {
  if (step.value === 1 && !groupValid.value) {
    ElMessage.warning('网关分组仅允许字母/数字/下划线/中划线，以字母或数字开头，最长 64 字符')
    return
  }
  if (step.value === 1 && !step1Valid.value) {
    ElMessage.warning('请完整填写基本信息（名称仅允许字母/数字/下划线/中划线，版本号如 1.0.0，无需 v 前缀）')
    return
  }
  if (step.value === 2 && !step2Valid.value) {
    ElMessage.warning('请完整填写端点绑定信息')
    return
  }
  step.value += 1
}

async function submit() {
  saving.value = true
  try {
    const payload = {
      name: form.value.name.trim(),
      description: form.value.description.trim(),
      // 与 Nacos 控制台一致：protocol=后端传输协议（HTTP 转 MCP），frontProtocol=协议类型
      protocol: endpoint.value.transportProtocol,
      frontProtocol: form.value.frontProtocol,
      version: form.value.version.trim(),
      endpoint: {
        ...endpoint.value,
        instances:
          endpoint.value.type === 'REF' && validInstances.value.length
            ? validInstances.value
            : undefined
      },
      owner: form.value.owner || undefined,
      bizDesc: form.value.bizDesc || undefined,
      tags: form.value.tags.length ? form.value.tags : undefined,
      // 显式回传 default：编辑时清空分组需要把服务从其它端点挪回 /mcp，
      // 若省略该字段后端会沿用旧值，导致无法改回默认组
      serverGroup: form.value.serverGroup.trim() || 'default'
    }
    if (isEdit.value) {
      await serviceApi.update(serviceName.value, payload)
      ElMessage.success('已保存')
    } else {
      await serviceApi.create(payload)
      ElMessage.success('已创建，正在等待网关生效…')
    }
    takeSnapshot()
    router.push(`/service/${encodeURIComponent(payload.name)}`)
  } finally {
    saving.value = false
  }
}

const endpointSummary = computed(() =>
  endpoint.value.type === 'REF'
    ? `REF · ${endpoint.value.namespaceId || 'public'} / ${endpoint.value.groupName} / ${endpoint.value.serviceName}` +
      (isNewNamingService.value ? '（新命名服务，将自动创建）' : '') +
      (validInstances.value.length ? ` · 注册实例 ${validInstances.value.length} 个` : '')
    : `DIRECT · ${endpoint.value.address}:${endpoint.value.port}（仅调试）`
)
</script>

<template>
  <div class="console" v-loading="loading">
    <div class="head">
      <div>
        <div class="crumb-line" style="font-family: var(--font-mono); font-size: var(--fs-2xs); color: var(--c-dim)">
          <a style="cursor: pointer" @click="router.push('/service')">服务管理</a> /
          <a v-if="isEdit" style="cursor: pointer" @click="router.push(`/service/${encodeURIComponent(serviceName)}`)">
            {{ serviceName }}
          </a>
          <span v-else>新建</span>
        </div>
        <h1>{{ isEdit ? `编辑服务 · ${serviceName}` : '创建 MCP 服务' }}</h1>
        <div class="sub">发布 = 写入 Nacos 新版本；上线 = 进入网关服务清单</div>
      </div>
      <div class="acts">
        <button class="btn" type="button" @click="router.back()">返回</button>
      </div>
    </div>

    <div class="card" style="padding: 14px 16px">
      <div class="steps" style="border: 0; padding: 0">
        <div class="step" :class="{ done: step > 1, cur: step === 1 }">
          <div class="sdot">1</div>
          <div>
            <div class="b">基本信息</div>
            <div class="d">服务名 / 描述 / 协议类型 / 版本</div>
          </div>
        </div>
        <div class="step" :class="{ done: step > 2, cur: step === 2 }">
          <div class="sdot">2</div>
          <div>
            <div class="b">端点绑定</div>
            <div class="d">REF 命名服务或 DIRECT 直连</div>
          </div>
        </div>
        <div class="step" :class="{ cur: step === 3 }">
          <div class="sdot">3</div>
          <div>
            <div class="b">确认提交</div>
            <div class="d">核对后写入 Nacos 新版本</div>
          </div>
        </div>
      </div>
    </div>

    <!-- ① 基本信息 -->
    <div v-show="step === 1" class="card step-body" style="padding: 18px 20px">
      <div class="ch" style="padding: 0 0 10px; border: 0">
        <h2>基本信息</h2>
        <span class="hint">服务名创建后不可修改</span>
      </div>
      <el-form label-width="110px" style="max-width: 640px">
        <el-form-item label="服务名称" required>
          <el-input v-model="form.name" :disabled="isEdit" placeholder="order-mcp" />
          <p class="form-tip">仅允许字母、数字、下划线、中划线；将作为网关运行时前缀 {name}_tools_*</p>
        </el-form-item>
        <el-form-item label="描述" required>
          <el-input v-model="form.description" placeholder="订单域工具集" />
        </el-form-item>
        <el-form-item label="协议类型" required>
          <el-radio-group v-model="form.frontProtocol">
            <el-radio value="mcp-streamable">Streamable（MCP-Streamable）</el-radio>
            <el-radio value="mcp-sse">SSE（MCP-SSE）</el-radio>
          </el-radio-group>
          <p class="form-tip">与 Nacos 控制台「协议类型」一致；Stdio 为本地进程模式，本网关场景不适用</p>
        </el-form-item>
        <el-form-item label="版本号" required>
          <el-input
            v-model="form.version"
            placeholder="1.0.0"
            class="mono-input"
            style="width: 200px"
            @input="onVersionInput"
          />
          <p class="form-tip">只填数字与点（如 1.0.0），无需 v 前缀——Nacos 会自动加 v 展示</p>
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="form.owner" placeholder="zhangsan@xingshu.com" />
        </el-form-item>
        <el-form-item label="业务说明">
          <el-input v-model="form.bizDesc" type="textarea" :rows="3" placeholder="服务用途、归属域、上下游" />
        </el-form-item>
        <el-form-item label="标签">
          <!-- 用 el-input-tag：select + allow-create 会带出一个永远空着的下拉面板，
               视觉上是「输入框套输入框」的两层边框，且没有任何候选项可点 -->
          <el-input-tag v-model="form.tags" placeholder="输入后回车添加标签" style="width: 100%" />
          <p class="form-tip">回车添加，点标签上的 × 删除</p>
        </el-form-item>
        <el-form-item label="网关分组">
          <el-input v-model="form.serverGroup" placeholder="default" class="mono-input" style="width: 240px" />
          <p class="form-tip">
            决定客户端从哪个 MCP 端点看到本服务工具：留空或 default → <span class="mono">/mcp</span>，其余 → <span class="mono">/mcp/{分组}</span>
          </p>
          <p v-if="!groupValid" class="form-tip text-warning">
            仅允许字母/数字/下划线/中划线，以字母或数字开头，最长 64 字符
          </p>
        </el-form-item>
      </el-form>
    </div>

    <!-- ② 端点绑定 -->
    <div v-show="step === 2" class="card step-body" style="padding: 18px 20px">
      <div class="ch" style="padding: 0 0 10px; border: 0">
        <h2>端点绑定</h2>
        <span class="hint">REF 走 Nacos 命名服务，DIRECT 仅调试</span>
      </div>
      <el-form label-width="110px" style="max-width: 720px">
        <!-- 远程服务配置（对齐 Nacos 控制台：传输协议 + 导出路径）
             不设「HTTP 转 MCP」开关：本网关固定把 HTTP 服务转成 MCP（等价控制台该开关常开），
             开关写死为 true 且不可操作，只会让人以为可以关掉。 -->
        <el-form-item label="传输协议" required>
          <el-select v-model="endpoint.transportProtocol" style="width: 200px">
            <el-option label="HTTP" value="http" />
            <el-option label="HTTPS" value="https" />
          </el-select>
          <p class="form-tip">
            后端服务的传输协议，写入 endpoint data 的 transportProtocol；本网关固定按 HTTP→MCP 转换
          </p>
        </el-form-item>
        <el-form-item v-if="showExportPath" label="导出路径">
          <el-input v-model="endpoint.exportPath" placeholder="如 /mcp" class="mono-input" style="width: 280px" />
          <p class="form-tip">
            remoteServerConfig.exportPath：后端 MCP Server 暴露端点的路径部分（协议+实例地址在这里拼出完整 URL），
            仅代理已有 MCP 服务时使用
          </p>
        </el-form-item>

        <el-form-item label="绑定方式" required>
          <el-radio-group v-model="endpoint.type">
            <el-radio value="REF">REF · Nacos 命名服务</el-radio>
            <el-radio value="DIRECT">DIRECT · 直连地址（仅调试）</el-radio>
          </el-radio-group>
        </el-form-item>

        <template v-if="endpoint.type === 'REF'">
          <el-form-item label="命名服务" required>
            <el-select
              v-model="endpoint.serviceName"
              filterable
              remote
              allow-create
              default-first-option
              :remote-method="searchNaming"
              :loading="namingLoading"
              placeholder="搜索已有服务，或直接输入新服务名"
              style="width: 100%"
              @change="onNamingChange"
            >
              <el-option
                v-for="o in namingOptions"
                :key="`${o.namespaceId}/${o.groupName}/${o.serviceName}`"
                :label="`${o.serviceName}（${o.namespaceId || 'public'} / ${o.groupName}）`"
                :value="o.serviceName"
              />
            </el-select>
            <p class="form-tip">可直接输入新服务名：提交时随实例一并注册到 Nacos，无需进入 Nacos 控制台</p>
          </el-form-item>
          <el-form-item label="namespace">
            <el-input v-model="endpoint.namespaceId" placeholder="public" class="mono-input" />
          </el-form-item>
          <el-form-item label="group">
            <el-input v-model="endpoint.groupName" placeholder="DEFAULT_GROUP" class="mono-input" @change="onGroupChange" />
          </el-form-item>
          <el-form-item label="后端实例" :required="isNewNamingService">
            <div class="instance-editor" v-loading="instancesLoading">
              <div v-if="isNewNamingService" class="alert info" style="margin-bottom: 10px">
                <span class="d"></span>
                <b>将自动创建该命名服务并注册以下实例</b>
                <em>持久实例，不依赖心跳上报</em>
              </div>
              <div v-if="existingInstances.length" class="existing-instances">
                <span class="existing-label">当前实例：</span>
                <el-tag
                  v-for="ins in existingInstances"
                  :key="`${ins.ip}:${ins.port}`"
                  :type="instanceTagType(ins)"
                  size="small"
                  effect="plain"
                  :closable="removingInstance !== `${ins.ip}:${ins.port}`"
                  @close="removeExistingInstance(ins)"
                >
                  {{ ins.ip }}:{{ ins.port }} · {{ instanceStatusText(ins) }} · 权重 {{ ins.weight ?? 1 }}
                </el-tag>
                <p class="form-tip" style="width: 100%">
                  状态实时取自 Nacos：健康=心跳正常 / 不健康=心跳超时 / 已下线=enabled=false；实例列表不会自动刷新
                </p>
              </div>
              <div v-for="(row, i) in instances" :key="i" class="instance-row">
                <el-input v-model="row.ip" placeholder="IP / 主机" class="mono-input" style="flex: 1" />
                <el-input-number v-model="row.port" :min="1" :max="65535" placeholder="端口" style="width: 130px" />
                <el-input-number v-model="row.weight" :min="0" :max="10000" :step="0.5" placeholder="权重" style="width: 110px" />
                <el-button text type="danger" @click="removeInstance(i)">删除</el-button>
              </div>
              <el-button text type="primary" @click="addInstance">+ 添加实例</el-button>
              <p v-if="isNewNamingService && !instances.length" class="form-tip">新建命名服务至少需要注册一个实例</p>
            </div>
          </el-form-item>
        </template>

        <template v-else>
          <div class="alert" style="margin-bottom: 12px">
            <span class="d"></span>
            <b>DIRECT 端点仅用于调试</b>
            <em>不进入生产流量，正式接入请使用 REF</em>
          </div>
          <el-form-item label="地址" required>
            <el-input v-model="endpoint.address" placeholder="10.0.0.1 / host.example.com" class="mono-input" />
          </el-form-item>
          <el-form-item label="端口" required>
            <el-input-number v-model="endpoint.port" :min="1" :max="65535" />
          </el-form-item>
        </template>
      </el-form>
    </div>

    <!-- ③ 确认提交 -->
    <div v-show="step === 3" class="card step-body" style="padding: 18px 20px">
      <div class="ch" style="padding: 0 0 6px; border: 0">
        <h2>确认提交</h2>
        <span class="hint">提交后写入 Nacos，需等待网关生效</span>
      </div>
      <div class="kv"><span>服务名称</span><b>{{ form.name }}</b></div>
      <div class="kv"><span>描述</span><b class="wrap">{{ form.description || '--' }}</b></div>
      <div class="kv">
        <span>协议类型</span>
        <b>{{ form.frontProtocol === 'mcp-sse' ? 'SSE（MCP-SSE）' : 'Streamable（MCP-Streamable）' }}</b>
      </div>
      <div class="kv">
        <span>传输协议</span>
        <b>
          {{ endpoint.transportProtocol.toUpperCase() }}
          <template v-if="endpoint.exportPath"> · 导出路径 {{ endpoint.exportPath }}</template>
        </b>
      </div>
      <div class="kv"><span>版本号</span><b>v{{ form.version }}</b></div>
      <div class="kv"><span>负责人</span><b>{{ form.owner || '--' }}</b></div>
      <div class="kv">
        <span>网关分组</span>
        <b>{{ form.serverGroup.trim() || 'default' }}</b>
      </div>
      <div class="kv">
        <span>客户端端点</span>
        <b>{{ form.serverGroup.trim() && form.serverGroup.trim() !== 'default' ? `/mcp/${form.serverGroup.trim()}` : '/mcp' }}</b>
      </div>
      <div class="kv"><span>端点</span><b class="wrap">{{ endpointSummary }}</b></div>
    </div>

    <div class="card">
      <div class="ok-line" style="border-top: 0">
        <span class="dim" style="font-size: var(--fs-xs)">
          第 {{ step }} / 3 步 · {{ isEdit ? '保存后立即发布新版本' : '创建后可继续添加工具' }}
        </span>
        <button v-if="step > 1" class="btn" type="button" @click="step -= 1">上一步</button>
        <button v-if="step < 3" class="btn pri" type="button" @click="next">下一步</button>
        <button v-else class="btn pri" type="button" :disabled="saving" @click="submit">
          {{ saving ? '提交中…' : isEdit ? '保存修改' : '创建服务' }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.step-body {
  max-width: none;
  margin: 0;
}

/* el-input-tag 内部生成的是 primary 类型 el-tag，暗色下浅蓝底非常扎眼；
 * 统一成中性灰底，与列表页标签样式一致 */
:deep(.el-input-tag .el-tag) {
  --el-tag-bg-color: var(--bg-subtle);
  --el-tag-border-color: var(--border-default);
  --el-tag-text-color: var(--text-primary);
  --el-tag-hover-color: var(--bg-elevated);
}
.instance-editor {
  width: 100%;
}
.existing-instances {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}
.existing-label {
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.instance-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}
</style>
