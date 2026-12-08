<script setup lang="ts">
/**
 * 表格首屏骨架：替掉「空表格 + v-loading 灰罩」的第一帧，
 * 高度与真实行对齐（--table-row-height），数据到达时不再跳动。
 * 只在首次加载（无数据）时用；刷新时仍用 v-loading 遮罩。
 */
withDefaults(defineProps<{ rows?: number; columns?: number }>(), { rows: 6, columns: 4 })

/** 确定性的宽度抖动，避免每行一样长显得像进度条 */
function barWidth(row: number, col: number): string {
  return `${52 + ((row * 17 + col * 29) % 40)}%`
}
</script>

<template>
  <div class="table-skeleton" role="status" aria-live="polite" aria-busy="true">
    <span class="sr-only">加载中</span>
    <div class="sk-row sk-head" :style="{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }">
      <div v-for="c in columns" :key="`h${c}`" class="skeleton-bar" :style="{ width: barWidth(0, c) }" />
    </div>
    <div
      v-for="r in rows"
      :key="r"
      class="sk-row"
      :style="{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }"
    >
      <div v-for="c in columns" :key="c" class="skeleton-bar" :style="{ width: barWidth(r, c) }" />
    </div>
  </div>
</template>

<style scoped>
.table-skeleton {
  border: 1px solid var(--border-default);
  border-radius: var(--radius-card);
  background: var(--bg-elevated);
  overflow: hidden;
}
.sk-row {
  display: grid;
  align-items: center;
  gap: var(--space-4);
  height: var(--table-row-height);
  padding: 0 var(--space-4);
  border-bottom: 1px solid var(--border-default);
}
.sk-head {
  height: 40px;
  background: var(--bg-subtle);
}
.sk-row:last-child {
  border-bottom: 0;
}
.sk-head .skeleton-bar {
  height: 10px;
}
</style>
