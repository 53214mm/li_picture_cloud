const statuses = new Map([
  ['PROCESSING', { label: '整理中', tone: 'pending', canRetry: false }],
  ['READY', { label: '可查', tone: 'ok', canRetry: false }],
  ['FAILED', { label: '整理失败', tone: 'error', canRetry: true }]
])

export function recallStatusView(status) {
  return statuses.get(status) ?? null
}
