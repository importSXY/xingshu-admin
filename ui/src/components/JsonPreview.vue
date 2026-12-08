<script setup lang="ts">
/**
 * JSON 实时预览（§3.2 工具编辑器右栏）：Monaco 只读 + 校验结果列表（可点击跳转分区）
 */
import { computed } from 'vue'
import { CircleCheckFilled, CircleCloseFilled, WarningFilled } from '@/components/icons'
import type { LintIssue } from '@/types'
import MonacoEditor from './MonacoEditor.vue'

const props = withDefaults(
  defineProps<{
    data: unknown
    issues?: LintIssue[]
    height?: string
  }>(),
  { height: '100%' }
)
const emit = defineEmits<{ jump: [section: string] }>()

const text = computed(() => {
  try {
    return JSON.stringify(props.data, null, 2)
  } catch {
    return '{}'
  }
})

const errors = computed(() => (props.issues ?? []).filter((i) => i.severity === 'error'))
const warnings = computed(() => (props.issues ?? []).filter((i) => i.severity === 'warning'))
</script>

<template>
  <div class="json-preview">
    <div class="preview-body">
      <MonacoEditor :model-value="text" language="json" readonly :height="height" />
    </div>
    <div class="preview-status">
      <template v-if="!errors.length && !warnings.length">
        <span class="status-ok"><el-icon><CircleCheckFilled /></el-icon> 校验通过</span>
      </template>
      <template v-else>
        <div v-if="errors.length" class="issue-group">
          <span class="status-err"><el-icon><CircleCloseFilled /></el-icon> {{ errors.length }} 项错误</span>
          <ul>
            <li v-for="(e, i) in errors" :key="`e${i}`" @click="emit('jump', e.section)">{{ e.message }}</li>
          </ul>
        </div>
        <div v-if="warnings.length" class="issue-group">
          <span class="status-warn"><el-icon><WarningFilled /></el-icon> {{ warnings.length }} 项警告</span>
          <ul>
            <li v-for="(w, i) in warnings" :key="`w${i}`" @click="emit('jump', w.section)">{{ w.message }}</li>
          </ul>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.json-preview {
  display: flex;
  flex-direction: column;
  height: 100%;
  gap: var(--space-3);
}
.preview-body {
  flex: 1;
  min-height: 0;
}
.preview-status {
  border-top: 1px solid var(--border-default);
  padding-top: var(--space-3);
  font-size: var(--text-sm);
}
.status-ok {
  color: var(--success-text);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.status-err {
  color: var(--danger-text);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.status-warn {
  color: var(--warning-text);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.issue-group ul {
  margin: var(--space-2) 0 var(--space-3);
  padding-left: var(--space-6);
  color: var(--text-secondary);
}
.issue-group li {
  cursor: pointer;
  line-height: 1.8;
}
.issue-group li:hover {
  color: var(--accent-text);
}
</style>
