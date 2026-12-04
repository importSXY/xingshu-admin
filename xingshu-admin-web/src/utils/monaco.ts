/**
 * Monaco Editor 环境初始化（Vite ESM worker 配置）
 * 仅需 json + 基础编辑器 worker（前端只读预览 JSON / 编辑模版文本）。
 */
import * as monaco from 'monaco-editor'
import editorWorker from 'monaco-editor/esm/vs/editor/editor.worker?worker'
import jsonWorker from 'monaco-editor/esm/vs/language/json/json.worker?worker'

let configured = false

export function setupMonaco() {
  if (configured) return
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  ;(self as any).MonacoEnvironment = {
    getWorker(_workerId: string, label: string) {
      if (label === 'json') return new jsonWorker()
      return new editorWorker()
    }
  }
  // 模版插值语法高亮：为 json-go-template 注册关键字着色（沿用 plaintext）
  monaco.languages.setMonarchTokensProvider('json-go-template' as never, {
    tokenizer: {
      root: [
        [/\{\{|\}\}/, 'delimiter'],
        [/\.args\.[a-zA-Z0-9_.]+/, 'variable'],
        [/\.extendedData(\.[a-zA-Z0-9_.]+)?/, 'variable'],
        [/\$\{[^}]+\}/, 'type']
      ]
    }
  } as never)
  monaco.languages.register({ id: 'json-go-template' })
  configured = true
}

/** 统一的编辑器主题：与设计 token 对齐（亮色） */
export function defineConsoleTheme() {
  monaco.editor.defineTheme('console-light', {
    base: 'vs',
    inherit: true,
    rules: [
      { token: 'delimiter', foreground: '4F46E5', fontStyle: 'bold' },
      { token: 'variable', foreground: '0F766E' },
      { token: 'type', foreground: 'B45309' }
    ],
    colors: {
      'editor.background': '#FCFCFD',
      'editorLineNumber.foreground': '#86878F',
      'editor.lineHighlightBackground': '#F4F4F6',
      'editor.selectionBackground': '#EEEFFB',
      'editorGutter.background': '#FCFCFD'
    }
  })
}

export { monaco }
