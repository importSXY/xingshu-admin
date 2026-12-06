<script setup lang="ts">
/**
 * App Shell（§4.4）：全高贴边侧栏（232px/折叠 64px，内含品牌区）+ 右侧透明顶栏 56px
 *  - 环境徽章：TEST=success 胶囊；PROD=danger 胶囊 + 顶栏 2px 色条
 *  - 当前菜单：accent-subtle 整块药片填充
 *  - 顶栏右侧：明暗主题切换（token 已就绪，chart.ts 监听 html.dark 同步图表配色）
 *  - 侧栏底部：网关健康摘要
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import {
  Box,
  Cpu,
  Upload,
  Aim,
  Odometer,
  Setting,
  Fold,
  Expand,
  ArrowDown,
  UserFilled,
  Monitor,
  Moon,
  Sunny
} from '@/components/icons'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useTheme } from '@/composables/theme'
import { fetchAuthConfig, markLoggedOut } from '@/utils/sso'
import BrandMark from '@/components/BrandMark.vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const app = useAppStore()

interface MenuItem {
  path: string
  title: string
  icon: unknown
  roles?: Array<'admin' | 'developer' | 'viewer'>
  /** 依赖的外部能力（后端 SPI 未配置时隐藏入口） */
  capability?: 'registry' | 'serviceList' | 'apiDoc'
  children?: MenuItem[]
}

const menus: MenuItem[] = [
  { path: '/monitor', title: '仪表盘', icon: Odometer },
  { path: '/service', title: '服务管理', icon: Box },
  { path: '/tool', title: '工具', icon: Cpu },
  { path: '/yapi', title: '接口导入', icon: Upload, roles: ['developer'] },
  { path: '/debug', title: '在线调试', icon: Aim, roles: ['developer'] },
  {
    path: '/system',
    title: '系统管理',
    icon: Setting,
    roles: ['admin'],
    children: [
      { path: '/system/user', title: '用户管理', icon: UserFilled, roles: ['admin'] },
      { path: '/system/audit', title: '审计日志', icon: Monitor, roles: ['admin'] },
      { path: '/system/instance', title: '网关实例', icon: Cpu, roles: ['admin'] }
    ]
  }
]

const visibleMenus = computed(() =>
  menus
    .filter((m) => !m.roles || auth.hasRole(m.roles))
    .filter((m) => !m.capability || app.capabilityAvailable(m.capability))
    .map((m) => ({
      ...m,
      children: m.children?.filter((c) => !c.roles || auth.hasRole(c.roles))
    }))
)

const activePath = computed(() => {
  const p = route.path
  if (p.startsWith('/monitor')) return '/monitor'
  if (p.startsWith('/yapi')) return '/yapi'
  if (p.startsWith('/tool') || p.includes('/tool/')) return '/tool'
  if (p.startsWith('/service')) return '/service'
  if (p.startsWith('/system/user')) return '/system/user'
  if (p.startsWith('/system/audit')) return '/system/audit'
  if (p.startsWith('/system/instance')) return '/system/instance'
  return p
})

const isProd = computed(() => auth.envTag === 'PROD')

/* ---- 一级菜单折叠：组头点击展开/收起；含当前路由的组自动展开 ---- */
const openGroups = ref<Set<string>>(new Set())
const isGroupOpen = (m: MenuItem) => openGroups.value.has(m.path)
const isGroupActive = (m: MenuItem) => !!m.children?.some((c) => c.path === activePath.value)
function openGroup(path: string) {
  if (openGroups.value.has(path)) return
  const s = new Set(openGroups.value)
  s.add(path)
  openGroups.value = s
}
function toggleGroup(m: MenuItem) {
  // 侧栏折叠（仅图标）态：先展开侧栏并展开该组
  if (app.sidebarCollapsed) {
    app.toggleSidebar()
    openGroup(m.path)
    return
  }
  if (isGroupOpen(m)) {
    const s = new Set(openGroups.value)
    s.delete(m.path)
    openGroups.value = s
  } else {
    openGroup(m.path)
  }
}
// 路由进入某组时确保该组展开（含直达子路由、刷新场景）
watch(
  activePath,
  () => {
    const g = visibleMenus.value.find((m) => m.children?.length && isGroupActive(m))
    if (g) openGroup(g.path)
  },
  { immediate: true }
)

