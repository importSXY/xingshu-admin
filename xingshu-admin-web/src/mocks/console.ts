/**
 * 示例数据（对应 design-demos/system 05/07 的原型取值）
 *
 * 用途只有一个：后端接口上线前，页面可以按设计稿验收布局与交互。
 * 所有页面在使用时都会显式标注「示例数据」，不会把假数据当成真实结果展示。
 */
import type {
  ApiKeyItem,
  CallDetail,
  CallRecord,
  QuotaEvent,
  SlowCall,
  Tenant
} from '@/types'

export const demoCalls: CallRecord[] = [
  {
    requestId: 'req_9f3a4e21c07b',
    calledAt: '18:42:07.311',
    method: 'tools/call',
    toolName: 'finance_daily_summary',
    service: 'finance-svc',
    serverGroup: 'default',
    instanceName: 'gw-a',
    clientName: 'claude-desktop · 刘扬',
    apiKeyPrefix: 'xs_live_9f3c',
    resultCode: '200',
    isError: false,
    latencyMs: 412,
    responseBytes: 1843
  },
  {
    requestId: 'req_2a71d5e9f403',
    calledAt: '18:41:52.884',
    method: 'tools/call',
    toolName: 'finance_invoice_query',
    service: 'finance-svc',
    serverGroup: 'default',
    instanceName: 'gw-a',
    clientName: 'claude-desktop · 刘扬',
    apiKeyPrefix: 'xs_live_9f3c',
    resultCode: '200',
    isError: false,
    latencyMs: 288,
    responseBytes: 3277
  },
  {
    requestId: 'req_77c0b1a4d9ee',
    calledAt: '18:41:30.102',
    method: 'tools/call',
    toolName: 'oa_tools_legacy_export',
    service: 'oa-svc',
    serverGroup: 'default',
    instanceName: 'gw-b',
    clientName: 'cs-bot · 张薇',
    apiKeyPrefix: 'xs_live_5e0a',
    resultCode: '500',
    isError: true,
    latencyMs: 1204,
    responseBytes: 412
  },
  {
    requestId: 'req_ba09c3f7e512',
    calledAt: '18:40:58.673',
    method: 'tools/call',
    toolName: 'crm_contact_search',
    service: 'cs-svc',
    serverGroup: 'cs',
    instanceName: 'gw-c',
    clientName: 'ops-agent · 王鑫',
    apiKeyPrefix: 'xs_live_4a71',
    resultCode: '200',
    isError: false,
    latencyMs: 156,
    responseBytes: 992
  },
  {
    requestId: 'req_5d18e0a2b7c4',
    calledAt: '18:40:31.220',
    method: 'tools/call',
    toolName: 'finance_invoice_batch_verify',
    service: 'finance-svc',
    serverGroup: 'finance',
    instanceName: 'gw-a',
    clientName: 'fin-report-job',
    apiKeyPrefix: 'xs_live_1c8d',
    resultCode: '429',
    isError: true,
    latencyMs: 8,
    responseBytes: 188
  },
  {
    requestId: 'req_13c7f5a8e920',
    calledAt: '18:39:12.004',
    method: 'tools/call',
    toolName: 'oa_tools_file_upload',
    service: 'oa-svc',
    serverGroup: 'oa',
    instanceName: 'gw-b',
    clientName: 'claude-code · 刘扬',
    apiKeyPrefix: 'xs_live_7a2e',
    resultCode: '200',
    isError: false,
    latencyMs: 878,
    responseBytes: 640
  },
  {
    requestId: 'req_e4a6b02d71f8',
    calledAt: '18:38:44.918',
    method: 'tools/call',
    toolName: 'finance_daily_summary',
    service: 'finance-svc',
    serverGroup: 'default',
    instanceName: 'gw-a',
    clientName: 'claude-desktop · 刘扬',
    apiKeyPrefix: 'xs_live_9f3c',
    resultCode: '200',
    isError: false,
    latencyMs: 396,
    responseBytes: 1802
  },
  {
    requestId: 'req_8b27d1c4a03e',
    calledAt: '18:37:20.551',
    method: 'tools/call',
    toolName: 'crm_contact_merge',
    service: 'cs-svc',
    serverGroup: 'cs',
    instanceName: 'gw-c',
    clientName: 'cs-bot · 张薇',
    apiKeyPrefix: 'xs_live_5e0a',
    resultCode: '200',
    isError: false,
    latencyMs: 912,
    responseBytes: 508
  },
  {
    requestId: 'req_0f9d3b6a2e17',
    calledAt: '18:36:02.317',
    method: 'tools/call',
    toolName: 'oa_tools_approval_query',
    service: 'oa-svc',
    serverGroup: 'default',
    instanceName: 'gw-b',
    clientName: 'agent-crm · 王鑫',
    apiKeyPrefix: 'xs_live_4a71',
    resultCode: '200',
    isError: false,
    latencyMs: 204,
    responseBytes: 1128
  },
  {
    requestId: 'req_c5e1a7f90d28',
    calledAt: '18:35:11.909',
    method: 'tools/call',
    toolName: 'finance_settlement_export',
    service: 'finance-svc',
    serverGroup: 'finance',
    instanceName: 'gw-a',
    clientName: 'fin-report-job',
    apiKeyPrefix: 'xs_live_1c8d',
    resultCode: '200',
    isError: false,
    latencyMs: 1842,
    responseBytes: 8120
  }
]

