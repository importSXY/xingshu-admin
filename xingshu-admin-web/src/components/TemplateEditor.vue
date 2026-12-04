<script setup lang="ts">
/**
 * 模版编辑器（§3.2）：Monaco + json-go-template 语法高亮（{{ .args.x }} 等）
 * 大模版（>50KB）默认只读折叠，编辑走弹层（§5 大 JSON 处理）。
 */
import { computed, ref } from 'vue'
import { FullScreen } from '@element-plus/icons-vue'
import MonacoEditor from './MonacoEditor.vue'

const props = withDefaults(
  defineProps<{
    modelValue: string
    placeholder?: string
    height?: string
  }>(),
  { placeholder: '', height: '160px' }
)
const emit = defineEmits<{ 'update:modelValue': [string] }>()

/** 超 50KB 大模版只读折叠 */
const isLarge = computed(() => (props.modelValue?.length ?? 0) > 50 * 1024)

const dialogVisible = ref(false)
const draft = ref('')
function openDialog() {
  draft.value = props.modelValue
  dialogVisible.value = true
}
function applyDialog() {
  emit('update:modelValue', draft.value)
  dialogVisible.value = false
}
</script>

<template>
  <div class="template-editor">
    <template v-if="isLarge">
      <div class="large-tip">
        <span>模版超过 50KB，已折叠为只读预览，请使用弹层编辑</span>
        <el-button size="small" :icon="FullScreen" @click="openDialog">弹层编辑</el-button>
      </div>
      <MonacoEditor :model-value="modelValue" language="json-go-template" readonly height="120px" />
    </template>
    <template v-else>
      <MonacoEditor
        :model-value="modelValue"
        language="json-go-template"
        :height="height"
        @update:model-value="(v) => emit('update:modelValue', v)"
      />
      <p class="editor-hint">支持子集语法：&#123;&#123; .args.x &#125;&#125; · &#123;&#123; .extendedData &#125;&#125; · &#123;&#123; ${dataId/group}.key &#125;&#125;</p>
    </template>

    <el-dialog v-model="dialogVisible" title="编辑模版" width="760px">
      <MonacoEditor v-model="draft" language="json-go-template" height="420px" />
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="applyDialog">应用</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.editor-hint {
  margin: var(--space-2) 0 0;
  font-size: var(--text-xs);
  color: var(--text-tertiary);
  font-family: var(--font-mono);
}
.large-tip {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: var(--space-2) var(--space-3);
  margin-bottom: var(--space-2);
  background: var(--warning-subtle);
  color: var(--warning);
  border-radius: var(--radius-control);
  font-size: var(--text-sm);
}
</style>