/* 明暗主题：状态与持久化在 composables/theme.ts，登录页共用同一份 */
const { isDark, toggleTheme } = useTheme()

/* 窄屏自动折叠侧栏（<1280）：跟随视口变化，而不是只在挂载时判断一次 */
const narrowQuery = window.matchMedia('(max-width: 1279px)')
function syncSidebarForViewport(narrow: boolean) {
  if (narrow && !app.sidebarCollapsed) app.toggleSidebar()
}
function onNarrowChange(e: MediaQueryListEvent) {
  syncSidebarForViewport(e.matches)
}

onMounted(() => {
  auth.ensureConfig().catch(() => {
    /* 模式获取失败不影响页面渲染 */
  })
  app.loadInstances()
  app.loadCapabilities()
  syncSidebarForViewport(narrowQuery.matches)
  narrowQuery.addEventListener('change', onNarrowChange)
})
onBeforeUnmount(() => narrowQuery.removeEventListener('change', onNarrowChange))

const pwdVisible = ref(false)

async function onLogout() {
  const mode = auth.mode
  await auth.logout()
  if (mode === 'sso') {
    markLoggedOut()
    // 跳 CAS 登出，注销 SSO 会话；service 参数在 CAS 开启 followServiceRedirects 时生效
    const cfg = await fetchAuthConfig()
    const back = encodeURIComponent(`${location.origin}/sso/callback`)
    location.href = `${cfg.ssoUrl}/logout?service=${back}`
    return
  }
  if (mode === 'none') {
    // 免认证模式没有会话可清，刷新即可
    location.reload()
    return
  }
  router.replace('/login')
}

const healthText = computed(() => {
  const total = app.instances.length
  const online = app.onlineCount
  if (!total) return '暂无实例'
  return online === total ? '网关正常' : `实例 ${online}/${total}`
})
const healthOk = computed(() => app.instances.length > 0 && app.onlineCount === app.instances.length)
</script>

