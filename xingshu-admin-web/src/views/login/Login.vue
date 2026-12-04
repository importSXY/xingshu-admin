<script setup lang="ts">
/**
 * 账号密码登录（AUTH_MODE=local）
 * sso 模式自动跳转授权页，none 模式直接进入控制台，均不展示表单。
 */
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Lock, User } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { consumeRedirectTarget, redirectToSso } from '@/utils/sso'

const router = useRouter()
const auth = useAuthStore()

const formRef = ref<FormInstance>()
const loading = ref(false)
const checking = ref(true)
const form = reactive({ username: '', password: '' })

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名或邮箱', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

onMounted(async () => {
  try {
    // 登录页每次进入都重新确认模式，避免后端切换 AUTH_MODE 后前端状态过期
    await auth.ensureConfig(true)
  } catch {
    ElMessage.error('无法获取登录方式，请确认管理服务已启动')
    checking.value = false
    return
  }
  if (auth.mode === 'sso') {
    await redirectToSso()
    return
  }
  if (auth.mode === 'none') {
    router.replace(consumeRedirectTarget())
    return
  }
  checking.value = false
})

async function onSubmit() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  loading.value = true
  try {
    await auth.loginByPassword(form.username.trim(), form.password)
    ElMessage.success('登录成功')
    router.replace(consumeRedirectTarget())
  } catch {
    // 失败提示由 axios 的 BizError 统一弹出
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div v-if="checking" class="checking">
      <el-icon class="is-loading" :size="26"><Lock /></el-icon>
      <p>正在确认登录方式…</p>
    </div>

    <el-card v-else class="login-card" shadow="never">
      <div class="brand">
        <div class="brand-mark">星</div>
        <h1>星枢 MCP 网关控制台</h1>
        <p>MCP Service Registry &amp; Governance Console</p>
      </div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="onSubmit">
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

      <p class="hint">首次部署请使用引导管理员账号登录，随后在「用户管理」中为团队成员开号。</p>
    </el-card>
  </div>
</template>

<style scoped>
.login-page {
  height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--bg-canvas);
  color: var(--text-secondary);
}

.checking {
  text-align: center;
}

.checking p {
  margin-top: var(--space-4);
}

.login-card {
  width: 380px;
  border-radius: var(--radius-card);
  border: 1px solid var(--border-default);
  box-shadow: var(--shadow-card);
}

.brand {
  text-align: center;
  margin-bottom: var(--space-5);
}

.brand-mark {
  width: 44px;
  height: 44px;
  margin: 0 auto var(--space-3);
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-control);
  background: var(--el-color-primary);
  color: #fff;
  font-size: var(--text-lg);
  font-weight: 600;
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

.submit {
  width: 100%;
  margin-top: var(--space-2);
}

.hint {
  margin: var(--space-4) 0 0;
  font-size: var(--text-xs);
  line-height: 1.6;
  color: var(--text-tertiary);
  text-align: center;
}
</style>
