<script setup lang="ts">
/**
 * 登录页：
 * - 本地账号 / LDAP 身份源：账号密码表单（可按身份源切换）
 * - OIDC 身份源：点击按钮整页跳转至 IdP 授权，回调后携带一次性 ticket 返回，
 *   前端调用 exchange 换取平台 JWT 并回跳原目标页
 * - none 模式直接进入控制台，不展示表单。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Lock, Moon, Sunny, User } from '@/components/icons'
import { oauth2AuthorizeUrl, oidcAuthorizeUrl } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { useTheme } from '@/composables/theme'
import { consumeRedirectTarget } from '@/utils/auth'
import BrandMark from '@/components/BrandMark.vue'
import type { ProviderOption } from '@/types'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
/* 登录页在 AppLayout 之外，此前拿不到主题切换；现在与主框架共用同一份状态 */
const { isDark, toggleTheme } = useTheme()

const formRef = ref<FormInstance>()
const loading = ref(false)
const checking = ref(true)
const ssoLoading = ref<string | null>(null)
const form = reactive({ username: '', password: '', providerKey: '' })

const passwordProviders = computed(() => auth.providers.filter((p) => p.loginType === 'password'))
const ssoProviders = computed(() => auth.providers.filter((p) => p.loginType === 'redirect'))
const showPasswordForm = computed(() => auth.passwordLogin || passwordProviders.value.length > 0)
const showProviderSelect = computed(() => passwordProviders.value.length > 0)

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名或邮箱', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

onMounted(async () => {
  const ticket = typeof route.query.ticket === 'string' ? route.query.ticket : ''
  const ssoError = typeof route.query.ssoError === 'string' ? route.query.ssoError : ''
  try {
    // 登录页每次进入都重新确认模式与可用身份源，避免后端配置变更后前端状态过期
    await auth.ensureConfig(true)
  } catch {
    ElMessage.error('无法获取登录方式，请确认管理服务已启动')
    checking.value = false
    return
  }
  if (auth.mode === 'none') {
    router.replace(consumeRedirectTarget())
    return
  }
  if (ticket) {
    try {
      await auth.exchangeOidc(ticket)
      ElMessage.success('登录成功')
      router.replace(consumeRedirectTarget())
      return
    } catch {
      // 失败提示由 axios 的 BizError 统一弹出，清理 URL 后回落到登录表单
    }
    await router.replace({ path: route.path })
  }
  if (ssoError) {
    ElMessage.error(ssoError)
    await router.replace({ path: route.path })
  }
  if (!auth.passwordLogin && passwordProviders.value.length > 0) {
    form.providerKey = String(passwordProviders.value[0].id)
  }
  checking.value = false
})

