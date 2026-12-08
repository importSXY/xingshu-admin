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

/** 统一的编辑器主题：与设计 token 对齐（亮/暗各一套，随应用主题切换） */
export const MONACO_LIGHT = 'console-light'
export const MONACO_DARK = 'console-dark'

/** 当前应用是否深色主题 */
export function isDarkTheme(): boolean {
  return document.documentElement.classList.contains('dark')
}

export function defineConsoleTheme() {
  monaco.editor.defineTheme(MONACO_LIGHT, {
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
  monaco.editor.defineTheme(MONACO_DARK, {
    base: 'vs-dark',
    inherit: true,
    rules: [
      { token: 'delimiter', foreground: '9DB2FF', fontStyle: 'bold' },
      { token: 'variable', foreground: '6FD5C6' },
      { token: 'type', foreground: 'E3A765' }
    ],
    colors: {
      'editor.background': '#0E1116',
      'editorLineNumber.foreground': '#5A6070',
      'editor.lineHighlightBackground': '#151A21',
      'editor.selectionBackground': '#1E2A44',
      'editorGutter.background': '#0E1116'
    }
  })
}

export { monaco }
