/** 在线调试 API（§8：GET /debug/{instanceId}/tools · POST /debug/{instanceId}/call） */
import { get, post } from './http'
import type { DebugCallResult, DebugTool } from '@/types'

export const debugApi = {
  /** 返回数组 */
  tools: (instanceId: number) => get<DebugTool[] | { tools: DebugTool[] }>(`/debug/${instanceId}/tools`),
  /** body 字段名 {toolName, arguments} */
  call: (instanceId: number, toolName: string, args: Record<string, unknown>) =>
    post<DebugCallResult>(`/debug/${instanceId}/call`, { toolName, arguments: args })
}
