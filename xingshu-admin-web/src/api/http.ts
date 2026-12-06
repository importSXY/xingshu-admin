/**
 * axios 封装（§2：Bearer 注入、401 重跳 SSO、403 提示无权限；统一响应包 {code,message,data} 解包）
 */
import axios, { type AxiosError, type AxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import type { ApiResponse } from '@/types'
import { getToken, clearToken, fetchAuthConfig, redirectToLogin } from '@/utils/sso'
import { API_BASE } from '@/config'

const http = axios.create({
  baseURL: API_BASE,
  timeout: 35000
})

// ---- 请求：携带平台 JWT ----
http.interceptors.request.use((config) => {
  const token = getToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

// ---- 响应：解包统一响应包；401 → 重新跳 SSO；403 → 提示无权限 ----
http.interceptors.response.use(
  (resp) => {
    const body = resp.data as ApiResponse
    // 二进制/非统一包直接放行
    if (!body || typeof body !== 'object' || !('code' in body)) {
      return resp
    }
    if (body.code === 0) {
      return resp
    }
    const silent = (resp.config as SilentConfig)?.silent
    const err = new BizError(body.code, body.message || '请求失败', silent)
    return Promise.reject(err)
  },
  async (error: AxiosError<ApiResponse>) => {
    const status = error.response?.status
    /** silent：调用方自行兜底（如接口未上线时回退示例数据），不弹全局提示 */
    const silent = (error.config as SilentConfig)?.silent
    if (silent && status !== 401) {
      return Promise.reject(error)
    }
    if (status === 401) {
      clearToken()
      let mode = 'local'
      try {
        mode = (await fetchAuthConfig()).mode
      } catch {
        /* 接口不可用时按 local 兜底 */
      }
      if (mode === 'none') {
        ElMessage.error('服务端已关闭认证，但请求被拒绝，请检查 AUTH_MODE 配置')
        return Promise.reject(error)
      }
      ElMessage.warning(mode === 'sso' ? '登录已过期，正在跳转到统一登录…' : '登录已过期，请重新登录')
      await redirectToLogin(location.pathname + location.search)
      return new Promise(() => {})
    }
    if (status === 403) {
      ElMessage.error('无权限执行该操作，如需开通请联系管理员')
    } else if (status && status >= 500) {
      ElMessage.error(error.response?.data?.message || '服务异常，请稍后重试')
    } else if (!error.response) {
      ElMessage.error('网络异常，请检查连接')
    }
    return Promise.reject(error)
  }
)

export class BizError extends Error {
  code: number
  constructor(code: number, message: string, silent = false) {
    super(message)
    this.code = code
    if (code !== 0 && !silent) ElMessage.error(message)
  }
}

/** 请求配置扩展：silent 表示调用方自带兜底，拦截器不弹提示 */
type SilentConfig = AxiosRequestConfig & { silent?: boolean }
export type RequestOptions = { silent?: boolean }

/** 解包统一响应包后返回 data */
export async function request<T>(config: SilentConfig): Promise<T> {
  const resp = await http.request<ApiResponse<T>>(config)
  return resp.data.data
}

export const get = <T>(url: string, params?: Record<string, unknown>, opts?: RequestOptions) =>
  request<T>({ method: 'GET', url, params, ...opts })

export const post = <T>(
  url: string,
  data?: unknown,
  params?: Record<string, unknown>,
  opts?: RequestOptions
) => request<T>({ method: 'POST', url, data, params, ...opts })

export const put = <T>(url: string, data?: unknown) => request<T>({ method: 'PUT', url, data })

export const del = <T>(url: string, params?: Record<string, unknown>) =>
  request<T>({ method: 'DELETE', url, params })

export default http
