/** app store：网关实例列表缓存、全局 UI 偏好 */
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { systemApi, type Capabilities } from '@/api/system'
import type { GatewayInstance } from '@/types'

const DENSITY_KEY = 'mcp_admin_table_density'

export const useAppStore = defineStore('app', () => {
  /** 网关实例缓存（调试台/侧栏健康摘要用） */
  const instances = ref<GatewayInstance[]>([])
  const instancesLoaded = ref(false)

  /** 侧栏折叠 */
  const sidebarCollapsed = ref(false)
  /** 表格密度：comfortable | compact（用户级偏好，存 localStorage） */
  const tableDensity = ref<'comfortable' | 'compact'>(
    (localStorage.getItem(DENSITY_KEY) as 'comfortable' | 'compact') || 'comfortable'
  )

  const onlineCount = computed(() => instances.value.filter((i) => i.status === 'ENABLED').length)

  /** 外部依赖可用性（注册中心 / 服务清单存储 / API 文档源）；null 表示尚未探测 */
  const capabilities = ref<Capabilities | null>(null)

  /**
   * 能力是否可用：未探测成功时按可用处理，避免因探测失败误隐藏入口。
   */
  function capabilityAvailable(key: keyof Capabilities): boolean {
    const cap = capabilities.value?.[key]
    return cap ? cap.available : true
  }

  /**
   * AI 是否可用：与其它能力不同，这里默认按不可用处理——探测失败时宁可少显示按钮，
   * 也不要在没配模型的环境里弹出 AI 入口。
   */
  const aiAvailable = computed(() => capabilities.value?.ai?.available === true)

  /** 场景是否开启（toolName / paramDesc），用于逐按钮灰度 */
  function aiSceneEnabled(scene: string): boolean {
    if (!aiAvailable.value) return false
    return (capabilities.value?.ai?.scenes ?? []).includes(scene)
  }

  async function loadCapabilities(force = false) {
    if (capabilities.value && !force) return
    try {
      capabilities.value = await systemApi.capabilities()
    } catch {
      /* 探测失败不影响主流程 */
    }
  }

  async function loadInstances(force = false) {
    if (instancesLoaded.value && !force) return
    try {
      instances.value = await systemApi.instances()
      instancesLoaded.value = true
    } catch {
      /* 列表失败不阻塞主流程 */
    }
  }

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
  }

  function setTableDensity(d: 'comfortable' | 'compact') {
    tableDensity.value = d
    localStorage.setItem(DENSITY_KEY, d)
  }

  return {
    instances,
    instancesLoaded,
    onlineCount,
    capabilities,
    capabilityAvailable,
    aiAvailable,
    aiSceneEnabled,
    loadCapabilities,
    sidebarCollapsed,
    tableDensity,
    loadInstances,
    toggleSidebar,
    setTableDensity
  }
})
