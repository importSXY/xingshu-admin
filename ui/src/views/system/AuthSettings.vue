<script setup lang="ts">
/**
 * 系统设置 → 登录与认证：外部身份源（LDAP / OIDC）配置
 * 平台自建账号始终可用；外部身份源启用后自动出现在登录页。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { systemApi } from '@/api/system'
import { display, timeText } from '@/utils/format'
import type { IdentityProviderPayload, IdentityProviderType, IdentityProviderView, RoleCode } from '@/types'

const ROLE_LABEL: Record<RoleCode, string> = { admin: '管理员', developer: '研发', viewer: '只读' }
const ROLE_LIST = Object.keys(ROLE_LABEL) as RoleCode[]

const loading = ref(true)
const loadError = ref('')
const rows = ref<IdentityProviderView[]>([])

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    rows.value = (await systemApi.identityProviders()) ?? []
  } catch {
    loadError.value = '读取身份源列表失败'
    rows.value = []
  } finally {
    loading.value = false
  }
}
onMounted(load)

const enabledCount = computed(() => rows.value.filter((r) => r.enabled).length)
const ldapCount = computed(() => rows.value.filter((r) => r.type === 'LDAP').length)
const oidcCount = computed(() => rows.value.filter((r) => r.type === 'OIDC').length)
const oauth2Count = computed(() => rows.value.filter((r) => r.type === 'OAUTH2').length)

function endpointSummary(row: IdentityProviderView): string {
  const cfg = row.config || {}
  if (row.type === 'LDAP') {
    const host = String(cfg.host ?? '')
    const port = cfg.port != null && cfg.port !== '' ? `:${cfg.port}` : ''
    return host ? `${host}${port}` : '--'
  }
  if (row.type === 'OAUTH2') {
    return String(cfg.authorizationEndpoint ?? '') || '--'
  }
  return String(cfg.issuer ?? '') || String(cfg.authorizationEndpoint ?? '') || '--'
}
function typeLabel(type: IdentityProviderType): string {
  if (type === 'LDAP') return 'LDAP / AD'
  if (type === 'OAUTH2') return 'OAuth2 单点登录'
  return 'OIDC 单点登录'
}

async function toggle(row: IdentityProviderView, enabled: boolean) {
  try {
    const updated = await systemApi.enableIdentityProvider(row.id, enabled)
    Object.assign(row, updated)
    ElMessage.success(enabled ? `已启用「${row.name}」` : `已停用「${row.name}」`)
  } catch {
    load()
  }
}

async function remove(row: IdentityProviderView) {
  try {
    await ElMessageBox.confirm(
      `删除身份源「${row.name}」后，已绑定到该身份源的外部账号关联也将清除，确定删除吗？`,
      '删除身份源',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await systemApi.removeIdentityProvider(row.id)
    ElMessage.success('已删除')
    await load()
  } catch {
    /* 拦截器已提示 */
  }
}

/* ---- 新增 / 编辑表单 ---- */
const dialogVisible = ref(false)
const editing = ref<IdentityProviderView | null>(null)
const saving = ref(false)

interface AuthFormState {
  code: string
  name: string
  type: IdentityProviderType
  enabled: boolean
  sortOrder: number
  secret: string
  host: string
  port: string
  baseDn: string
  userDnPattern: string
  bindDn: string
  userSearchFilter: string
  sslEnabled: boolean
  startTls: boolean
  connectTimeoutMs: number
  readTimeoutMs: number
  ldapUsernameAttr: string
  ldapEmailAttr: string
  ldapNameAttr: string
  ldapExternalIdAttr: string
  issuer: string
  authorizationEndpoint: string
  tokenEndpoint: string
  jwksEndpoint: string
  userinfoEndpoint: string
  profileEndpoint: string
  oauth2Scope: string
  oauth2DataPrefix: string
  clientId: string
  redirectUri: string
  scopes: string
  oidcUsernameClaim: string
  oidcEmailClaim: string
  oidcNameClaim: string
  oidcExternalIdClaim: string
  defaultRole: RoleCode
  autoProvision: boolean
  allowedEmailDomains: string
}

