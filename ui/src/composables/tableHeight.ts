/**
 * 列表表格精确定高：按视口实时测量「吸顶头部」底边，算出表格像素高度。
 * 背景：Element Plus 对百分比 height/max-height 测量不可靠（行被裁、无法滚动），
 * 像素定高后 el-table 自动生成内部滚动区，表头钉住、列头/筛选/页头全部可见。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'

/**
 * @param reservePx 表格下方预留高度（分页控件 + 页面底边距 + 呼吸留白）
 * @param minHeight 表格最小高度，防止矮窗口下坍缩
 */
export function useTableHeight(reservePx = 96, minHeight = 240) {
  /** 绑定到吸顶头部容器（.sticky-head） */
  const headRef = ref<HTMLElement>()
  const tableHeight = ref(480)
  let ro: ResizeObserver | undefined
  let timer: ReturnType<typeof setTimeout> | undefined

  const update = () => {
    const el = headRef.value
    if (!el) return
    const bottom = el.getBoundingClientRect().bottom
    tableHeight.value = Math.max(Math.floor(window.innerHeight - bottom - reservePx), minHeight)
  }

  onMounted(() => {
    update()
    // 入场动画/首屏渲染稳定后校准一次，避免初始占位值带来的瞬时空白
    timer = setTimeout(update, 350)
    window.addEventListener('resize', update)
    // 头部尺寸变化（筛选换行、缩放等）时重算
    if (headRef.value && typeof ResizeObserver !== 'undefined') {
      ro = new ResizeObserver(update)
      ro.observe(headRef.value)
    }
  })
  onBeforeUnmount(() => {
    window.removeEventListener('resize', update)
    if (timer) clearTimeout(timer)
    ro?.disconnect()
  })

  return { headRef, tableHeight }
}
