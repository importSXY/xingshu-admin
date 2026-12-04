/**
 * 认证跳转辅助（§2 登录与权限）
 * 与 axios 封装解耦，避免拦截器循环引用。
 * 支持三种认证模式（由后端 /auth/config 下发）：local / sso / none
 */
import axios from 'axios'
import type { SsoConfig } from '@/types'
import { API_BASE, APP_BASE } from '@/config'

export const TOKEN_KEY = 'mcp_admin_token'
export const REDIRECT_KEY = 'mcp_admin_redirect'
export const LOGOUT_KEY = 'mcp_admin_logged_out'

export type AuthMode = 'local' | 'sso' | 'none'

export interface AuthConfig {
  mode: AuthMode
  passwordLogin: boolean
  envTag?: 'TEST' | 'PROD'
  ssoUrl?: string
  appid?: string
}

let cachedAuthConfig: AuthConfig | null = null

/** 登录方式下发（免登白名单）：前端据此决定展示登录页还是跳 SSO */
export async function fetchAuthConfig(force = false): Promise<AuthConfig> {
  if (cachedAuthConfig && !force) return cachedAuthConfig
  const resp = await axios.get(`${API_BASE}/auth/config`)
  const body = resp.data
  const data = (body && typeof body === 'object' && 'data' in body ? body.data : body) as AuthConfig
  cachedAuthConfig = data
  return data
}

/** 从后端只读下发 ssoUrl/appid（secret 永不下发） */
export async function fetchSsoConfig(): Promise<SsoConfig> {
  if (cachedAuthConfig) {
    return {
      ssoUrl: cachedAuthConfig.ssoUrl || '',
      appid: cachedAuthConfig.appid || '',
      envTag: cachedAuthConfig.envTag
    } as SsoConfig
  }
  const resp = await axios.get(`${API_BASE}/auth/sso-config`)
  const body = resp.data
  return (body && typeof body === 'object' && 'data' in body ? body.data : body) as SsoConfig
}

export function getToken(): string | null {
  return sessionStorage.getItem(TOKEN_KEY)
}

export function setToken(token: string) {
  sessionStorage.setItem(TOKEN_KEY, token)
}

export function clearToken() {
  sessionStorage.removeItem(TOKEN_KEY)
}

/** 主动登出标记：回调页据其展示“已退出登录”，避免被 SSO 会话静默重新登录 */
export function markLoggedOut() {
  sessionStorage.setItem(LOGOUT_KEY, '1')
}

export function consumeLoggedOut(): boolean {
  const flag = sessionStorage.getItem(LOGOUT_KEY)
  sessionStorage.removeItem(LOGOUT_KEY)
  return flag === '1'
}

/** 未登录 → 跳 SSO 授权页；登录后回跳原目标页 */
export async function redirectToSso(targetPath?: string): Promise<never> {
  const cfg = await fetchSsoConfig()
  if (targetPath) sessionStorage.setItem(REDIRECT_KEY, targetPath)
  if (!cfg.ssoUrl || !cfg.appid) {
    location.href = loginPath()
    return new Promise<never>(() => {})
  }
  const redirectUri = `${location.origin}${appBase()}sso/callback`
  const url = `${cfg.ssoUrl}/oauth2.0/authorize?appid=${encodeURIComponent(cfg.appid)}&redirect_uri=${encodeURIComponent(redirectUri)}`
  location.href = url
  // 永不 resolve，阻止后续逻辑
  return new Promise<never>(() => {})
}

/** 未登录 → 按当前认证模式跳转：local 去登录页，sso 去授权页 */
export async function redirectToLogin(targetPath?: string): Promise<never> {
  if (targetPath) sessionStorage.setItem(REDIRECT_KEY, targetPath)
  let mode: AuthMode = 'local'
  try {
    mode = (await fetchAuthConfig()).mode
  } catch {
    /* 接口不可用时按 local 兜底，避免 401 死循环 */
  }
  if (mode === 'sso') {
    return redirectToSso()
  }
  location.href = loginPath()
  return new Promise<never>(() => {})
}

/** 登录页地址（兼容子路径部署） */
export function loginPath(): string {
  return `${appBase()}login`
}

function appBase(): string {
  return APP_BASE.endsWith('/') ? APP_BASE : `${APP_BASE}/`
}

/** 登录成功后取回原始目标页 */
export function consumeRedirectTarget(): string {
  const target = sessionStorage.getItem(REDIRECT_KEY)
  sessionStorage.removeItem(REDIRECT_KEY)
  return target || '/'
}
