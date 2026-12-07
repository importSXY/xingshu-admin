/** 监控 API（§8：GET /monitor/overview · /monitor/services/{name} · /monitor/instances · /monitor/consumers） */
import { get } from './http'
import type { InstanceMetrics, MonitorConsumers, MonitorOverview, ServiceMetrics } from '@/types'

export const monitorApi = {
  overview: () => get<MonitorOverview>('/monitor/overview'),
  service: (name: string) => get<ServiceMetrics>(`/monitor/services/${encodeURIComponent(name)}`),
  instances: () => get<InstanceMetrics[]>('/monitor/instances'),
  /** 消费端（MCP 客户端）活跃度；旧版网关无采集时由调用方静默降级 */
  consumers: () => get<MonitorConsumers>('/monitor/consumers', undefined, { silent: true })
}
