<script setup lang="ts">
/**
 * 品牌标记（星枢星图）：侧栏、登录页共用，避免两处各画一个（登录页原先用汉字「星」）。
 */
withDefaults(defineProps<{ size?: number; label?: string }>(), { size: 28, label: '星枢' })
</script>

<template>
  <span class="brand-mark" :style="{ width: `${size}px`, height: `${size}px` }" role="img" :aria-label="label">
    <svg
      :width="Math.round(size * 0.54)"
      :height="Math.round(size * 0.54)"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="1.8"
      stroke-linecap="round"
      stroke-linejoin="round"
      aria-hidden="true"
    >
      <rect x="9" y="9" width="6" height="6" rx="1.5" />
      <rect x="2.5" y="2.5" width="4" height="4" rx="1" />
      <rect x="17.5" y="2.5" width="4" height="4" rx="1" />
      <rect x="2.5" y="17.5" width="4" height="4" rx="1" />
      <rect x="17.5" y="17.5" width="4" height="4" rx="1" />
      <path d="M6.6 6.6 9.2 9.2M17.4 6.6l-2.6 2.6M6.6 17.4l2.6-2.6M17.4 17.4l-2.6-2.6" />
    </svg>
  </span>
</template>

<style scoped>
/* 品牌色块：全站第一个显性色锚点 */
.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  border-radius: var(--radius-card);
  color: var(--accent-fg);
  background: linear-gradient(135deg, var(--accent), var(--accent-hover));
  box-shadow:
    inset 0 1px 0 rgb(255 255 255 / 20%),
    0 2px 6px color-mix(in oklch, var(--accent) 40%, transparent);
}
</style>
