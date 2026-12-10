/**
 * 跨环境复制文本。
 *
 * <p>为什么不能直接用 navigator.clipboard：它只在「安全上下文」可用
 * （HTTPS 或 localhost）。用 http://<内网IP>:端口 访问时
 * window.isSecureContext 为 false，navigator.clipboard 直接是 undefined，
 * 调用即抛 TypeError，页面只能提示复制失败。</p>
 *
 * <p>降级方案用 document.execCommand('copy')，它不受安全上下文限制，
 * 在 http + IP 的部署下依然可用。</p>
 */
export async function copyText(text: string): Promise<boolean> {
  if (!text) return false

  if (window.isSecureContext && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // 权限被拒 / 页面失焦：继续走降级
    }
  }

  return legacyCopy(text)
}

function legacyCopy(text: string): boolean {
  let textarea: HTMLTextAreaElement | null = null
  try {
    textarea = document.createElement('textarea')
    textarea.value = text
    textarea.setAttribute('readonly', '')
    // 放在视口内但不可见，避免页面滚动跳动
    textarea.style.position = 'fixed'
    textarea.style.top = '0'
    textarea.style.left = '0'
    textarea.style.width = '1px'
    textarea.style.height = '1px'
    textarea.style.padding = '0'
    textarea.style.border = 'none'
    textarea.style.outline = 'none'
    textarea.style.boxShadow = 'none'
    textarea.style.background = 'transparent'
    textarea.style.opacity = '0'
    document.body.appendChild(textarea)
    textarea.focus()
    textarea.select()
    textarea.setSelectionRange(0, text.length)
    return document.execCommand('copy')
  } catch {
    return false
  } finally {
    if (textarea?.parentNode) {
      textarea.parentNode.removeChild(textarea)
    }
  }
}