function emptyForm(): AuthFormState {
  return {
    code: '', name: '', type: 'LDAP', enabled: true, sortOrder: 0, secret: '',
    host: '', port: '389', baseDn: '', userDnPattern: 'uid={0},ou=users',
    bindDn: '', userSearchFilter: '(uid={0})', sslEnabled: false, startTls: false,
    connectTimeoutMs: 3000, readTimeoutMs: 3000,
    ldapUsernameAttr: 'uid', ldapEmailAttr: 'mail', ldapNameAttr: 'cn', ldapExternalIdAttr: 'entryUUID',
    issuer: '', authorizationEndpoint: '', tokenEndpoint: '', jwksEndpoint: '', userinfoEndpoint: '',
    profileEndpoint: '', oauth2Scope: '', oauth2DataPrefix: 'data',
    clientId: '', redirectUri: '', scopes: 'openid,profile,email',
    oidcUsernameClaim: 'preferred_username', oidcEmailClaim: 'email', oidcNameClaim: 'name', oidcExternalIdClaim: 'empId',
    defaultRole: 'viewer', autoProvision: true, allowedEmailDomains: ''
  }
}

const form = reactive<AuthFormState>(emptyForm())

function fillForm(row: IdentityProviderView) {
  const cfg = (row.config || {}) as Record<string, unknown>
  const attr = (cfg.attributeMapping || {}) as Record<string, unknown>
  const str = (v: unknown, fallback = '') => (v == null ? fallback : String(v))
  const isOauth2 = row.type === 'OAUTH2'
  Object.assign(form, emptyForm(), {
    code: row.code,
    name: row.name,
    type: row.type,
    enabled: row.enabled,
    sortOrder: row.sortOrder ?? 0,
    secret: '',
    host: str(cfg.host),
    port: str(cfg.port, '389'),
    baseDn: str(cfg.baseDn),
    userDnPattern: str(cfg.userDnPattern),
    bindDn: str(cfg.bindDn),
    userSearchFilter: str(cfg.userSearchFilter),
    sslEnabled: Boolean(cfg.sslEnabled),
    startTls: Boolean(cfg.startTls),
    connectTimeoutMs: Number(cfg.connectTimeoutMs ?? 3000),
    readTimeoutMs: Number(cfg.readTimeoutMs ?? 3000),
    ldapUsernameAttr: str(attr.username, 'uid'),
    ldapEmailAttr: str(attr.email, 'mail'),
    ldapNameAttr: str(attr.name, 'cn'),
    ldapExternalIdAttr: str(attr.externalId, 'entryUUID'),
    issuer: str(cfg.issuer),
    authorizationEndpoint: str(cfg.authorizationEndpoint),
    tokenEndpoint: str(cfg.tokenEndpoint),
    jwksEndpoint: str(cfg.jwksEndpoint),
    userinfoEndpoint: str(cfg.userinfoEndpoint),
    profileEndpoint: str(cfg.profileEndpoint),
    oauth2Scope: str(cfg.scope),
    oauth2DataPrefix: str(cfg.userInfoDataPrefix, 'data'),
    clientId: str(cfg.clientId),
    redirectUri: str(cfg.redirectUri),
    scopes: Array.isArray(cfg.scopes) ? (cfg.scopes as unknown[]).join(',') : str(cfg.scopes, 'openid,profile,email'),
    oidcUsernameClaim: str(cfg.usernameClaim, isOauth2 ? 'email' : 'preferred_username'),
    oidcEmailClaim: str(cfg.emailClaim, 'email'),
    oidcNameClaim: str(cfg.nameClaim, isOauth2 ? 'empName' : 'name'),
    oidcExternalIdClaim: str(cfg.externalIdClaim, 'empId'),
    defaultRole: (str(cfg.defaultRole, 'viewer') as RoleCode) || 'viewer',
    autoProvision: cfg.autoProvision == null ? true : Boolean(cfg.autoProvision),
    allowedEmailDomains: Array.isArray(cfg.allowedEmailDomains)
      ? (cfg.allowedEmailDomains as unknown[]).join(',')
      : str(cfg.allowedEmailDomains)
  })
}

