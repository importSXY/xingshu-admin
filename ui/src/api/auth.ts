/** 认证 API（§8：config · login · logout · me · password） */
import { API_BASE } from '@/config'
import { get, post } from './http'
import type { LoginResult, RoleCode, UserInfo } from '@/types'
import type { AuthConfig } from '@/utils/auth'

export const authApi = {
  /** 登录方式下发（免登白名单）：mode / passwordLogin / envTag / providers */
  config: () => get<AuthConfig>('/auth/config'),
  /** 账号密码登录：providerId 为空走本地账号，传入则走对应 LDAP/AD 身份源 */
  login: (username: string, password: string, providerId?: number) =>
    post<LoginResult>('/auth/login', { username, password, providerId }),
  /** OIDC 回调后一次性 ticket 换取平台会话 */
  exchangeOidc: (ticket: string) => post<LoginResult>('/auth/oidc/exchange', { ticket }),
  /** 当前用户：{user, roles} */
  me: () => get<{ user: UserInfo; roles: RoleCode[] }>('/auth/me'),
  /** 修改密码（local 模式） */
  changePassword: (oldPassword: string, newPassword: string) =>
    post<void>('/auth/password', { oldPassword, newPassword }),
  /** 登出（后端 JWT 黑名单） */
  logout: () => post<void>('/auth/logout'),
  /** 健康检查（免登） */
  health: () => get<{ status: string }>('/health')
}

/** OIDC 授权发起地址（浏览器整页跳转，非 XHR） */
export function oidcAuthorizeUrl(code: string): string {
  return `${API_BASE}/auth/oidc/${encodeURIComponent(code)}/authorize`
}

/** 公司自定义 OAuth2 / SSO 授权发起地址（无发现文档） */
export function oauth2AuthorizeUrl(code: string): string {
  return `${API_BASE}/auth/oauth2/${encodeURIComponent(code)}/authorize`
}
