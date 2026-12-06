/**
 * 明暗主题（全站唯一入口）
 *
 * 为什么不在 AppLayout 里做：登录页不在 AppLayout 内，主题会丢；
 * 且挂载后才读 localStorage 会先闪一帧亮色。
 * 现在的时序：index.html 内联脚本 → main.ts initTheme() → 任意组件 useTheme()。
 */
import { ref } from 'vue'

const THEME_KEY = 'ui-theme'

/** 与 index.html 内联脚本共用同一个 key */
export const THEME_STORAGE_KEY = THEME_KEY

const isDark = ref(false)

function readSaved(): 'light' | 'dark' | null {
  try {
    const saved = localStorage.getItem(THEME_KEY)
    return saved === 'light' || saved === 'dark' ? saved : null
  } catch {
    return null
  }
}

function systemPrefersDark(): boolean {
  return typeof window !== 'undefined' && window.matchMedia?.('(prefers-color-scheme: dark)').matches
}

/** 初始主题：显式选择优先，其次跟随系统 */
function resolveInitial(): 'light' | 'dark' {
  return readSaved() ?? (systemPrefersDark() ? 'dark' : 'light')
}

/** 切换并持久化（用户显式操作） */
export function applyTheme(dark: boolean) {
  isDark.value = dark
  document.documentElement.classList.toggle('dark', dark)
  try {
    localStorage.setItem(THEME_KEY, dark ? 'dark' : 'light')
  } catch {
    /* 隐私模式下不可写，仅本会话生效 */
  }
}

/** main.ts 挂载前调用，与 index.html 内联脚本保持同一套规则（只应用，不写回） */
export function initTheme() {
  const dark = resolveInitial() === 'dark'
  isDark.value = dark
  document.documentElement.classList.toggle('dark', dark)
}

export function useTheme() {
  return {
    isDark,
    applyTheme,
    toggleTheme: () => applyTheme(!isDark.value)
  }
}
