/**
 * 认证辅助（§2 登录与权限）
 * 与 axios 封装解耦，避免拦截器循环引用。
 * 认证模式（由后端 /auth/config 下发）：local / none
 */
import axios from 'axios'
import { API_BASE, APP_BASE } from '@/config'
import type { ProviderOption } from '@/types'

export const TOKEN_KEY = 'mcp_admin_token'
export const REDIRECT_KEY = 'mcp_admin_redirect'

export type AuthMode = 'local' | 'none'

export interface AuthConfig {
  mode: AuthMode
  passwordLogin: boolean
  envTag?: 'TEST' | 'PROD'
  /** 页面已启用的外部身份源（LDAP / OIDC） */
  providers?: ProviderOption[]
}

let cachedAuthConfig: AuthConfig | null = null

/** 登录方式下发（免登白名单）：前端据此决定展示登录页还是直接进入控制台 */
export async function fetchAuthConfig(force = false): Promise<AuthConfig> {
  if (cachedAuthConfig && !force) return cachedAuthConfig
  const resp = await axios.get(`${API_BASE}/auth/config`)
  const body = resp.data
  const data = (body && typeof body === 'object' && 'data' in body ? body.data : body) as AuthConfig
  cachedAuthConfig = data
  return data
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

/** 未登录 → 记录目标页后跳登录页 */
export async function redirectToLogin(targetPath?: string): Promise<never> {
  if (targetPath) sessionStorage.setItem(REDIRECT_KEY, targetPath)
  location.href = loginPath()
  // 永不 resolve，阻止后续逻辑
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