function openDialog(row?: IdentityProviderView) {
  editing.value = row ?? null
  if (row) fillForm(row)
  else Object.assign(form, emptyForm())
  dialogVisible.value = true
}

function onTypeChange(type: IdentityProviderType) {
  if (type === 'LDAP') {
    if (!form.port) form.port = form.sslEnabled ? '636' : '389'
  } else if (type === 'OAUTH2') {
    if (!form.oidcUsernameClaim || form.oidcUsernameClaim === 'preferred_username') form.oidcUsernameClaim = 'email'
    if (!form.oidcEmailClaim) form.oidcEmailClaim = 'email'
    if (!form.oidcNameClaim || form.oidcNameClaim === 'name') form.oidcNameClaim = 'empName'
    if (!form.oidcExternalIdClaim) form.oidcExternalIdClaim = 'empId'
  } else {
    if (!form.scopes) form.scopes = 'openid,profile,email'
    if (!form.oidcUsernameClaim || form.oidcUsernameClaim === 'email') form.oidcUsernameClaim = 'preferred_username'
    if (!form.oidcNameClaim || form.oidcNameClaim === 'empName') form.oidcNameClaim = 'name'
  }
}

const secretPlaceholder = computed(() => {
  const e = editing.value
  if (e?.hasSecret) return `已登记 ${e.secretHint || '****'}，留空表示不修改`
  if (form.type === 'LDAP') return '服务账号密码（未填写 bindDn 时可留空）'
  if (form.type === 'OAUTH2') return 'AppSecret / client_secret（按公司 SSO 要求填写）'
  return 'Client Secret（公共客户端可留空）'
})

const redirectHint = computed(() => {
  if (form.redirectUri.trim()) return form.redirectUri.trim()
  const code = form.code.trim() || '{code}'
  const prefix = form.type === 'OAUTH2' ? 'oauth2' : 'oidc'
  return `${window.location.origin}/api/v1/auth/${prefix}/${code}/callback`
})

function splitList(value: string): string[] {
  return value.split(/[,，\n]/).map((s) => s.trim()).filter(Boolean)
}

function compact(config: Record<string, unknown>): Record<string, unknown> {
  Object.keys(config).forEach((k) => {
    if (config[k] === undefined) delete config[k]
  })
  return config
}

function buildConfig(): Record<string, unknown> {
  const domains = splitList(form.allowedEmailDomains)
  if (form.type === 'LDAP') {
    return compact({
      host: form.host.trim(),
      port: form.port.trim() ? Number(form.port.trim()) : undefined,
      baseDn: form.baseDn.trim(),
      userDnPattern: form.userDnPattern.trim() || undefined,
      bindDn: form.bindDn.trim() || undefined,
      userSearchFilter: form.userSearchFilter.trim() || undefined,
      sslEnabled: form.sslEnabled,
      startTls: form.startTls,
      connectTimeoutMs: Number(form.connectTimeoutMs) || 3000,
      readTimeoutMs: Number(form.readTimeoutMs) || 3000,
      attributeMapping: {
        username: form.ldapUsernameAttr.trim() || 'uid',
        email: form.ldapEmailAttr.trim() || 'mail',
        name: form.ldapNameAttr.trim() || 'cn',
        externalId: form.ldapExternalIdAttr.trim() || 'entryUUID'
      },
      defaultRole: form.defaultRole,
      autoProvision: form.autoProvision,
      allowedEmailDomains: domains
    })
  }
  if (form.type === 'OAUTH2') {
    return compact({
      authorizationEndpoint: form.authorizationEndpoint.trim(),
      tokenEndpoint: form.tokenEndpoint.trim(),
      profileEndpoint: form.profileEndpoint.trim(),
      clientId: form.clientId.trim(),
      redirectUri: form.redirectUri.trim() || undefined,
      scope: form.oauth2Scope.trim() || undefined,
      userInfoDataPrefix: form.oauth2DataPrefix.trim(),
      externalIdClaim: form.oidcExternalIdClaim.trim() || 'empId',
      usernameClaim: form.oidcUsernameClaim.trim() || 'email',
      emailClaim: form.oidcEmailClaim.trim() || 'email',
      nameClaim: form.oidcNameClaim.trim() || 'empName',
      defaultRole: form.defaultRole,
      autoProvision: form.autoProvision,
      allowedEmailDomains: domains
    })
  }
  return compact({
    issuer: form.issuer.trim() || undefined,
    authorizationEndpoint: form.authorizationEndpoint.trim() || undefined,
    tokenEndpoint: form.tokenEndpoint.trim() || undefined,
    jwksEndpoint: form.jwksEndpoint.trim() || undefined,
    userinfoEndpoint: form.userinfoEndpoint.trim() || undefined,
    clientId: form.clientId.trim(),
    redirectUri: form.redirectUri.trim() || undefined,
    scopes: splitList(form.scopes),
    usernameClaim: form.oidcUsernameClaim.trim() || 'preferred_username',
    emailClaim: form.oidcEmailClaim.trim() || 'email',
    nameClaim: form.oidcNameClaim.trim() || 'name',
    defaultRole: form.defaultRole,
    autoProvision: form.autoProvision,
    allowedEmailDomains: domains
  })
}