<template>
  <div class="shell" :class="{ 'is-prod': isProd, collapsed: app.sidebarCollapsed }">
    <!-- 悬浮侧栏：拉通全高的独立面板，品牌区收进面板内（左上角不再悬空） -->
    <aside class="sidebar">
      <div class="sidebar-head">
        <BrandMark :size="28" />
        <template v-if="!app.sidebarCollapsed">
          <div class="brand-text">
            <span class="brand-name">星枢</span>
            <span class="brand-sub">MCP Gateway Console</span>
          </div>
          <span class="env-badge" :class="isProd ? 'env-prod' : 'env-test'">{{ auth.envTag }}</span>
        </template>
      </div>
      <nav class="menu" aria-label="主导航">
          <template v-for="m in visibleMenus" :key="m.path">
            <!-- 含子菜单：一级可折叠 -->
            <div v-if="m.children?.length" class="menu-group" :class="{ open: isGroupOpen(m) }">
              <button
                type="button"
                class="menu-item group-title"
                :class="{ 'is-active-group': isGroupActive(m) }"
                :title="m.title"
                :aria-expanded="isGroupOpen(m)"
                @click="toggleGroup(m)"
              >
                <el-icon><component :is="m.icon" /></el-icon>
                <template v-if="!app.sidebarCollapsed">
                  <span class="group-label">{{ m.title }}</span>
                  <el-icon class="group-arrow"><ArrowDown /></el-icon>
                </template>
              </button>
              <!-- inert：收起态下链接仍在 DOM 里，必须移出 Tab 序列，否则焦点会钻进不可见项 -->
              <div v-if="!app.sidebarCollapsed" class="submenu">
                <div class="submenu-inner" :inert="!isGroupOpen(m)">
                  <router-link
                    v-for="c in m.children"
                    :key="c.path"
                    :to="c.path"
                    class="menu-item sub"
                    :class="{ active: activePath === c.path }"
                    :title="c.title"
                    :aria-current="activePath === c.path ? 'page' : undefined"
                  >
                    <el-icon><component :is="c.icon" /></el-icon>
                    <span>{{ c.title }}</span>
                  </router-link>
                </div>
              </div>
            </div>
            <!-- 单级 -->
            <router-link
              v-else
              :to="m.path"
              class="menu-item"
              :class="{ active: activePath === m.path }"
              :title="m.title"
              :aria-current="activePath === m.path ? 'page' : undefined"
            >
              <el-icon><component :is="m.icon" /></el-icon>
              <span v-if="!app.sidebarCollapsed">{{ m.title }}</span>
            </router-link>
          </template>
        </nav>
        <!-- 侧栏底部：网关健康摘要 -->
        <div class="sidebar-footer">
          <span class="health" :class="{ ok: healthOk }">
            <i class="dot"></i>
            <span v-if="!app.sidebarCollapsed">{{ healthText }}</span>
          </span>
        </div>
    </aside>

    <div class="main">
      <!-- 顶栏 56px：只覆盖内容区，透明浮于画布 -->
      <header class="topbar">
        <button
          type="button"
          class="brand-toggle"
          :aria-label="app.sidebarCollapsed ? '展开侧栏' : '收起侧栏'"
          :aria-expanded="!app.sidebarCollapsed"
          @click="app.toggleSidebar()"
        >
          <el-icon><Expand v-if="app.sidebarCollapsed" /><Fold v-else /></el-icon>
        </button>
        <div class="topbar-right">
          <span class="instance-summary mono">
            <i class="dot" :class="{ ok: healthOk }"></i> 实例 {{ app.onlineCount }}/{{ app.instances.length || '--' }}
          </span>
          <el-tooltip :content="isDark ? '切换到亮色' : '切换到暗色'" placement="bottom">
            <button
              type="button"
              class="theme-toggle"
              :aria-label="isDark ? '切换到亮色主题' : '切换到暗色主题'"
              :aria-pressed="isDark"
              @click="toggleTheme()"
            >
              <el-icon><Sunny v-if="isDark" /><Moon v-else /></el-icon>
            </button>
          </el-tooltip>
          <el-dropdown trigger="click">
            <button type="button" class="user-entry" aria-haspopup="menu" aria-label="用户菜单">
              <el-icon><UserFilled /></el-icon>
              {{ auth.user?.name || auth.user?.email || '--' }}
              <el-icon><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>{{ auth.user?.department || '--' }}</el-dropdown-item>
                <el-dropdown-item disabled>角色：{{ auth.roles.join(', ') || '--' }}</el-dropdown-item>
                <el-dropdown-item v-if="auth.mode === 'local'" divided @click="pwdVisible = true">修改密码</el-dropdown-item>
                <el-dropdown-item :divided="auth.mode !== 'local'" @click="onLogout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <!-- 内容区：表格密度偏好（紧凑档）在布局层统一挂载，element.scss 的 .table-compact 规则由此生效 -->
      <main class="content" :class="{ 'table-compact': app.tableDensity === 'compact' }">
        <RouterView v-slot="{ Component }">
          <transition name="page-fade" mode="out-in">
            <component :is="Component" />
          </transition>
        </RouterView>
      </main>
    </div>
  </div>

  <ChangePasswordDialog v-if="auth.mode === 'local'" v-model="pwdVisible" />
</template>

<style scoped>
.shell {
  height: 100%;
  display: flex;
  position: relative;
  background: var(--bg-canvas);
}
/* PROD 环境：顶栏 2px danger 色条（防误操作） */
.shell.is-prod::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 2px;
  background: var(--danger);
  z-index: 10;
}

/* ===== 顶栏 ===== */
/* 顶栏并入"画布系"：透明无底边线，与悬浮侧栏、浮空卡片同一语言 */
.topbar {
  height: var(--topbar-height);
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 var(--space-6);
  background: transparent;
}
/* 侧栏头部：品牌区与顶栏同高，形成贯穿的顶部视觉横轴 */
.sidebar-head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  height: var(--topbar-height);
  flex-shrink: 0;
  padding: 0 var(--space-4);
  font-weight: 600;
}
.collapsed .sidebar-head {
  justify-content: center;
  padding: 0;
}
.brand-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}
.brand-name {
  font-size: var(--text-base);
  line-height: 1.3;
  letter-spacing: -0.01em;
}
/* 顶栏与菜单里的可点项统一用 <button>：键盘可达、可带 aria-*；样式与原来的 span 保持一致 */
.brand-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: 0;
  border-radius: var(--radius-control);
  background: transparent;
  font-size: 18px;
  cursor: pointer;
  color: var(--text-secondary);
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.brand-toggle:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}
.brand-sub {
  font-size: var(--text-xs);
  font-weight: 500;
  letter-spacing: 0.02em;
  color: var(--text-tertiary);
  white-space: nowrap;
}

