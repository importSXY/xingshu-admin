/** 认证 API（§8：config · login · sso/callback · logout · me · password） */
import { get, post } from './http'
import type { LoginResult, RoleCode, SsoConfig, UserInfo } from '@/types'
import type { AuthConfig } from '@/utils/sso'

export const authApi = {
  /** 登录方式下发（免登白名单）：mode / passwordLogin / envTag / ssoUrl */
  config: () => get<AuthConfig>('/auth/config'),
  /** 账号密码登录（local 模式） */
  login: (username: string, password: string) =>
    post<LoginResult>('/auth/login', { username, password }),
  /** SSO 配置（免登白名单） */
  ssoConfig: () => get<SsoConfig>('/auth/sso-config'),
  /** 授权码换平台 JWT */
  ssoCallback: (code: string) => post<LoginResult>('/auth/sso/callback', { code }),
  /** 当前用户：{user, roles} */
  me: () => get<{ user: UserInfo; roles: RoleCode[] }>('/auth/me'),
  /** 修改密码（local 模式） */
  changePassword: (oldPassword: string, newPassword: string) =>
    post<void>('/auth/password', { oldPassword, newPassword }),
  /** 登出（后端 JWT 黑名单） */
  logout: () => post<void>('/auth/logout'),
  /** 健康检查（免登） */
  health: () => get<{ status: string; envTag?: 'TEST' | 'PROD' }>('/health')
}
