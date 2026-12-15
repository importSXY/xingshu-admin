/**
 * 路由 + 守卫（§2）：
 *  - 无 token → 跳登录页，登录后回跳原目标页
 *  - meta.roles 角色双控（与 v-perm 指令配合）
 */
import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { getToken, redirectToLogin } from '@/utils/auth'
import { APP_BASE } from '@/config'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/Login.vue'),
    meta: { public: true, title: '登录' }
  },
  {
    path: '/',
    component: () => import('@/layout/AppLayout.vue'),
    redirect: '/monitor',
    children: [
      {
        path: 'service',
        name: 'ServiceList',
        component: () => import('@/views/service/ServiceList.vue'),
        meta: { title: '服务管理' }
      },
      {
        path: 'service/create',
        name: 'ServiceCreate',
        component: () => import('@/views/service/ServiceEdit.vue'),
        meta: { title: '创建 MCP 服务', roles: ['developer'] }
      },
      {
        path: 'service/:name/edit',
        name: 'ServiceEdit',
        component: () => import('@/views/service/ServiceEdit.vue'),
        meta: { title: '编辑服务', roles: ['developer'] }
      },
      {
        path: 'service/:name',
        name: 'ServiceDetail',
        component: () => import('@/views/service/ServiceDetail.vue'),
        meta: { title: '服务详情' }
      },
      {
        path: 'tool',
        name: 'ToolList',
        component: () => import('@/views/tool/ToolList.vue'),
        meta: { title: '工具' }
      },
      {
        path: 'service/:name/tool/create',
        name: 'ToolCreate',
        component: () => import('@/views/tool/ToolEditor.vue'),
        meta: { title: '创建工具', roles: ['developer'] }
      },
      {
        path: 'service/:name/tool/:tool',
        name: 'ToolEditor',
        component: () => import('@/views/tool/ToolEditor.vue'),
        meta: { title: '工具编辑器', roles: ['developer'] }
      },
      {
        path: 'apidoc',
        name: 'ImportWizard',
        component: () => import('@/views/apidoc/ImportWizard.vue'),
        meta: { title: '接口导入', roles: ['developer'] }
      },
      {
        path: 'debug',
        name: 'DebugConsole',
        component: () => import('@/views/debug/DebugConsole.vue'),
        meta: { title: '在线调试', roles: ['developer'] }
      },
      {
        path: 'monitor',
        name: 'Dashboard',
        component: () => import('@/views/monitor/Dashboard.vue'),
        meta: { title: '仪表盘' }
      },
      {
        path: 'monitor/service/:name',
        name: 'ServiceMetrics',
        component: () => import('@/views/monitor/ServiceMetrics.vue'),
        meta: { title: '服务指标' }
      },
      {
        path: 'calls',
        name: 'CallLog',
        component: () => import('@/views/observe/CallLog.vue'),
        meta: { title: '调用日志' }
      },
      {
        path: 'system/tenant',
        name: 'TenantKeys',
        component: () => import('@/views/system/TenantKeys.vue'),
        meta: { title: '租户与密钥', roles: ['admin'] }
      },
      {
        path: 'system/user',
        name: 'UserManage',
        component: () => import('@/views/system/UserManage.vue'),
        meta: { title: '用户管理', roles: ['admin'] }
      },
      {
        path: 'system/audit',
        name: 'AuditLog',
        component: () => import('@/views/system/AuditLog.vue'),
        meta: { title: '审计日志', roles: ['admin'] }
      },
      {
        path: 'system/instance',
        name: 'GatewayInstance',
        component: () => import('@/views/system/GatewayInstance.vue'),
        meta: { title: '网关实例', roles: ['admin'] }
      },
      {
        path: 'system/auth',
        name: 'AuthSettings',
        component: () => import('@/views/system/AuthSettings.vue'),
        meta: { title: '登录与认证', roles: ['admin'] }
      },
      {
        // 无角色限制：新人不分角色都会先卡在「怎么配」
        path: 'help',
        name: 'Help',
        component: () => import('@/views/help/Help.vue'),
        meta: { title: '操作手册' }
      }
    ]
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/monitor'
  }
]

export const router = createRouter({
  history: createWebHistory(APP_BASE),
  routes
})

router.beforeEach(async (to) => {
  if (to.meta.public) return true

  const auth = useAuthStore()

  // 先确认认证模式：none 模式后端放行，无需 token
  if (!auth.configLoaded) {
    try {
      await auth.ensureConfig()
    } catch {
      // 配置接口不可用时按 local 兜底，避免死循环
    }
  }

  // 无 token → 跳登录页，登录后回跳原目标页
  if (auth.mode !== 'none' && !getToken()) {
    await redirectToLogin(to.fullPath)
    return false
  }

  // 用户信息未恢复 → 拉取
  if (!auth.user) {
    try {
      await auth.fetchMe()
    } catch {
      // fetchMe 失败交给 axios 拦截器处理（401 → 重新登录）
      return false
    }
  }

  // 角色双控
  const required = to.meta.roles as string[] | undefined
  if (required && !auth.hasRole(required)) {
    const { ElMessage } = await import('element-plus')
    ElMessage.error('无权限访问该页面，如需开通请联系管理员')
    return { path: '/monitor' }
  }

  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 星枢` : '星枢 · MCP Gateway Console'
})
