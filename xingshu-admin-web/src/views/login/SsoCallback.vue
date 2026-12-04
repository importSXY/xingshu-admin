<script setup lang="ts">
/**
 * SSO 回调（§2）：取 code → 调后端换平台 JWT → 存 sessionStorage → 回跳原目标页
 */
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Loading } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { LOGOUT_KEY, consumeLoggedOut, consumeRedirectTarget, redirectToLogin } from '@/utils/sso'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const errorMsg = ref('')

onMounted(async () => {
  const code = route.query.code as string
  if (!code) {
    // 主动退出 → 会话已注销，按当前认证模式回到登录入口
    if (consumeLoggedOut()) {
      await redirectToLogin('/')
      return
    }
    errorMsg.value = '缺少授权码，请重新登录'
    return
  }
  try {
    sessionStorage.removeItem(LOGOUT_KEY)
    await auth.loginByCode(code)
    router.replace(consumeRedirectTarget())
  } catch {
    errorMsg.value = '登录失败，请稍后重试'
  }
})
</script>

<template>
  <div class="callback-page">
    <div v-if="!errorMsg" class="loading">
      <el-icon class="is-loading" :size="28"><Loading /></el-icon>
      <p>正在登录，请稍候…</p>
    </div>
    <div v-else class="error">
      <p>{{ errorMsg }}</p>
      <el-button type="primary" @click="router.replace('/')">返回首页</el-button>
    </div>
  </div>
</template>

<style scoped>
.callback-page {
  height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--bg-canvas);
  color: var(--text-secondary);
}
.loading {
  text-align: center;
}
.loading p,
.error p {
  margin-top: var(--space-4);
}
</style>
