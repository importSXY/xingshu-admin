/**
 * v-perm 指令（§2）：按角色/权限点控制按钮显隐
 * 用法：v-perm="'developer'" 或 v-perm="['admin','developer']"
 * 角色层级 admin > developer > viewer，满足「不低于指定角色」即显示。
 */
import type { App, Directive } from 'vue'
import { useAuthStore } from '@/stores/auth'
import type { RoleCode } from '@/types'

const permDirective: Directive<HTMLElement, RoleCode | RoleCode[]> = {
  mounted(el, binding) {
    const auth = useAuthStore()
    if (!auth.hasRole(binding.value)) {
      el.parentNode?.removeChild(el)
    }
  }
}

export function setupDirectives(app: App) {
  app.directive('perm', permDirective)
}
