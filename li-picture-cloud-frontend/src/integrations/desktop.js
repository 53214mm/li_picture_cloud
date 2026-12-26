// 可选入口只提供描述。普通网页无桌面目录，也不探测宿主。
import { shallowRef } from 'vue'

const entries = import.meta.glob('/src/desktop/entry.js', { eager: true })
const extension = entries['/src/desktop/entry.js']
const failed = shallowRef(false)

export const desktopRoutes = extension?.desktopRoutes ?? []
export const capabilities = () => failed.value ? {} : extension?.capabilities?.() ?? {}
export const requestPreview = extension?.requestPreview
export const recallParts = extension?.recallParts ?? {}
// 没有选择器的旧模块只提供预览。有选择器但返回 null 表示本次查询未绑定。
export const pickRecallApi = extension?.pickRecallApi ?? null
export const resultsEpoch = extension?.resultsEpoch ?? shallowRef(0)

export async function startDesktop(context) {
  try {
    await extension?.startDesktop?.(context)
  } catch {
    // 同步异常和迟到的启动失败都撤下能力，保留普通网页，不记录宿主异常内容。
    failed.value = true
  }
}
