<script setup lang="ts">
/**
 * 指标卡（监控类页面共用，§4.6）
 * label（+ 实时脉冲点）+ 大数字 + 次级信息；可选焦点尺寸 / 迷你 sparkline / 环比 delta / 图标托盘
 * 视觉原则：数字默认中性色，语义色仅异常时染色；发丝边框 + 耳语阴影，hover 轻微抬升
 */
import { computed } from 'vue'
import type { Component } from 'vue'

const props = withDefaults(
  defineProps<{
    label: string
    /** 已格式化的大数字文本（如 `12,438`、`99.2%`、`3/3`） */
    value: string
    /** 左侧图标托盘（Element Plus 图标组件），随 tone 染色 */
    icon?: Component
    /** 次级信息（如「离线 1 · 禁用 0」「失败 3 次」） */
    sub?: string
    /** 大数字语义色（默认中性，建议仅异常时传 warning/danger） */
    tone?: 'default' | 'accent' | 'success' | 'warning' | 'danger'
    /** 次级信息语义色 */
    subTone?: 'default' | 'success' | 'danger' | 'warning'
    /** 右上角实时脉冲点（轮询中） */
    live?: boolean
    /** 焦点卡：大数字放大一档 */
    size?: 'md' | 'lg'
    /** 迷你走势序列（原始数值，组件内归一化，<2 点不渲染） */
    spark?: number[]
    /** sparkline 配色 */
    sparkTone?: 'accent' | 'success' | 'danger' | 'warning'
    /** 环比百分比（3.2 = +3.2%），正负自动配色与三角符号 */
    delta?: number | null
  }>(),
  { sub: '', tone: 'default', subTone: 'default', live: false, size: 'md', sparkTone: 'accent', delta: null }
)

/* sparkline 归一化为固定 viewBox 点列；preserveAspectRatio="none" 拉伸时 stroke 用 non-scaling-stroke 保线宽 */
const SPARK_W = 120
const SPARK_H = 36
const SPARK_PAD = 2
const sparkPoints = computed(() => {
  const s = props.spark
  if (!s || s.length < 2) return ''
  const min = Math.min(...s)
  const range = Math.max(...s) - min || 1
  return s
    .map((v, i) => {
      const x = SPARK_PAD + (i / (s.length - 1)) * (SPARK_W - SPARK_PAD * 2)
      const y = SPARK_H - SPARK_PAD - ((v - min) / range) * (SPARK_H - SPARK_PAD * 2)
      return `${x.toFixed(1)},${y.toFixed(1)}`
    })
    .join(' ')
})
const sparkArea = computed(() =>
  sparkPoints.value ? `${SPARK_PAD},${SPARK_H} ${sparkPoints.value} ${SPARK_W - SPARK_PAD},${SPARK_H}` : ''
)
</script>

<template>
  <div class="metric-card stagger-item" :class="[`tone-${tone}`, `size-${size}`]">
    <div class="metric-head">
      <span v-if="icon" class="metric-icon" :class="`icon-${tone}`">
        <el-icon :size="18"><component :is="icon" /></el-icon>
      </span>
      <p class="metric-label">{{ label }}</p>
      <span v-if="live" class="live-dot" title="实时刷新中" aria-label="实时刷新中"></span>
    </div>
    <div class="metric-value-row">
      <p class="metric-value mono">{{ value }}</p>
      <span v-if="delta !== null" class="metric-delta mono" :class="delta >= 0 ? 'up' : 'down'">
        {{ delta >= 0 ? '▲' : '▼' }} {{ delta >= 0 ? '+' : '' }}{{ Number(delta).toFixed(1) }}%
      </span>
    </div>
    <p v-if="sub" class="metric-sub" :class="subTone !== 'default' ? `text-${subTone}` : ''">{{ sub }}</p>
    <svg
      v-if="sparkPoints"
      class="metric-spark"
      :class="`spark-${sparkTone}`"
      :viewBox="`0 0 ${SPARK_W} ${SPARK_H}`"
      preserveAspectRatio="none"
      aria-hidden="true"
    >
      <polygon class="spark-area" :points="sparkArea" />
      <polyline class="spark-line" :points="sparkPoints" />
    </svg>
  </div>
</template>

