<script setup lang="ts">
/**
 * App Shell（对齐 design-demos/system 原型）
 *  - 侧栏 200px 定宽：品牌区 + 分组导航（观测/配置/运维/系统）+ 网关健康摘要
 *  - 顶栏 52px：面包屑 + 实时标识 + 环境徽章 + 用户菜单（保留明暗切换）
 *  - 内容区 18/22/26 内边距，交给各页 .console 组织内部栅格
 *  - 不复用原型里的 <aside>/<nav>/<main> 语义标签层级：这里 aside 与 nav 都在 shell 内，
 *    保持与原实现一致的键盘可达性（router-link + aria-current）
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import {
  Aim,
  Box,
  Collection,
  Cpu,
  DataLine,
  InfoFilled,
  Lock,
  Monitor,
  Odometer,
  Upload,
  UserFilled,
  ArrowDown,
  Moon,
  Sunny
} from '@/components/icons'
import { useAuthStore } from '@/stores/auth'
import { useAppStore } from '@/stores/app'
import { useTheme } from '@/composables/theme'
import BrandMark from '@/components/BrandMark.vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const app = useAppStore()
/** 仅本地模式且当前账号设置了本地密码时，才展示修改密码入口 */
const canChangePassword = computed(() => auth.mode === 'local' && auth.user?.hasPassword === true)

type Role = 'admin' | 'developer' | 'viewer'

interface NavItem {
  path: string
  title: string
  icon: unknown
  roles?: Role[]
  /** 外部能力未配置时隐藏 */
  capability?: 'registry' | 'serviceList' | 'apiDoc'
  /** 右侧计数（仅展示有真实数据来源的项） */
  count?: () => number | string
}

interface NavSection {
  label: string
  items: NavItem[]
}

const sections: NavSection[] = [
  {
    label: '观测',
    items: [
      { path: '/monitor', title: '仪表盘', icon: Odometer },
      { path: '/calls', title: '调用日志', icon: DataLine }
    ]
  },
  {
    label: '配置',
    items: [
      { path: '/service', title: '服务管理', icon: Box },
      { path: '/tool', title: '工具', icon: Collection },
      { path: '/apidoc', title: '接口导入', icon: Upload, roles: ['developer'] }
    ]
  },
  {
    label: '运维',
    items: [
      {
        path: '/system/instance',
        title: '网关实例',
        icon: Cpu,
        roles: ['admin'],
        count: () => app.instances.length || ''
      },
      { path: '/debug', title: '在线调试', icon: Aim, roles: ['developer'] }
    ]
  },
  {
    label: '系统',
    items: [
      { path: '/system/tenant', title: '租户与密钥', icon: Lock, roles: ['admin'] },
      { path: '/system/audit', title: '审计日志', icon: Monitor, roles: ['admin'] },
      { path: '/system/user', title: '用户管理', icon: UserFilled, roles: ['admin'] },
      { path: '/system/auth', title: '登录与认证', icon: Lock, roles: ['admin'] }
    ]
  },
  {
    // 手册不属于任何业务环节，单独成组放最末，避免被误读成「配置」的一项
    label: '帮助',
    items: [{ path: '/help', title: '操作手册', icon: InfoFilled }]
  }
]

const visibleSections = computed(() =>
  sections
    .map((s) => ({
      label: s.label,
      items: s.items
        .filter((m) => !m.roles || auth.hasRole(m.roles))
        .filter((m) => !m.capability || app.capabilityAvailable(m.capability))
    }))
    .filter((s) => s.items.length > 0)
)

const activePath = computed(() => {
  const p = route.path
  if (p.startsWith('/monitor')) return '/monitor'
  if (p.startsWith('/calls')) return '/calls'
  if (p.startsWith('/apidoc')) return '/apidoc'
  if (p.startsWith('/tool') || p.includes('/tool/')) return '/tool'
  if (p.startsWith('/service')) return '/service'
  if (p.startsWith('/debug')) return '/debug'
  if (p.startsWith('/system/user')) return '/system/user'
  if (p.startsWith('/system/audit')) return '/system/audit'
  if (p.startsWith('/system/tenant')) return '/system/tenant'
  if (p.startsWith('/system/instance')) return '/system/instance'
  if (p.startsWith('/system/auth')) return '/system/auth'
  return p
})

