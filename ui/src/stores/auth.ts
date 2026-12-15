/** auth store：token / user / roles / 认证模式（token 存 sessionStorage，关页即失效） */
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { authApi } from '@/api/auth'
import type { LoginResult, ProviderOption, RoleCode, UserInfo } from '@/types'
import { clearToken, getToken, setToken, type AuthMode } from '@/utils/auth'

/** 角色层级：admin > developer > viewer */
const ROLE_LEVEL: Record<RoleCode, number> = { admin: 3, developer: 2, viewer: 1 }

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getToken())
  const user = ref<UserInfo | null>(null)
  const roles = ref<RoleCode[]>([])
  const envTag = ref<'TEST' | 'PROD'>('TEST')
  const mode = ref<AuthMode>('local')
  const passwordLogin = ref(true)
  const providers = ref<ProviderOption[]>([])
  const configLoaded = ref(false)

  /** 免认证模式下后端放行，前端视为已登录 */
  const isLoggedIn = computed(() => mode.value === 'none' || !!token.value)

  /** 是否具备指定角色（含更高层级）；入参放宽为 string 便于直接用路由 meta.roles */
  function hasRole(required?: string | string[]): boolean {
    if (!required) return true
    const list = Array.isArray(required) ? required : [required]
    const mine = Math.max(0, ...roles.value.map((r) => ROLE_LEVEL[r] ?? 0))
    return list.some((r) => mine >= (ROLE_LEVEL[r as RoleCode] ?? 99))
  }

  function applyLogin(data: LoginResult) {
    token.value = data.token
    setToken(data.token)
    user.value = data.user
    roles.value = data.roles?.length ? data.roles : data.user?.role ? [data.user.role] : ['viewer']
  }

  /** 账号密码登录：providerId 为空走本地账号，传入则走对应 LDAP/AD 身份源 */
  async function loginByPassword(username: string, password: string, providerId?: number) {
    applyLogin(await authApi.login(username, password, providerId))
  }

  /** OIDC 回调 ticket 换取平台会话 */
  async function exchangeOidc(ticket: string) {
    applyLogin(await authApi.exchangeOidc(ticket))
  }

  /** 恢复会话：拉取当前用户 */
  async function fetchMe() {
    if (user.value) return
    const data = await authApi.me()
    user.value = data.user
    roles.value = data.roles?.length ? data.roles : data.user?.role ? [data.user.role] : ['viewer']
  }

  /** 拉取认证模式与环境标识（路由守卫与顶栏共用） */
  async function ensureConfig(force = false) {
    if (configLoaded.value && !force) return
    const cfg = await authApi.config()
    mode.value = cfg.mode
    passwordLogin.value = cfg.passwordLogin !== false
    providers.value = cfg.providers ?? []
    if (cfg.envTag) envTag.value = cfg.envTag
    configLoaded.value = true
  }

  /** 修改密码（local 模式） */
  async function changePassword(oldPassword: string, newPassword: string) {
    await authApi.changePassword(oldPassword, newPassword)
  }

  async function logout() {
    try {
      await authApi.logout()
    } catch {
      /* 忽略 */
    }
    clearToken()
    token.value = null
    user.value = null
    roles.value = []
  }

  return {
    token,
    user,
    roles,
    envTag,
    mode,
    passwordLogin,
    providers,
    configLoaded,
    isLoggedIn,
    hasRole,
    loginByPassword,
    exchangeOidc,
    fetchMe,
    ensureConfig,
    changePassword,
    logout
  }
})
