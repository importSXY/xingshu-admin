/**
 * 写操作交互原语（§4.10）：危险确认 + 上线/下线结果提示
 * 约定：取消时 ElMessageBox 抛错，调用方统一 `catch { /* 取消 *\/ }` 即可
 */
import { ElMessage, ElMessageBox } from 'element-plus'
import type { OnlineOfflineResult } from '@/types'

/** 危险确认：说明影响 + 输入名称确认（§4.10） */
export async function confirmByName(options: {
  name: string
  tip: string
  title?: string
  confirmText?: string
}): Promise<void> {
  await ElMessageBox.prompt(options.tip, options.title ?? '确认操作', {
    confirmButtonText: options.confirmText ?? '确认执行',
    cancelButtonText: '取消',
    inputPlaceholder: options.name,
    inputValidator: (v: string) => v === options.name || `请输入 ${options.name} 以确认`,
    type: 'warning'
  })
}

/** 上线/下线结果汇总提示：清单已生效 / 工具注册中 / 等待生效的实例 */
export function showOpResult(r: OnlineOfflineResult, action: string): void {
  const parts = [`${action}：${r.message || '已提交'}`]
  if (r.verified?.length) parts.push(`清单已生效：${r.verified.join(', ')}`)
  if (r.toolPending?.length) parts.push(`工具注册中：${r.toolPending.join(', ')}`)
  if (r.pending?.length) parts.push(`等待生效：${r.pending.join(', ')}`)
  // 仍有实例未同步时用 warning，避免「全部已生效」的绿色提示掩盖问题
  if (r.pending?.length) ElMessage.warning(parts.join('；'))
  else ElMessage.success(parts.join('；'))
}