/** 当前页所属分区，用于面包屑「观测 / 仪表盘」 */
const currentSection = computed(
  () => visibleSections.value.find((s) => s.items.some((i) => i.path === activePath.value))?.label ?? '星枢'
)
const pageTitle = computed(() => (route.meta.title as string) || '')

const isProd = computed(() => auth.envTag === 'PROD')

const { isDark, toggleTheme } = useTheme()

/** 窄屏侧栏收成图标轨：只有这时文字不可见，才需要悬浮提示补语义 */
const rail = ref(false)
const railQuery = window.matchMedia('(max-width: 1080px)')
function syncRail() {
  rail.value = railQuery.matches
}
syncRail()
railQuery.addEventListener('change', syncRail)
onBeforeUnmount(() => railQuery.removeEventListener('change', syncRail))

const healthOk = computed(() => app.instances.length > 0 && app.onlineCount === app.instances.length)
const healthText = computed(() => {
  const total = app.instances.length
  if (!total) return '暂无实例'
  return app.onlineCount === total ? `全部正常` : `${app.onlineCount}/${total} 在线`
})

/** 健康条：每个实例一格，绿灯=在线，暗红=离线 */
const healthSegments = computed(() =>
  app.instances.map((i) => (i.status === 'ENABLED' ? 'ok' : 'bad'))
)

onMounted(() => {
  auth.ensureConfig().catch(() => {
    /* 模式获取失败不影响页面渲染 */
  })
  app.loadInstances()
  app.loadCapabilities()
})

const pwdVisible = ref(false)

async function onLogout() {
  await auth.logout()
  if (auth.mode === 'none') {
    location.reload()
    return
  }
  router.replace('/login')
}

const initials = computed(() => {
  const n = auth.user?.name || auth.user?.email || '星'
  return n.slice(0, 1).toUpperCase()
})
</script>