export const demoCallDetail: CallDetail = {
  ...demoCalls[0],
  trace: [
    { name: 'edge', detail: 'TLS', costMs: 2 },
    { name: 'auth', detail: 'Key 校验', costMs: 4 },
    { name: 'gateway', detail: '清单命中', costMs: 11 },
    { name: 'finance-svc', detail: '200', costMs: 395 }
  ],
  request: {
    jsonrpc: '2.0',
    id: 1,
    method: 'tools/call',
    params: {
      name: 'finance_daily_summary',
      arguments: { invoice_no: 'FP-****-018', include_items: true }
    }
  },
  response: {
    jsonrpc: '2.0',
    id: 1,
    result: {
      content: [{ type: 'text', text: '{"date":"2026-12-06","amount":128400.5,"items":18}' }],
      isError: false
    }
  }
}

export const demoSlowCalls: SlowCall[] = [
  { toolName: 'finance_settlement_export', service: 'finance-svc', p95Ms: 1842, maxMs: 3210, calls: 1208 },
  { toolName: 'oa_tools_legacy_export', service: 'oa-svc', p95Ms: 1204, maxMs: 2880, calls: 906 },
  { toolName: 'finance_invoice_batch_verify', service: 'finance-svc', p95Ms: 986, maxMs: 1760, calls: 2431 },
  { toolName: 'crm_contact_merge', service: 'cs-svc', p95Ms: 912, maxMs: 1502, calls: 733 },
  { toolName: 'oa_tools_file_upload', service: 'oa-svc', p95Ms: 878, maxMs: 1190, calls: 1845 }
]

export const demoTenants: Tenant[] = [
  {
    id: 1,
    name: '星枢内部',
    serverGroup: 'default',
    members: 7,
    keyCount: 3,
    monthlyCalls: 1284902,
    quota: 2000000,
    rpm: 2000,
    status: 'ACTIVE',
    note: '平台与基建团队共用'
  },
  {
    id: 2,
    name: '财务中心',
    serverGroup: 'finance',
    members: 3,
    keyCount: 2,
    monthlyCalls: 328104,
    quota: 500000,
    rpm: 800,
    status: 'WARNING',
    note: '65%，7 天内触发 60% 告警线'
  },
  {
    id: 3,
    name: '客户成功',
    serverGroup: 'cs',
    members: 2,
    keyCount: 1,
    monthlyCalls: 156220,
    quota: 800000,
    rpm: 300,
    status: 'ACTIVE',
    note: '独立分组隔离'
  }
]

export const demoKeys: ApiKeyItem[] = [
  {
    id: 1,
    name: 'bot-ops-prod',
    tenantName: '星枢内部',
    serverGroup: 'default',
    prefix: 'xs_live_9f3c',
    scopes: ['tools:call', 'tools:list'],
    lastUsedAt: '2 分钟前',
    expiresAt: '2027-03-01',
    status: 'ACTIVE'
  },
  {
    id: 2,
    name: 'agent-crm',
    tenantName: '星枢内部',
    serverGroup: 'default',
    prefix: 'xs_live_4a71',
    scopes: ['tools:call'],
    lastUsedAt: '11 分钟前',
    expiresAt: '2027-01-18',
    status: 'ACTIVE'
  },
  {
    id: 3,
    name: 'claude-code-liu',
    tenantName: '星枢内部',
    serverGroup: 'oa',
    prefix: 'xs_live_7a2e',
    scopes: ['debug', 'tools:call'],
    lastUsedAt: '4 小时前',
    expiresAt: '2026-12-20',
    status: 'ACTIVE'
  },
  {
    id: 4,
    name: 'fin-report',
    tenantName: '财务中心',
    serverGroup: 'finance',
    prefix: 'xs_live_1c8d',
    scopes: ['read:only'],
    lastUsedAt: '昨天',
    expiresAt: '2027-06-01',
    status: 'ACTIVE'
  },
  {
    id: 5,
    name: 'fin-approval',
    tenantName: '财务中心',
    serverGroup: 'finance',
    prefix: 'xs_live_8b15',
    scopes: ['tools:call'],
    lastUsedAt: '3 天前',
    expiresAt: '2027-02-11',
    status: 'ACTIVE'
  },
  {
    id: 6,
    name: 'cs-bot',
    tenantName: '客户成功',
    serverGroup: 'cs',
    prefix: 'xs_live_5e0a',
    scopes: ['tools:call'],
    lastUsedAt: '6 小时前',
    expiresAt: '2027-04-30',
    status: 'ACTIVE'
  }
]

export const demoQuotaEvents: QuotaEvent[] = [
  {
    id: 1,
    at: '18:02:11',
    tenantName: '财务中心',
    rule: '月度用量 ≥ 60% 告警线',
    threshold: '65% / 60%',
    action: '通知租户管理员，未阻断',
    result: 'WARNED'
  },
  {
    id: 2,
    at: '14:31:47',
    tenantName: '财务中心',
    rule: '突发 rps > 上限',
    threshold: '520 / 500 rps',
    action: '限流 60s · 返回 429',
    result: 'BLOCKED'
  },
  {
    id: 3,
    at: '09:12:03',
    tenantName: '星枢内部',
    rule: '单 Key rps > 上限',
    threshold: '182 / 150',
    action: '限流 10s · Retry-After: 3',
    result: 'BLOCKED'
  },
  {
    id: 4,
    at: '07:48:22',
    tenantName: '客户成功',
    rule: '日配额巡检（80% 告警线）',
    threshold: '19% / 80%',
    action: '未达阈值，仅记录',
    result: 'OK'
  }
]

/** 签发密钥的示例明文（真实值应由后端返回，且只展示一次） */
export function demoIssueKey(name: string): string {
  const rand = Math.random().toString(36).slice(2, 10)
  return `xs_live_${rand}${name.replace(/[^a-z0-9]/gi, '').slice(0, 6)}${Math.random()
    .toString(36)
    .slice(2, 8)}`
}
