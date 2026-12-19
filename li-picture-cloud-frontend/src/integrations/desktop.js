// 可选入口只提供描述。普通网页无桌面目录，也不探测宿主。
const entries = import.meta.glob('/src/desktop/entry.js', { eager: true })
const extension = entries['/src/desktop/entry.js']

export const desktopRoutes = extension?.desktopRoutes ?? []
export const capabilities = extension?.capabilities ?? (() => ({}))
export const requestPreview = extension?.requestPreview