<template>
  <div class="shell" :class="{ 'is-prod': isProd }">
    <aside class="side">
      <div class="brand">
        <BrandMark :size="26" />
        <div class="brand-text">
          <b>星枢</b>
          <small>MCP GATEWAY</small>
        </div>
      </div>

      <nav class="nav" aria-label="主导航">
        <template v-for="s in visibleSections" :key="s.label">
          <p class="nav-sec">{{ s.label }}</p>
          <router-link
            v-for="m in s.items"
            :key="m.path"
            :to="m.path"
            class="nav-i"
            :class="{ on: activePath === m.path }"
            v-tip="rail ? m.title : undefined"
            :aria-label="rail ? m.title : undefined"
            :aria-current="activePath === m.path ? 'page' : undefined"
          >
            <el-icon class="nav-ico"><component :is="m.icon" /></el-icon>
            <span class="nav-lb">{{ m.title }}</span>
            <span v-if="m.count?.()" class="nav-n">{{ m.count?.() }}</span>
          </router-link>
        </template>
      </nav>

      <div class="side-foot">
        <div class="row">
          <span>网关健康</span>
          <b :class="{ ok: healthOk }">{{ healthText }}</b>
        </div>
        <div class="bar">
          <i v-for="(s, idx) in healthSegments" :key="idx" :class="s"></i>
          <i v-if="!healthSegments.length" class="none"></i>
        </div>
        <small>{{ app.instances.length || '--' }} 个实例 · 10s 刷新</small>
      </div>
    </aside>

    <div class="main">
      <header class="top">
        <div class="crumb">
          {{ currentSection }} <span class="sep">/</span> <b>{{ pageTitle }}</b>
        </div>
        <div class="live"><i></i>实时 · 10s</div>
        <span class="env" :class="isProd ? 'prod' : 'test'"><i></i>{{ auth.envTag }}</span>
        <span class="div"></span>
        <el-tooltip :content="isDark ? '切换到亮色' : '切换到暗色'" placement="bottom">
          <button
            type="button"
            class="icon-btn"
            :aria-label="isDark ? '切换到亮色主题' : '切换到暗色主题'"
            :aria-pressed="isDark"
            @click="toggleTheme()"
          >
            <el-icon><Sunny v-if="isDark" /><Moon v-else /></el-icon>
          </button>
        </el-tooltip>
        <!-- 次入口：任何页面一键到手册；手册页自身用 hash 定位章节 -->
        <el-tooltip content="操作手册" placement="bottom">
          <button type="button" class="icon-btn" aria-label="打开操作手册" @click="router.push('/help')">
            <el-icon><InfoFilled /></el-icon>
          </button>
        </el-tooltip>
        <el-dropdown trigger="click">
          <button type="button" class="user-entry" aria-haspopup="menu" aria-label="用户菜单">
            <span class="avatar">{{ initials }}</span>
            <span class="who">{{ auth.user?.name || auth.user?.email || '--' }}</span>
            <el-icon class="caret"><ArrowDown /></el-icon>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>角色：{{ auth.roles.join(', ') || '--' }}</el-dropdown-item>
              <el-dropdown-item v-if="canChangePassword" divided @click="pwdVisible = true">修改密码</el-dropdown-item>
              <el-dropdown-item :divided="!canChangePassword" @click="onLogout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </header>

      <!-- 表格密度偏好（紧凑档）在布局层统一挂载，element.scss 的 .table-compact 规则由此生效 -->
      <main class="content" :class="{ 'table-compact': app.tableDensity === 'compact' }">
        <RouterView v-slot="{ Component }">
          <transition name="page-fade" mode="out-in">
            <component :is="Component" />
          </transition>
        </RouterView>
      </main>
    </div>
  </div>

  <ChangePasswordDialog v-if="canChangePassword" v-model="pwdVisible" />
</template>

<style scoped>
.shell {
  height: 100%;
  display: flex;
  position: relative;
  background: var(--bg-canvas);
}
/* PROD：顶栏 2px 色条（防误操作） */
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

/* ===== 侧栏 ===== */
.side {
  width: 200px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: var(--side-bg);
  border-right: 1px solid var(--border-default);
  padding: 0 10px;
  position: sticky;
  top: 0;
  height: 100vh;
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 16px 6px;
  border-bottom: 1px solid var(--border-default);
  flex-shrink: 0;
}
.brand-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.brand-text b {
  font-size: 14px;
  letter-spacing: 0.04em;
  font-weight: 600;
  line-height: 1.3;
}
.brand-text small {
  font-size: var(--fs-2xs);
  letter-spacing: 0.06em;
  color: var(--text-tertiary);
  font-family: var(--font-mono);
}

.nav {
  flex: 1;
  padding-top: 2px;
  overflow-y: auto;
  overflow-x: hidden;
}
.nav-sec {
  font-size: var(--fs-2xs);
  color: var(--text-tertiary);
  letter-spacing: 0.12em;
  padding: 12px 8px 5px;
  white-space: nowrap;
}
.nav-i {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 31px;
  padding: 0 8px;
  margin-bottom: 1px;
  border-radius: 5px;
  color: var(--text-secondary);
  font-size: var(--fs-sm);
  text-decoration: none;
  white-space: nowrap;
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.nav-i:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}
.nav-i.on {
  background: var(--accent-subtle);
  color: var(--accent-text);
}
.nav-i.on::before {
  content: '';
  position: absolute;
  left: -10px;
  top: 7px;
  bottom: 7px;
  width: 2px;
  background: var(--accent);
  border-radius: 0 2px 2px 0;
}
.nav-ico {
  font-size: 15px;
  flex: 0 0 auto;
  opacity: 0.9;
}
.nav-lb {
  overflow: hidden;
  text-overflow: ellipsis;
}
.nav-n {
  margin-left: auto;
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  color: var(--text-tertiary);
}
.nav-i.on .nav-n {
  color: var(--accent-text);
}

