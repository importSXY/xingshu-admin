/**
 * v-tip：统一的悬浮提示，替代浏览器原生 title。
 *  - 原生 title 是系统画的白底黑框，和平台主题完全无关，深色下尤其刺眼；
 *  - 这里是单例浮层，跟随主题令牌（--bg-elevated / --border-default / --fs-xs），
 *    位置按目标元素实时算，上方放不下就翻到下方，左右贴边自动收；
 *  - 只替代「提示性文本」：值为空则不显示，不会占位、不会拦截鼠标。
 *
 * 用法：v-tip="text"、v-tip="ok ? 'a' : ''"（空串视为不显示）
 */
import type { App, Directive, DirectiveBinding } from 'vue'

const SHOW_DELAY = 260
const GAP = 8
const EDGE = 8
const TEXT_KEY = 'tipText'

/** 记录 aria-label 是指令自己补的，卸载或文案变化时可以放心改删 */
const autoLabel = new WeakSet<HTMLElement>()

let layer: HTMLDivElement | null = null
let shownFor: HTMLElement | null = null
let timer: number | undefined

function ensureLayer(): HTMLDivElement {
  if (layer) {
    return layer
  }
  layer = document.createElement('div')
  layer.className = 'tip-layer'
  layer.setAttribute('role', 'tooltip')
  document.body.appendChild(layer)
  return layer
}

function hide(): void {
  window.clearTimeout(timer)
  timer = undefined
  layer?.classList.remove('is-on')
  shownFor = null
}

function show(el: HTMLElement, text: string): void {
  const node = ensureLayer()
  node.textContent = text
  // 先上屏再量尺寸，否则 offsetWidth 为 0
  node.classList.add('is-on')
  const box = el.getBoundingClientRect()
  const w = node.offsetWidth
  const h = node.offsetHeight
  let left = box.left + box.width / 2 - w / 2
  left = Math.max(EDGE, Math.min(left, window.innerWidth - w - EDGE))
  let top = box.top - h - GAP
  if (top < EDGE) {
    top = box.bottom + GAP
  }
  node.style.transform = `translate(${Math.round(left)}px, ${Math.round(top)}px)`
  shownFor = el
}

function textOf(el: HTMLElement): string {
  return (el as unknown as Record<string, string>)[TEXT_KEY] ?? ''
}

function readValue(binding: DirectiveBinding): string {
  const v = binding.value
  return v == null ? '' : String(v).trim()
}

/** 原生 title 会压在自定义层上面，挂上 v-tip 就把它摘掉；顺带补无障碍名。 */
function sync(el: HTMLElement, binding: DirectiveBinding): string {
  const text = readValue(binding)
  el.removeAttribute('title')
  ;(el as unknown as Record<string, string>)[TEXT_KEY] = text
  // title 常兼作无障碍名：指令自己写的随文案更新，业务已有的不覆盖
  if (text) {
    if (!el.getAttribute('aria-label') || autoLabel.has(el)) {
      el.setAttribute('aria-label', text)
      autoLabel.add(el)
    }
  } else if (autoLabel.has(el)) {
    el.removeAttribute('aria-label')
    autoLabel.delete(el)
  }
  return text
}

const tip: Directive<HTMLElement, string | null | undefined> = {
  mounted(el, binding) {
    sync(el, binding)

    const enter = (): void => {
      const text = textOf(el)
      if (!text) {
        return
      }
      window.clearTimeout(timer)
      timer = window.setTimeout(() => show(el, text), SHOW_DELAY)
    }
    const leave = (): void => hide()

    el.addEventListener('mouseenter', enter)
    el.addEventListener('mouseleave', leave)
    el.addEventListener('focusin', enter)
    el.addEventListener('focusout', leave)
    el.addEventListener('click', leave)
    el.addEventListener('mousedown', leave)

    const cleanup = (): void => {
      el.removeEventListener('mouseenter', enter)
      el.removeEventListener('mouseleave', leave)
      el.removeEventListener('focusin', enter)
      el.removeEventListener('focusout', leave)
      el.removeEventListener('click', leave)
      el.removeEventListener('mousedown', leave)
      if (shownFor === el) {
        hide()
      }
    }
    ;(el as unknown as { __tipCleanup?: () => void }).__tipCleanup = cleanup
  },

  updated(el, binding) {
    const text = sync(el, binding)
    if (shownFor === el) {
      if (text) {
        show(el, text)
      } else {
        hide()
      }
    }
  },

  unmounted(el) {
    const cleanup = (el as unknown as { __tipCleanup?: () => void }).__tipCleanup
    cleanup?.()
    delete (el as unknown as { __tipCleanup?: () => void }).__tipCleanup
  }
}

// 页面滚动时浮层位置会失效，直接收起；capture 覆盖内部滚动容器
window.addEventListener('scroll', hide, true)
window.addEventListener('resize', hide)

export function setupTip(app: App): void {
  app.directive('tip', tip)
}
