<script setup lang="ts">
/** Monaco 基础封装：v-model 文本 + 语言/主题/只读配置 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  monaco,
  setupMonaco,
  defineConsoleTheme,
  isDarkTheme,
  MONACO_DARK,
  MONACO_LIGHT
} from '@/utils/monaco'

const props = withDefaults(
  defineProps<{
    modelValue: string
    language?: string
    readonly?: boolean
    height?: string
    options?: Record<string, unknown>
  }>(),
  { language: 'plaintext', readonly: false, height: '260px' }
)
const emit = defineEmits<{ 'update:modelValue': [string] }>()

const host = ref<HTMLDivElement>()
let editor: monaco.editor.IStandaloneCodeEditor | null = null

/** 主题跟随应用：html.dark 变化时同步切换 Monaco 主题（全局 setTheme，影响所有实例） */
let themeObserver: MutationObserver | null = null

onMounted(() => {
  setupMonaco()
  defineConsoleTheme()
  editor = monaco.editor.create(host.value!, {
    value: props.modelValue,
    language: props.language,
    theme: isDarkTheme() ? MONACO_DARK : MONACO_LIGHT,
    readOnly: props.readonly,
    minimap: { enabled: false },
    fontSize: 13,
    fontFamily: 'var(--font-mono)',
    lineNumbers: 'on',
    folding: true,
    scrollBeyondLastLine: false,
    automaticLayout: true,
    wordWrap: 'on',
    tabSize: 2,
    renderLineHighlight: 'line',
    scrollbar: { verticalScrollbarSize: 8, horizontalScrollbarSize: 8 },
    padding: { top: 8, bottom: 8 },
    ...props.options
  })
  editor.onDidChangeModelContent(() => {
    emit('update:modelValue', editor!.getValue())
  })
  themeObserver = new MutationObserver(() => {
    monaco.editor.setTheme(isDarkTheme() ? MONACO_DARK : MONACO_LIGHT)
  })
  themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] })
})

watch(
  () => props.modelValue,
  (v) => {
    if (editor && editor.getValue() !== v) editor.setValue(v ?? '')
  }
)
watch(
  () => props.language,
  (v) => {
    const model = editor?.getModel()
    if (model) monaco.editor.setModelLanguage(model, v ?? 'plaintext')
  }
)

onBeforeUnmount(() => {
  themeObserver?.disconnect()
  themeObserver = null
  editor?.dispose()
  editor = null
})

defineExpose({ getEditor: () => editor })
</script>

<template>
  <div ref="host" class="monaco-host" :style="{ height }"></div>
</template>

<style scoped>
.monaco-host {
  border: 1px solid var(--border-default);
  border-radius: var(--radius-control);
  overflow: hidden;
  background: var(--bg-elevated);
}
</style>
