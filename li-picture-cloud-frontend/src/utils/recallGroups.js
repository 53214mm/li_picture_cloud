const parts = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit'
})
function dayParts(date) {
  return Object.fromEntries(parts.formatToParts(date).map(({ type, value }) => [type, value]))
}
function millis(input) {
  if (input === null || input === undefined || input === '') return NaN
  return new Date(typeof input === 'string' && /^\d+$/.test(input) ? Number(input) : input).getTime()
}
export function groupByDay(items, { now = new Date() } = {}) {
  const currentYear = dayParts(now).year
  const groups = new Map()
  const sorted = items.map(item => ({ item, time: millis(item.capturedAt) }))
    .sort((a,b) => (Number.isFinite(b.time) ? b.time : -Infinity) - (Number.isFinite(a.time) ? a.time : -Infinity))
  for (const { item, time } of sorted) {
    let key = 'unknown'
    let label = '日期未知'
    if (Number.isFinite(time)) {
      const {year,month,day} = dayParts(time)
      key = `${year}-${month}-${day}`
      label = `${year === currentYear ? '' : year + '年'}${Number(month)}月${Number(day)}日`
    }
    if (!groups.has(key)) groups.set(key, { key, label, items: [] })
    groups.get(key).items.push(item)
  }
  return [...groups.values()]
}

function hasDocument(items) {
  return Array.isArray(items) && items.some(item => item?.kind === 'PDF' || item?.kind === 'TEXT')
}

export function groupByBatchAndDay(items, options) {
  const batches = new Map()
  for (const item of items) {
    if (!batches.has(item.batch)) batches.set(item.batch, [])
    batches.get(item.batch).push(item)
  }
  return [...batches.entries()].sort(([a], [b]) => a - b).map(([batch, cards]) => ({
    batch,
    title: batch === 1 ? '' : `继续看 · 又找到 ${cards.length} ${hasDocument(cards) ? '条结果' : '张'}`,
    groups: groupByDay(cards, options)
  }))
}

export function countText({ shown, total, items }) {
  if (!shown) return ''
  if (hasDocument(items)) {
    return total == null ? `已显示 ${shown} 条结果` : `共 ${total} 条结果，已显示 ${shown} 条`
  }
  return total == null ? `已显示 ${shown} 张` : `共 ${total} 张，已显示 ${shown} 张`
}