async function onSubmit() {
  if (!formRef.value || !showPasswordForm.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  loading.value = true
  try {
    const providerId = form.providerKey ? Number(form.providerKey) : undefined
    await auth.loginByPassword(form.username.trim(), form.password, providerId)
    ElMessage.success('登录成功')
    router.replace(consumeRedirectTarget())
  } catch {
    // 失败提示由 axios 的 BizError 统一弹出
  } finally {
    loading.value = false
  }
}

function onSsoClick(provider: ProviderOption) {
  ssoLoading.value = provider.code
  // 整页跳转 IdP 授权，回调后回到登录页携带 ticket；sessionStorage 中保留原跳转目标
  window.location.href =
    provider.type === 'OAUTH2' ? oauth2AuthorizeUrl(provider.code) : oidcAuthorizeUrl(provider.code)
}
</script>

<template>
  <div class="login-page">
    <button
      type="button"
      class="theme-toggle"
      :aria-label="isDark ? '切换到亮色主题' : '切换到暗色主题'"
      :aria-pressed="isDark"
      @click="toggleTheme()"
    >
      <el-icon><Sunny v-if="isDark" /><Moon v-else /></el-icon>
    </button>

    <div v-if="checking" class="checking">
      <el-icon class="is-loading" :size="26"><Lock /></el-icon>
      <p>正在确认登录方式…</p>
    </div>

    <el-card v-else class="login-card" shadow="never">
      <div class="brand">
        <div class="brand-logo"><BrandMark :size="44" /></div>
        <h1>星枢 MCP 网关控制台</h1>
        <p>MCP Service Registry &amp; Governance Console</p>
      </div>

      <el-form
        v-if="showPasswordForm"
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        @submit.prevent="onSubmit"
      >
        <el-form-item v-if="showProviderSelect" label="登录方式" prop="providerKey">
          <el-select v-model="form.providerKey" size="large" class="provider-select" placeholder="选择身份源">
            <el-option v-if="auth.passwordLogin" label="本地账号" value="" />
            <el-option
              v-for="p in passwordProviders"
              :key="p.id"
              :label="`${p.name}（${p.type}）`"
              :value="String(p.id)"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" size="large" placeholder="用户名或邮箱" :prefix-icon="User"
                    autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input v-model="form.password" size="large" type="password" placeholder="密码" show-password
                    :prefix-icon="Lock" autocomplete="current-password" @keyup.enter="onSubmit" />
        </el-form-item>
        <el-button type="primary" size="large" class="submit" :loading="loading" @click="onSubmit">
          登 录
        </el-button>
      </el-form>

      <template v-if="ssoProviders.length > 0">
        <div v-if="showPasswordForm" class="divider"><span>或使用单点登录</span></div>
        <div class="sso-list">
          <el-button
            v-for="provider in ssoProviders"
            :key="provider.code"
            size="large"
            class="sso-btn"
            :loading="ssoLoading === provider.code"
            @click="onSsoClick(provider)"
          >
            {{ provider.name }}
          </el-button>
        </div>
      </template>

      <p v-if="showPasswordForm" class="hint">
        首次部署请使用引导管理员账号登录，随后在「用户管理」中为团队成员开号。
      </p>
      <p v-else-if="ssoProviders.length === 0" class="hint">暂无可用的登录方式，请联系管理员在「登录与认证」中配置。</p>
    </el-card>
  </div>
</template>

<style scoped>
.login-page {
  position: relative;
  height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-4);
  background: var(--bg-canvas);
  color: var(--text-secondary);
}
/* 登录页自带主题开关：暗色用户在不登录的情况下也能切回亮色 */
.theme-toggle {
  position: absolute;
  top: var(--space-4);
  right: var(--space-4);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  background: var(--bg-elevated);
  font-size: 17px;
  cursor: pointer;
  color: var(--text-secondary);
  transition:
    background var(--duration-hover) var(--ease-out-expo),
    color var(--duration-hover) var(--ease-out-expo);
}
.theme-toggle:hover {
  background: var(--bg-subtle);
  color: var(--text-primary);
}

.checking {
  text-align: center;
}

.checking p {
  margin-top: var(--space-4);
}

.login-card {
  width: min(380px, 100%);
  border-radius: var(--radius-card);
  border: 1px solid var(--border-default);
  box-shadow: var(--shadow-card);
}

.brand {
  text-align: center;
  margin-bottom: var(--space-5);
}

.brand-logo {
  display: flex;
  justify-content: center;
  margin-bottom: var(--space-3);
}

.brand h1 {
  margin: 0;
  font-size: var(--text-md);
  font-weight: 600;
  color: var(--text-primary);
}

.brand p {
  margin: var(--space-2) 0 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}

.provider-select {
  width: 100%;
}

.submit {
  width: 100%;
  margin-top: var(--space-2);
}

.divider {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin: var(--space-4) 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
}
.divider::before,
.divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--border-default);
}

.sso-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.sso-btn {
  width: 100%;
}

.hint {
  margin: var(--space-4) 0 0;
  font-size: var(--text-xs);
  line-height: 1.6;
  color: var(--text-tertiary);
  text-align: center;
}
</style>
