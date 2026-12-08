<script setup lang="ts">
/**
 * Diff 查看器：Monaco DiffEditor（JSON 左右对比）
 * 用于版本差异 / 导入前后对比场景。
 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { monaco, setupMonaco, defineConsoleTheme } from '@/utils/monaco'

const props = withDefaults(
  defineProps<{
    original: string
    modified: string
    language?: string
    height?: string
  }>(),
  { language: 'json', height: '480px' }
)

const host = ref<HTMLDivElement>()
let diffEditor: monaco.editor.IStandaloneDiffEditor | null = null

function render() {
  if (!diffEditor) return
  diffEditor.setModel({
    original: monaco.editor.createModel(props.original ?? '', props.language),
    modified: monaco.editor.createModel(props.modified ?? '', props.language)
  })
}

onMounted(() => {
  setupMonaco()
  defineConsoleTheme()
  diffEditor = monaco.editor.createDiffEditor(host.value!, {
    readOnly: true,
    renderSideBySide: true,
    minimap: { enabled: false },
    fontSize: 13,
    fontFamily: 'var(--font-mono)',
    automaticLayout: true,
    scrollBeyondLastLine: false
  })
  render()
})

watch(() => [props.original, props.modified], render)

onBeforeUnmount(() => {
  diffEditor?.getModel()?.original.dispose()
  diffEditor?.getModel()?.modified.dispose()
  diffEditor?.dispose()
  diffEditor = null
})
</script>

<template>
  <div ref="host" class="diff-host" :style="{ height }"></div>
</template>

<style scoped>
.diff-host {
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  overflow: hidden;
}
</style>
