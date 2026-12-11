export function clampPage(value, total) {
  const n = Number(value)
  if (!Number.isSafeInteger(n) || total < 1) return 1
  return Math.min(total, Math.max(1, n))
}

export function pageLink(id, page) {
  return { path: '/document/' + id, query: { page: String(page) } }
}

export function pdfStatusLabel(status) {
  return ({ PROCESSING: '整理中', READY: '可找回', FAILED: '整理失败' })[status] || '未整理'
}