<style scoped>
.metric-card {
  --tone-color: var(--text-tertiary);
  display: flex;
  flex-direction: column;
  min-height: 144px;
  background: var(--bg-elevated);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-card);
  padding: 24px;
  box-shadow: var(--shadow-card);
  transition:
    border-color var(--duration-hover) var(--ease-out-expo),
    box-shadow var(--duration-hover) var(--ease-out-expo),
    transform var(--duration-hover) var(--ease-out-expo);
}
.tone-accent {
  --tone-color: var(--accent);
}
.tone-success {
  --tone-color: var(--success);
}
.tone-warning {
  --tone-color: var(--warning);
}
.tone-danger {
  --tone-color: var(--danger);
}
.metric-card:hover {
  border-color: color-mix(in oklch, var(--tone-color) 45%, var(--border-default));
  box-shadow: var(--shadow-card-hover);
  transform: translateY(-2px);
}
.metric-head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
/* 图标托盘：36px 圆角浅底，默认中性，随 tone 染色 */
.metric-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  flex: 0 0 auto;
  margin-right: var(--space-1);
  background: var(--bg-subtle);
  color: var(--text-secondary);
  box-shadow: inset 0 1px 0 rgb(255 255 255 / 55%);
}
html.dark .metric-icon {
  box-shadow: inset 0 1px 0 rgb(255 255 255 / 8%);
}
.metric-icon.icon-accent {
  background: color-mix(in oklch, var(--accent) 12%, transparent);
  color: var(--accent);
}
.metric-icon.icon-success {
  background: color-mix(in oklch, var(--success) 14%, transparent);
  color: var(--success);
}
.metric-icon.icon-warning {
  background: color-mix(in oklch, var(--warning) 14%, transparent);
  color: var(--warning);
}
.metric-icon.icon-danger {
  background: color-mix(in oklch, var(--danger) 12%, transparent);
  color: var(--danger);
}
.metric-label {
  margin: 0;
  font-size: var(--text-sm);
  font-weight: 500;
  color: var(--text-secondary);
  flex: 1;
}
.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--success);
  animation: pulse 2.4s var(--ease-out-expo) infinite;
}
@keyframes pulse {
  0% {
    box-shadow: 0 0 0 0 color-mix(in oklch, var(--success) 40%, transparent);
  }
  70%,
  100% {
    box-shadow: 0 0 0 7px transparent;
  }
}
.metric-value-row {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  margin-top: var(--space-2);
  min-width: 0;
}
.metric-value {
  margin: 0;
  font-size: 28px;
  font-weight: 600;
  line-height: 1.2;
  font-feature-settings: 'tnum';
  white-space: nowrap;
  color: var(--text-primary);
}
.size-lg .metric-value {
  font-size: var(--text-3xl);
}
/* 语义色数字：建议仅异常时启用（default 保持中性黑） */
.tone-accent .metric-value {
  color: var(--accent);
}
.tone-success .metric-value {
  color: var(--success);
}
.tone-warning .metric-value {
  color: var(--warning);
}
.tone-danger .metric-value {
  color: var(--danger);
}
/* 环比小药丸 */
.metric-delta {
  font-size: var(--text-xs);
  line-height: 1;
  padding: 3px 7px;
  border-radius: var(--radius-pill);
  white-space: nowrap;
}
.metric-delta.up {
  color: var(--success);
  background: color-mix(in oklch, var(--success) 12%, transparent);
}
.metric-delta.down {
  color: var(--danger);
  background: color-mix(in oklch, var(--danger) 12%, transparent);
}
.metric-sub {
  margin: var(--space-1) 0 0;
  font-size: var(--text-sm);
  color: var(--text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
/* 迷你走势：铺卡底全宽，margin-top:auto 让各卡走势线底部对齐 */
.metric-spark {
  display: block;
  width: 100%;
  height: 36px;
  margin-top: auto;
  padding-top: var(--space-3);
}
.spark-accent {
  color: var(--accent);
}
.spark-success {
  color: var(--success);
}
.spark-warning {
  color: var(--warning);
}
.spark-danger {
  color: var(--danger);
}
.spark-line {
  fill: none;
  stroke: currentColor;
  stroke-width: 1.5px;
  stroke-linejoin: round;
  stroke-linecap: round;
  vector-effect: non-scaling-stroke;
}
.spark-area {
  fill: currentColor;
  opacity: 0.1;
}
</style>