.env-badge {
  height: 20px;
  padding: 0 10px;
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  line-height: 20px;
  font-weight: 500;
}
.env-test {
  color: var(--success-text);
  background: var(--success-subtle);
}
.env-prod {
  color: var(--danger-text);
  background: var(--danger-subtle);
}
.topbar-right {
  display: flex;
  align-items: center;
  gap: var(--space-6);
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
.instance-summary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--text-tertiary);
  display: inline-block;
}
.dot.ok {
  background: var(--success);
}
.user-entry {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0;
  border: 0;
  background: transparent;
  font: inherit;
  font-size: var(--text-sm);
  cursor: pointer;
  color: var(--text-primary);
}
.user-entry:hover {
  color: var(--accent-text);
}
/* 明暗主题开关：32px 方形图标按钮，hover 出圆角底 */
.theme-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: 0;
  border-radius: var(--radius-control);
  background: transparent;
  font-size: 17px;
  cursor: pointer;
  color: var(--text-secondary);
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.theme-toggle:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}

/* ===== 右侧主列：顶栏 + 内容 ===== */
.main {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}
/* 侧栏去卡片化：与画布同面、贴边，只用一根发丝线立界。
 * 结构靠留白与字重分区，不再用"悬浮面板"的边框 + 投影。 */
.sidebar {
  width: var(--sidebar-width);
  flex-shrink: 0;
  background: var(--bg-canvas);
  border-right: 1px solid var(--border-default);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition: width var(--duration-page) var(--ease-out-expo);
}
.collapsed .sidebar {
  width: var(--sidebar-width-collapsed);
}
.menu {
  flex: 1;
  padding: var(--space-3) 0;
  overflow-y: auto;
}
.menu-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: var(--space-3);
  width: calc(100% - var(--space-2) * 2); /* button 复位：与 a 同宽 */
  height: 38px;
  padding: 0 var(--space-3);
  margin: 1px var(--space-2);
  border: 0;
  border-radius: var(--radius-control);
  background: transparent;
  font: inherit;
  font-size: var(--text-base); /* 导航比正文更重：15px，缩到 13px 会显得字形发虚 */
  text-align: left;
  color: var(--text-secondary);
  white-space: nowrap;
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.menu-item .el-icon {
  font-size: 17px;
}
.menu-item:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}
/* 当前项：纯色块标记，无高光无投影；选中靠"底 + 字重 + 字色"三件事同时发生 */
.menu-item.active {
  background: var(--accent-subtle);
  color: var(--accent-text);
  font-weight: 600;
}
.menu-item.sub {
  padding-left: var(--space-8);
}
.group-title {
  cursor: pointer;
  font-weight: 500;
  color: var(--text-tertiary);
}
.group-title:hover {
  color: var(--text-primary);
}
/* 组内当前路由时，组头轻提示（不强填充，避免与子项高亮打架） */
.group-title.is-active-group {
  color: var(--accent-text);
}
.group-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.group-arrow {
  font-size: 12px;
  color: var(--text-tertiary);
  transition: transform var(--duration-hover) var(--ease-out-expo);
}
.menu-group.open .group-arrow {
  transform: rotate(180deg);
}
/* 子菜单展开/收起动画：grid 0fr→1fr，无需量高 */
.submenu {
  display: grid;
  grid-template-rows: 0fr;
  transition: grid-template-rows 0.28s var(--ease-out-expo);
}
.menu-group.open .submenu {
  grid-template-rows: 1fr;
}
.submenu-inner {
  min-height: 0;
  overflow: hidden;
}
.sidebar-footer {
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--border-default);
  font-size: var(--text-xs);
  color: var(--text-secondary);
}
/* 侧栏底部是状态摘要，不是告警位：正常用 success，未知/降级用三级灰。
 * 默认套 warning 黄会让"网关正常"看起来像黄色警告。 */
.health {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-tertiary);
}
.health.ok {
  color: var(--success-text);
}
.health .dot {
  background: currentColor;
}

.content {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  background: var(--bg-canvas);
}
</style>
