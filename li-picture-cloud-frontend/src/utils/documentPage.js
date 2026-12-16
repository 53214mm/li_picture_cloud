export function clampPage(value, total) {
  const n = Number(value)
  if (!Number.isSafeInteger(n) || total < 1) return 1
  return Math.min(total, Math.max(1, n))
}

export function pageLink(id, page) {
  return { path: '/document/' + id, query: { page: String(page) } }
}

export function primaryPageLink(item) {
  const pageNo = item?.pages?.[0]?.pageNo
  if (!item?.documentId || !pageNo) return null
  return pageLink(item.documentId, pageNo)
}

function missingPages(status, readyPages, pageCount) {
  if (status !== 'READY' || !Number.isInteger(readyPages) || readyPages < 0 || !Number.isInteger(pageCount)) return 0
  return Math.max(0, pageCount - readyPages)
}

export function pdfStatusLabel(status, readyPages, pageCount) {
  if (missingPages(status, readyPages, pageCount)) return `可找回（${readyPages}/${pageCount} 页）`
  return ({ PROCESSING: '整理中', READY: '可找回', FAILED: '整理失败' })[status] || '未整理'
}

export function pdfStatusTitle(status, readyPages, pageCount) {
  const missing = missingPages(status, readyPages, pageCount)
  return missing ? `有 ${missing} 页没能识别，按这些页的内容可能找不到` : undefined
}
