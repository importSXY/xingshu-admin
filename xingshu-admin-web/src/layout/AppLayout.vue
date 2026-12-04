<script setup lang="ts">
/**
 * App Shell（§4.4）：全高悬浮侧栏（232px/折叠 64px，内含品牌区）+ 右侧透明顶栏 56px
 *  - 环境徽章：TEST=success 胶囊；PROD=danger 胶囊 + 顶栏 2px 色条
 *  - 当前菜单：accent-subtle 整块药片填充
 *  - 顶栏右侧：明暗主题切换（token 已就绪，chart.ts 监听 html.dark 同步图表配色）
 *  - 侧栏底部：网关健康摘要
 */
import { computed, onMounted, ref, watch } from 'vue'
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
} from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { fetchAuthConfig, markLoggedOut } from '@/utils/sso'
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
  { path: '/yapi', title: 'YApi 导入', icon: Upload, roles: ['developer'], capability: 'apiDoc' },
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

/* 明暗主题：token 全套就绪（tokens.css html.dark），此处仅做切换 + localStorage 持久化 */
const THEME_KEY = 'ui-theme'
const isDark = ref(false)
function applyTheme(dark: boolean) {
  isDark.value = dark
  document.documentElement.classList.toggle('dark', dark)
  localStorage.setItem(THEME_KEY, dark ? 'dark' : 'light')
}
onMounted(() => {
  const saved = localStorage.getItem(THEME_KEY)
  if (saved) applyTheme(saved === 'dark')
})

onMounted(() => {
  auth.ensureConfig().catch(() => {
    /* 模式获取失败不影响页面渲染 */
  })
  app.loadInstances()
  app.loadCapabilities()
  // 小屏自动折叠侧栏（§4.9：<1280 自动折叠）
  if (window.innerWidth < 1280 && !app.sidebarCollapsed) app.toggleSidebar()
})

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
        <span class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <rect x="9" y="9" width="6" height="6" rx="1.5" />
            <rect x="2.5" y="2.5" width="4" height="4" rx="1" />
            <rect x="17.5" y="2.5" width="4" height="4" rx="1" />
            <rect x="2.5" y="17.5" width="4" height="4" rx="1" />
            <rect x="17.5" y="17.5" width="4" height="4" rx="1" />
            <path d="M6.6 6.6 9.2 9.2M17.4 6.6l-2.6 2.6M6.6 17.4l2.6-2.6M17.4 17.4l-2.6-2.6" />
          </svg>
        </span>
        <template v-if="!app.sidebarCollapsed">
          <div class="brand-text">
            <span class="brand-name">星枢</span>
            <span class="brand-sub">MCP Gateway Console</span>
          </div>
          <span class="env-badge" :class="isProd ? 'env-prod' : 'env-test'">{{ auth.envTag }}</span>
        </template>
      </div>
      <nav class="menu">
          <template v-for="m in visibleMenus" :key="m.path">
            <!-- 含子菜单：一级可折叠 -->
            <div v-if="m.children?.length" class="menu-group" :class="{ open: isGroupOpen(m) }">
              <div
                class="menu-item group-title"
                :class="{ 'is-active-group': isGroupActive(m) }"
                :title="m.title"
                @click="toggleGroup(m)"
              >
                <el-icon><component :is="m.icon" /></el-icon>
                <template v-if="!app.sidebarCollapsed">
                  <span class="group-label">{{ m.title }}</span>
                  <el-icon class="group-arrow"><ArrowDown /></el-icon>
                </template>
              </div>
              <div v-if="!app.sidebarCollapsed" class="submenu">
                <div class="submenu-inner">
                  <router-link
                    v-for="c in m.children"
                    :key="c.path"
                    :to="c.path"
                    class="menu-item sub"
                    :class="{ active: activePath === c.path }"
                    :title="c.title"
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
        <el-icon class="brand-toggle" @click="app.toggleSidebar()">
          <Expand v-if="app.sidebarCollapsed" />
          <Fold v-else />
        </el-icon>
        <div class="topbar-right">
          <span class="instance-summary mono">
            <i class="dot" :class="{ ok: healthOk }"></i> 实例 {{ app.onlineCount }}/{{ app.instances.length || '--' }}
          </span>
          <el-tooltip :content="isDark ? '切换到亮色' : '切换到暗色'" placement="bottom">
            <span class="theme-toggle" @click="applyTheme(!isDark)">
              <el-icon><Sunny v-if="isDark" /><Moon v-else /></el-icon>
            </span>
          </el-tooltip>
          <el-dropdown trigger="click">
            <span class="user-entry">
              <el-icon><UserFilled /></el-icon>
              {{ auth.user?.name || auth.user?.email || '--' }}
              <el-icon><ArrowDown /></el-icon>
            </span>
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
  font-size: var(--text-sm);
  line-height: 1.3;
}
.brand-toggle {
  cursor: pointer;
  color: var(--text-secondary);
}
.brand-toggle:hover {
  color: var(--text-primary);
}
.brand-sub {
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.04em;
  color: var(--text-tertiary);
  white-space: nowrap;
}
/* 品牌色块：全站第一个显性色锚点 */
.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--radius-card);
  color: var(--accent-fg);
  background: linear-gradient(135deg, var(--accent), var(--accent-hover));
  box-shadow:
    inset 0 1px 0 rgb(255 255 255 / 20%),
    0 2px 6px color-mix(in oklch, var(--accent) 40%, transparent);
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
  color: var(--success);
  background: var(--success-subtle);
}
.env-prod {
  color: var(--danger);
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
  cursor: pointer;
  color: var(--text-primary);
}
/* 明暗主题开关：32px 方形图标按钮，hover 出圆角底 */
.theme-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: var(--radius-control);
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
/* 悬浮侧栏：左/上/下留白浮于画布之上，圆角 + 卡片阴影，替代原贴边分隔线 */
.sidebar {
  width: var(--sidebar-width);
  flex-shrink: 0;
  margin: var(--space-3); /* 四周对称留白，"悬浮面板"语义完整 */
  background: var(--bg-elevated);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-card);
  box-shadow: var(--shadow-card);
  display: flex;
  flex-direction: column;
  overflow: hidden; /* 圆角裁切内部 footer 分隔线 */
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
  height: 42px;
  padding: 0 var(--space-4);
  margin: 3px var(--space-3);
  border-radius: 10px;
  color: var(--text-secondary);
  font-size: var(--text-sm);
  white-space: nowrap;
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo),
    box-shadow var(--duration-hover) var(--ease-out-expo);
}
.menu-item .el-icon {
  font-size: 16px;
}
.menu-item:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}
/* 当前项：整块药片填充（accent-subtle 底 + 顶部内嵌高光 + 轻投影），替代原 2px 指示条 */
.menu-item.active {
  background: var(--accent-subtle);
  color: var(--accent);
  font-weight: 600;
  box-shadow:
    inset 0 1px 0 rgb(255 255 255 / 65%),
    0 1px 3px color-mix(in oklch, var(--accent) 18%, transparent);
}
html.dark .menu-item.active {
  box-shadow:
    inset 0 1px 0 rgb(255 255 255 / 8%),
    0 2px 6px rgb(0 0 0 / 40%);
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
  color: var(--accent);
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
  padding: var(--space-4);
  border-top: 1px solid var(--border-default);
  font-size: var(--text-sm);
  color: var(--text-secondary);
}
.health {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--warning);
}
.health.ok {
  color: var(--success);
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
