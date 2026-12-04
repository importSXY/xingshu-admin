/** 监控 API（§8：GET /monitor/overview · /monitor/services/{name} · /monitor/instances） */
import { get } from './http'
import type { InstanceMetrics, MonitorOverview, ServiceMetrics } from '@/types'

export const monitorApi = {
  overview: () => get<MonitorOverview>('/monitor/overview'),
  service: (name: string) => get<ServiceMetrics>(`/monitor/services/${encodeURIComponent(name)}`),
  instances: () => get<InstanceMetrics[]>('/monitor/instances')
}
