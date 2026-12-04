<script setup lang="ts">
/**
 * 状态徽章（§4.5 七态）：草稿 / 已发布 / 已生效 / 生效中 / 已下线 / 仅调试 / 失败
 * 状态不只靠颜色，徽章必带文字或图标（§4.9）。
 */
import { computed } from 'vue'

export type BadgeStatus =
  | 'draft'
  | 'published'
  | 'effective'
  | 'taking-effect'
  | 'offline'
  | 'direct'
  | 'failed'

export type BadgeKind = 'neutral' | 'neutral-outline' | 'accent' | 'success' | 'warning' | 'danger'

const props = withDefaults(
  defineProps<{
    /** 内置七态（§4.5）。不传 status 时走自定义模式：text + kind 复用同一套视觉 */
    status?: BadgeStatus
    /** 已发布态附带版本号：已发布 v1.3.0 */
    version?: string
    /** 自定义模式：文本（用于环境 / 结果 / 开关等七态之外的标签） */
    text?: string
    kind?: BadgeKind
    dot?: boolean
  }>(),
  { version: '', text: '', kind: 'neutral', dot: false }
)

const CONF: Record<BadgeStatus, { text: string; kind: BadgeKind; dot?: boolean; spin?: boolean }> = {
  draft: { text: '草稿', kind: 'neutral' },
  published: { text: '已发布', kind: 'accent' },
  effective: { text: '网关已生效', kind: 'success', dot: true },
  'taking-effect': { text: '生效中（≤30s）', kind: 'warning', spin: true },
  offline: { text: '已下线', kind: 'neutral-outline' },
  direct: { text: '仅调试', kind: 'warning' },
  failed: { text: '失败', kind: 'danger' }
}

const conf = computed(() =>
  props.status ? CONF[props.status] : { text: props.text, kind: props.kind, dot: props.dot }
)
const label = computed(() =>
  props.status === 'published' && props.version ? `${conf.value.text} ${props.version}` : conf.value.text
)
</script>

<template>
  <span class="status-badge" :class="`is-${conf.kind}`">
    <i v-if="conf.spin" class="badge-icon spin">◌</i>
    <i v-else-if="conf.dot" class="badge-dot"></i>
    <i v-else-if="status === 'direct'" class="badge-icon">⚠</i>
    {{ label }}
  </span>
</template>

<style scoped>
.status-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 22px;
  padding: 0 10px;
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  line-height: 1;
  white-space: nowrap;
  border: 1px solid transparent;
}
.badge-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.badge-icon {
  font-style: normal;
  font-size: 11px;
}

.is-neutral {
  color: var(--text-secondary);
  background: var(--bg-subtle);
}
.is-neutral-outline {
  color: var(--text-tertiary);
  border-color: var(--border-default);
  background: transparent;
}
.is-accent {
  color: var(--accent);
  background: var(--accent-subtle);
}
.is-success {
  color: var(--success);
  background: var(--success-subtle);
}
.is-warning {
  color: var(--warning);
  background: var(--warning-subtle);
}
.is-danger {
  color: var(--danger);
  background: var(--danger-subtle);
}
</style>