.side-foot {
  border-top: 1px solid var(--border-default);
  padding: 12px 6px 14px;
  font-size: var(--fs-xs);
  color: var(--text-secondary);
  flex-shrink: 0;
}
.side-foot .row {
  display: flex;
  justify-content: space-between;
  gap: 6px;
  margin-bottom: 6px;
}
.side-foot b {
  font-family: var(--font-mono);
  font-weight: 500;
  color: var(--text-primary);
}
.side-foot b.ok {
  color: var(--success-text);
}
.bar {
  height: 3px;
  background: var(--bg-subtle);
  border-radius: 2px;
  display: flex;
  gap: 2px;
  overflow: hidden;
}
.bar i {
  display: block;
  height: 100%;
  flex: 1;
  background: var(--border-control);
}
.bar i.ok {
  background: var(--success);
}
.bar i.bad {
  background: var(--danger);
}
.bar i.none {
  background: var(--border-default);
}
.side-foot small {
  display: block;
  color: var(--text-tertiary);
  font-size: var(--fs-2xs);
  margin-top: 8px;
}

/* ===== 顶栏 ===== */
.main {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.top {
  height: 52px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 0 22px;
  border-bottom: 1px solid var(--border-default);
  background: color-mix(in srgb, var(--bg-canvas) 92%, transparent);
  backdrop-filter: blur(8px);
  position: sticky;
  top: 0;
  z-index: 5;
}
.crumb {
  font-size: var(--fs-xs);
  color: var(--text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.crumb .sep {
  margin: 0 2px;
}
.crumb b {
  color: var(--text-primary);
  font-weight: 500;
}
.live {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-xs);
  color: var(--text-secondary);
  white-space: nowrap;
}
.live i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--success);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--success) 16%, transparent);
}
.env {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  letter-spacing: 0.1em;
  padding: 3px 8px;
  border-radius: 4px;
  border: 1px solid var(--border-default);
  color: var(--text-secondary);
  white-space: nowrap;
}
.env i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
}
.env.prod {
  border-color: color-mix(in oklab, var(--danger) 45%, transparent);
  background: var(--danger-subtle);
  color: var(--danger-text);
}
.env.test {
  border-color: color-mix(in oklab, var(--success) 40%, transparent);
  background: var(--success-subtle);
  color: var(--success-text);
}
.div {
  width: 1px;
  height: 20px;
  background: var(--border-default);
}
.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 15px;
  cursor: pointer;
}
.icon-btn:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}
.user-entry {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 0;
  border: 0;
  background: transparent;
  font: inherit;
  cursor: pointer;
  color: var(--text-secondary);
}
.user-entry:hover {
  color: var(--text-primary);
}
.avatar {
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: color-mix(in oklab, var(--accent) 28%, var(--bg-subtle));
  color: var(--accent-text);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  display: grid;
  place-items: center;
  flex: 0 0 auto;
}
.who {
  font-size: var(--fs-xs);
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.caret {
  font-size: var(--fs-xs);
  color: var(--text-tertiary);
}

.content {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  background: var(--bg-canvas);
  padding: 18px 22px 26px;
}

/* 窄屏：侧栏收成图标轨，靠悬浮提示补语义（宽屏文字已可见，不加提示） */
@media (max-width: 1080px) {
  .side {
    width: 56px;
    padding: 0 7px;
  }
  .brand {
    justify-content: center;
    padding: 16px 0;
  }
  .brand-text,
  .nav-sec,
  .nav-lb,
  .nav-n,
  .side-foot .row,
  .side-foot small {
    display: none;
  }
  .nav-i {
    justify-content: center;
    padding: 0;
  }
  .nav-i.on::before {
    left: -7px;
  }
  .side-foot {
    padding: 10px 0 14px;
  }
  .content {
    padding: 14px;
  }
}
</style>
