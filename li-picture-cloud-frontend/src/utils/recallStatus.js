const statuses = new Map([
  ['PROCESSING', { label: '整理中', tone: 'pending', canRetry: false }],
  ['READY', { label: '可查', tone: 'ok', canRetry: false }],
  ['FAILED', { label: '整理失败', tone: 'error', canRetry: true }]
])

export function recallStatusView(status) {
  return statuses.get(status) ?? null
}

export const RECALL_POLL_MS = 5000
export const RECALL_POLL_LIMIT_MS = 600000

/** 列表里还有「整理中」时返回本轮刷新的截止时间（首次为 now + 10 分钟）；没有整理中返回 0；已过截止返回 -1。 */
export function nextRecallPoll(items, deadline, now = Date.now()) {
  if (!Array.isArray(items) || !items.some(item => item?.recallStatus === 'PROCESSING')) return 0
  const limit = deadline || now + RECALL_POLL_LIMIT_MS
  return now < limit ? limit : -1
}
