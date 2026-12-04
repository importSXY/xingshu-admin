<script setup lang="ts">
/**
 * 空态三段式（§4.8）：1.5px 线性图标 + 场景化一句话 + 主操作
 * 用法：<EmptyState title="还没有工具" desc="从 YApi 批量导入，或手动创建第一个。"><el-button>…</el-button></EmptyState>
 */
withDefaults(
  defineProps<{
    title?: string
    desc?: string
    /** 紧凑档：嵌在表格/卡片等小区域时用，减小留白 */
    compact?: boolean
  }>(),
  { title: '暂无数据', desc: '', compact: false }
)
</script>

<template>
  <div class="empty-state" :class="{ compact }">
    <span class="empty-tray" aria-hidden="true">
      <svg class="empty-icon" viewBox="0 0 48 48" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round">
        <rect x="6" y="10" width="36" height="28" rx="3" />
        <path d="M6 18h36" />
        <path d="M16 26h10M16 31h16" opacity="0.5" />
      </svg>
    </span>
    <p class="empty-title">{{ title }}</p>
    <p v-if="desc" class="empty-desc">{{ desc }}</p>
    <div v-if="$slots.default" class="empty-actions">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: var(--space-12) var(--space-6);
  color: var(--text-tertiary);
  text-align: center;
}
.empty-state.compact {
  padding: var(--space-6) var(--space-4);
}
.empty-state.compact .empty-tray {
  width: 56px;
  height: 56px;
  border-radius: 14px;
  margin-bottom: var(--space-3);
}
.empty-state.compact .empty-icon {
  width: 30px;
  height: 30px;
}
/* 图标托盘：浅底圆角块 + 顶部内嵌高光，让空状态也有"块感" */
.empty-tray {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 72px;
  height: 72px;
  border-radius: 18px;
  margin-bottom: var(--space-4);
  background: var(--bg-subtle);
  border: 1px solid var(--border-default);
  box-shadow: inset 0 1px 0 rgb(255 255 255 / 55%);
}
html.dark .empty-tray {
  box-shadow: inset 0 1px 0 rgb(255 255 255 / 8%);
}
.empty-icon {
  width: 38px;
  height: 38px;
}
.empty-title {
  margin: 0;
  font-size: var(--text-base);
  color: var(--text-secondary);
}
.empty-desc {
  margin: var(--space-2) 0 0;
  font-size: var(--text-sm);
}
.empty-actions {
  margin-top: var(--space-4);
  display: flex;
  gap: var(--space-3);
}
</style>