function buildPayload(): IdentityProviderPayload {
  return {
    id: editing.value?.id,
    code: form.code.trim().toLowerCase(),
    name: form.name.trim(),
    type: form.type,
    enabled: form.enabled,
    sortOrder: Number(form.sortOrder) || 0,
    config: buildConfig(),
    secret: form.secret.trim() || undefined
  }
}

function validateForm(): string {
  const code = form.code.trim().toLowerCase()
  if (!/^[a-z0-9][a-z0-9_-]{1,63}$/.test(code)) {
    return '标识仅支持小写字母、数字、下划线和中划线，长度 2-64，且以字母或数字开头'
  }
  if (!form.name.trim()) return '请填写身份源名称'
  if (form.type === 'LDAP') {
    if (!form.host.trim()) return '请填写 LDAP 主机地址'
    if (!form.baseDn.trim()) return '请填写 Base DN'
    if (!form.userDnPattern.trim() && !form.bindDn.trim()) return '需填写「用户 DN 模板」或「服务账号 DN」之一'
    if (!form.userDnPattern.trim() && !form.userSearchFilter.trim()) return '使用服务账号搜索时必须填写用户搜索过滤器'
    if (form.bindDn.trim() && !editing.value?.hasSecret && !form.secret.trim()) {
      return '填写了服务账号 DN 时需同时填写服务账号密码'
    }
    const port = Number(form.port.trim())
    if (form.port.trim() && (!Number.isInteger(port) || port <= 0 || port > 65535)) {
      return '端口需为 1-65535 之间的整数'
    }
    return ''
  }
  if (form.type === 'OAUTH2') {
    if (!form.clientId.trim()) return '请填写 AppID（clientId）'
    if (!/^https?:\/\//i.test(form.authorizationEndpoint.trim())) return '授权端点需以 http:// 或 https:// 开头'
    if (!/^https?:\/\//i.test(form.tokenEndpoint.trim())) return '令牌端点需以 http:// 或 https:// 开头'
    if (!/^https?:\/\//i.test(form.profileEndpoint.trim())) return '用户信息端点需以 http:// 或 https:// 开头'
    return ''
  }
  if (!form.clientId.trim()) return '请填写 Client ID'
  if (form.issuer.trim() && !/^https?:\/\//i.test(form.issuer.trim())) {
    return 'Issuer 需以 http:// 或 https:// 开头'
  }
  if (!form.issuer.trim() && !form.authorizationEndpoint.trim()) return '需填写 Issuer，或至少填写授权端点'
  if (!form.issuer.trim() && (!form.tokenEndpoint.trim() || !form.jwksEndpoint.trim())) {
    return '未填写 Issuer 时，需同时填写授权端点、令牌端点与 JWKS 端点'
  }
  return ''
}

async function save() {
  const err = validateForm()
  if (err) {
    ElMessage.warning(err)
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await systemApi.updateIdentityProvider(editing.value.id, buildPayload())
      ElMessage.success('已保存')
    } else {
      await systemApi.createIdentityProvider(buildPayload())
      ElMessage.success('已创建')
    }
    dialogVisible.value = false
    await load()
  } catch {
    /* 拦截器已提示 */
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="console">
    <div class="head">
      <div>
        <h1>登录与认证</h1>
        <div class="sub">配置 LDAP / OIDC 等外部身份源，启用后自动出现在登录页；平台自建账号保持不变</div>
      </div>
      <div class="acts">
        <button class="btn" type="button" :disabled="loading" @click="load">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="btn pri" type="button" @click="openDialog()">添加身份源</button>
      </div>
    </div>

    <div v-if="loadError" class="alert">
      <span class="d"></span>
      <b>{{ loadError }}</b>
      <em>确认管理服务可访问后重试</em>
      <button class="btn" type="button" @click="load">重试</button>
    </div>

    <div class="metrics">
      <div class="metric">
        <div class="lb">身份源<span>全部</span></div>
        <div class="val">{{ rows.length }}<small>个</small></div>
        <div class="ft">页面可配置的外部身份源</div>
      </div>
      <div class="metric">
        <div class="lb">已启用<span>生效</span></div>
        <div class="val">{{ enabledCount }}<small>个</small></div>
        <div class="ft">{{ enabledCount ? '登录页已展示对应入口' : '登录页仅展示平台自建账号登录' }}</div>
      </div>
      <div class="metric">
        <div class="lb">LDAP / OIDC / OAuth2<span>类型</span></div>
        <div class="val">{{ ldapCount }}<small> / </small>{{ oidcCount }}<small> / </small>{{ oauth2Count }}</div>
        <div class="ft">LDAP 走账号密码，OIDC 与 OAuth2 走单点跳转</div>
      </div>
    </div>

    <div class="card">
      <div class="ch pad">
        <h2>身份源列表</h2>
        <span class="hint">凭据加密存储，仅回显掩码 · 停用后登录页不再出现该入口</span>
        <div class="r"><span>{{ rows.length }} 条</span></div>
      </div>
      <table>
        <thead>
          <tr>
            <th>名称 / 标识</th>
            <th>类型</th>
            <th>接入地址</th>
            <th>凭据</th>
            <th>启用</th>
            <th>最近更新</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td>
              <div class="sname">{{ display(row.name) }}</div>
              <div class="mono dim">{{ row.code }}</div>
            </td>
            <td>
              <span class="st" :class="row.type === 'LDAP' ? 'ok' : 'dim'"><i></i>{{ typeLabel(row.type) }}</span>
            </td>
            <td class="mono dim provider-endpoint" :title="endpointSummary(row)">{{ endpointSummary(row) }}</td>
            <td>
              <span v-if="row.hasSecret" class="mono dim">{{ row.secretHint || '****' }}</span>
              <span v-else class="mono dim">未登记</span>
            </td>
            <td>
              <el-switch
                :model-value="row.enabled"
                size="small"
                @change="(v: string | number | boolean) => toggle(row, Boolean(v))"
              />
            </td>
            <td class="dim">{{ timeText(row.updatedAt) }}</td>
            <td>
              <div class="row-act txt">
                <button type="button" @click="openDialog(row)">编辑</button>
                <button type="button" class="danger" @click="remove(row)">删除</button>
              </div>
            </td>
          </tr>
          <tr v-if="loading && !rows.length">
            <td colspan="7"><div class="empty">正在读取身份源列表…</div></td>
          </tr>
          <tr v-else-if="!rows.length">
            <td colspan="7">
              <div class="empty">
                {{ loadError ? '读取失败' : '尚未配置外部身份源，点击「添加身份源」接入 LDAP / OIDC / OAuth2' }}
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <el-dialog v-model="dialogVisible" :title="editing ? '编辑身份源' : '添加身份源'" width="680px" top="6vh">
      <el-form label-position="top" class="auth-form">
        <div class="form-row">
          <el-form-item label="名称" required class="grow">
            <el-input v-model="form.name" placeholder="如：企业 LDAP / 公司统一登录" maxlength="128" />
          </el-form-item>
          <el-form-item label="标识" required class="grow">
            <el-input
              v-model="form.code"
              placeholder="corp-ldap（小写字母数字_-）"
              :disabled="Boolean(editing)"
              class="mono-input"
            />
          </el-form-item>
        </div>

        <div class="form-row">
          <el-form-item label="类型" required class="grow">
            <el-select v-model="form.type" style="width: 100%" @change="onTypeChange">
              <el-option label="LDAP / AD（账号密码登录）" value="LDAP" />
              <el-option label="OIDC 单点登录（跳转 IdP）" value="OIDC" />
              <el-option label="OAuth2 单点登录（授权码模式，无发现文档）" value="OAUTH2" />
            </el-select>
          </el-form-item>
          <el-form-item label="排序" class="sort-item">
            <el-input-number v-model="form.sortOrder" :min="0" :max="999" controls-position="right" style="width: 100%" />
          </el-form-item>
          <el-form-item label="启用" class="switch-item">
            <el-switch v-model="form.enabled" />
          </el-form-item>
        </div>

        <template v-if="form.type === 'LDAP'">
          <div class="sec-title">连接配置</div>
          <div class="form-row">
            <el-form-item label="主机" required class="grow">
              <el-input v-model="form.host" placeholder="ldap.example.com 或 ldaps://ldap.example.com" class="mono-input" />
            </el-form-item>
            <el-form-item label="端口" class="sort-item">
              <el-input v-model="form.port" placeholder="389 / 636" class="mono-input" />
            </el-form-item>
          </div>
          <el-form-item label="Base DN" required>
            <el-input v-model="form.baseDn" placeholder="dc=example,dc=com" class="mono-input" />
          </el-form-item>
          <div class="form-row">
            <el-form-item label="加密方式" class="grow">
              <el-checkbox v-model="form.sslEnabled">LDAPS</el-checkbox>
              <el-checkbox v-model="form.startTls" :disabled="form.sslEnabled">StartTLS</el-checkbox>
            </el-form-item>
            <el-form-item label="连接 / 读取超时(ms)" class="grow">
              <el-input-number v-model="form.connectTimeoutMs" :min="500" :max="30000" :step="500" controls-position="right" style="width: 110px" />
              <span class="sep">/</span>
              <el-input-number v-model="form.readTimeoutMs" :min="500" :max="30000" :step="500" controls-position="right" style="width: 110px" />
            </el-form-item>
          </div>

          <div class="sec-title">用户查找与认证</div>
          <el-form-item label="用户 DN 模板（直接 bind 模式）">
            <el-input v-model="form.userDnPattern" placeholder="uid={0},ou=users" class="mono-input" />
          </el-form-item>
          <div class="form-row">
            <el-form-item label="服务账号 DN（搜索模式）" class="grow">
              <el-input v-model="form.bindDn" placeholder="cn=admin,dc=example,dc=com，可留空匿名搜索" class="mono-input" />
            </el-form-item>
            <el-form-item label="用户搜索过滤器" class="grow">
              <el-input v-model="form.userSearchFilter" placeholder="(|(uid={0})(mail={0}))" class="mono-input" />
            </el-form-item>
          </div>
          <el-form-item label="服务账号密码 / 绑定凭据">
            <el-input
              v-model="form.secret"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="secretPlaceholder"
            />
            <div class="tip">敏感凭据加密存储，保存后不回显明文；编辑时留空表示沿用已登记的凭据。</div>
          </el-form-item>

          <div class="sec-title">属性映射</div>
          <div class="form-row four">
            <el-form-item label="用户名">
              <el-input v-model="form.ldapUsernameAttr" placeholder="uid" class="mono-input" />
            </el-form-item>
            <el-form-item label="邮箱">
              <el-input v-model="form.ldapEmailAttr" placeholder="mail" class="mono-input" />
            </el-form-item>
            <el-form-item label="姓名">
              <el-input v-model="form.ldapNameAttr" placeholder="cn" class="mono-input" />
            </el-form-item>
            <el-form-item label="外部唯一 ID">
              <el-input v-model="form.ldapExternalIdAttr" placeholder="entryUUID" class="mono-input" />
            </el-form-item>
          </div>
        </template>

        <template v-else-if="form.type === 'OIDC'">
          <div class="sec-title">IdP 配置</div>
          <el-form-item label="Issuer（推荐，自动发现端点）">
            <el-input v-model="form.issuer" placeholder="https://sso.example.com/realms/corp（服务端需可访问）" class="mono-input" />
          </el-form-item>
          <div class="form-row">
            <el-form-item label="Client ID" required class="grow">
              <el-input v-model="form.clientId" placeholder="xingshu-admin" class="mono-input" />
            </el-form-item>
            <el-form-item label="Client Secret" class="grow">
              <el-input
                v-model="form.secret"
                type="password"
                show-password
                autocomplete="new-password"
                :placeholder="secretPlaceholder"
              />
            </el-form-item>
          </div>
          <div class="tip">回调地址：<span class="mono">{{ redirectHint }}</span>。未填写 Issuer 时需完整填写以下端点；填写 Issuer 时留空项将自动从发现文档补齐。</div>
          <div class="form-row">
            <el-form-item label="授权端点" class="grow">
              <el-input v-model="form.authorizationEndpoint" placeholder="自动发现" class="mono-input" />
            </el-form-item>
            <el-form-item label="令牌端点" class="grow">
              <el-input v-model="form.tokenEndpoint" placeholder="自动发现" class="mono-input" />
            </el-form-item>
          </div>
          <div class="form-row">
            <el-form-item label="JWKS 端点" class="grow">
              <el-input v-model="form.jwksEndpoint" placeholder="自动发现" class="mono-input" />
            </el-form-item>
            <el-form-item label="UserInfo 端点" class="grow">
              <el-input v-model="form.userinfoEndpoint" placeholder="选填" class="mono-input" />
            </el-form-item>
          </div>
          <div class="form-row">
            <el-form-item label="Scopes" class="grow">
              <el-input v-model="form.scopes" placeholder="openid,profile,email" class="mono-input" />
            </el-form-item>
            <el-form-item label="回调地址覆盖" class="grow">
              <el-input v-model="form.redirectUri" placeholder="留空按平台配置自动推导" class="mono-input" />
            </el-form-item>
          </div>

          <div class="sec-title">声明映射</div>
          <div class="form-row three">
            <el-form-item label="用户名 Claim">
              <el-input v-model="form.oidcUsernameClaim" placeholder="preferred_username" class="mono-input" />
            </el-form-item>
            <el-form-item label="邮箱 Claim">
              <el-input v-model="form.oidcEmailClaim" placeholder="email" class="mono-input" />
            </el-form-item>
            <el-form-item label="姓名 Claim">
              <el-input v-model="form.oidcNameClaim" placeholder="name" class="mono-input" />
            </el-form-item>
          </div>
        </template>

        <template v-else>
          <div class="sec-title">OAuth2 接口配置（对应夜莺 OAuth2 三个端点，无需发现文档）</div>
          <div class="form-row">
            <el-form-item label="AppID（clientId）" required class="grow">
              <el-input v-model="form.clientId" placeholder="接入文档中的 appid" class="mono-input" />
            </el-form-item>
            <el-form-item label="AppSecret（client_secret）" class="grow">
              <el-input
                v-model="form.secret"
                type="password"
                show-password
                autocomplete="new-password"
                :placeholder="secretPlaceholder"
              />
            </el-form-item>
          </div>
          <div class="tip">
            回调地址：<span class="mono">{{ redirectHint }}</span>（需在公司 SSO 侧登记）。授权跳转传 appid + redirect_uri（填了 Scope 才附带 scope）；换取令牌传 code + appid + client_secret。
          </div>
          <el-form-item label="授权端点" required>
            <el-input v-model="form.authorizationEndpoint" placeholder="https://sso.example.com/oauth2.0/authorize" class="mono-input" />
          </el-form-item>
          <el-form-item label="令牌端点" required>
            <el-input v-model="form.tokenEndpoint" placeholder="https://sso.example.com/oauth2.0/accessToken" class="mono-input" />
          </el-form-item>
          <el-form-item label="用户信息端点" required>
            <el-input v-model="form.profileEndpoint" placeholder="https://sso.example.com/oauth2.0/profile" class="mono-input" />
          </el-form-item>
          <div class="form-row">
            <el-form-item label="Scope（可选）" class="grow">
              <el-input v-model="form.oauth2Scope" placeholder="留空不传 scope；如 profile,email" class="mono-input" />
            </el-form-item>
            <el-form-item label="数据节点" class="grow">
              <el-input v-model="form.oauth2DataPrefix" placeholder="data（留空则直接取根对象）" class="mono-input" />
            </el-form-item>
          </div>
          <el-form-item label="回调地址覆盖">
            <el-input v-model="form.redirectUri" placeholder="留空按平台配置自动推导" class="mono-input" />
          </el-form-item>
          <div class="tip">数据节点：用户信息 JSON 中承载业务字段的节点名（如 data）；节点不存在时自动回退为根对象。</div>

          <div class="sec-title">用户信息字段映射</div>
          <div class="form-row four">
            <el-form-item label="唯一标识字段">
              <el-input v-model="form.oidcExternalIdClaim" placeholder="empId" class="mono-input" />
            </el-form-item>
            <el-form-item label="用户名字段">
              <el-input v-model="form.oidcUsernameClaim" placeholder="email" class="mono-input" />
            </el-form-item>
            <el-form-item label="邮箱字段">
              <el-input v-model="form.oidcEmailClaim" placeholder="email" class="mono-input" />
            </el-form-item>
            <el-form-item label="姓名字段">
              <el-input v-model="form.oidcNameClaim" placeholder="empName" class="mono-input" />
            </el-form-item>
          </div>
          <div class="tip">用户信息接口返回 JSON 字段名；唯一标识优先取 empId，为空时自动回退 email。</div>
        </template>

        <div class="sec-title">首次登录策略</div>
        <div class="form-row">
          <el-form-item label="默认角色" class="grow">
            <el-select v-model="form.defaultRole" style="width: 100%">
              <el-option v-for="(label, code) in ROLE_LABEL" :key="code" :label="label" :value="code" />
            </el-select>
          </el-form-item>
          <el-form-item label="允许的邮箱域名" class="grow">
            <el-input v-model="form.allowedEmailDomains" placeholder="example.com,corp.cn（留空不限）" />
          </el-form-item>
        </div>
        <el-form-item>
          <el-checkbox v-model="form.autoProvision">首次登录未绑定平台账号时自动建档</el-checkbox>
          <div class="tip">关闭后仅允许已绑定过平台账号的外部身份登录；开启后按指定角色自动创建账号并绑定。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存修改' : '添加身份源' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.provider-endpoint {
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.row-act.txt button.danger {
  color: var(--danger, #dc2626);
}
.form-row {
  display: flex;
  gap: 12px;
}
.form-row .grow {
  flex: 1;
  min-width: 0;
}
.form-row .sort-item {
  width: 120px;
  flex: none;
}
.form-row .switch-item {
  width: 64px;
  flex: none;
}
.form-row.four > *,
.form-row.three > * {
  flex: 1;
  min-width: 0;
}
.sec-title {
  margin: 4px 0 10px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-dim, #6b7280);
  letter-spacing: 0.02em;
}
.tip {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-dim, #6b7280);
}
.sep {
  margin: 0 4px;
  color: var(--text-dim, #6b7280);
}
</style>
