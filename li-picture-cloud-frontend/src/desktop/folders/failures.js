import { onScopeDispose, shallowReactive, watch } from 'vue'
import { messageFor, uncertain } from '../messages.js'

const reasons = new Map([
  ['TIMEOUT', '识别超时，请稍后重试。'],
  ['NETWORK_ERROR', '网络连接中断，请检查连接后重试。'],
  ['READ_FAILED', '文件暂时读不到，请检查访问权限或文件占用情况。'],
  ['RETRY_LATER', '服务暂时不可用，请稍后重试。'],
  ['DECODE_ERROR', '无法读取图片，请检查原图是否完整。'],
  ['TOO_LARGE', '图片过大，请减小尺寸后再试。'],
  ['MODEL_REJECTED', '无法识别这张图片，请检查图片内容。'],
  ['BAD_UPLOAD', '图片不符合上传要求，请检查文件格式和内容。']
])

export const hasQuotaWait = status => !!status.quotaPausedUntil || status.error === 'QUOTA_EXCEEDED'
const count = n => Number.isSafeInteger(n) && n >= 0
const part = s => typeof s === 'string' && !!s && !['.', '..'].includes(s) && !/[\\/:]/.test(s)

function displayList(data) {
  const { total, retryableTotal, items } = data
  if (!count(total) || !count(retryableTotal) || retryableTotal > total ||
      !Array.isArray(items) || items.length !== Math.min(total, 200)) return null

  const rows = []
  for (const { name, hint, code, retryable } of items) {
    if (!part(name) || typeof retryable !== 'boolean' ||
        (hint != null && hint !== '.' && !(typeof hint === 'string' && hint.split(/[\\/]/).every(part)))) return null
    rows.push({
      name, retryable,
      location: hint === '.' ? '就在授权文件夹里' : hint,
      reason: reasons.get(code) ?? '暂时未能整理这张图片。'
    })
  }
  return { total, retryableTotal, rows }
}

// One page and one authorised folder own these names. An outstanding read is
// superseded by a count change, but that must not invalidate an in-flight retry.
export function useFailures(link, recheck) {
  let folder = 0
  let read = 0
  let disposed = false
  const state = shallowReactive({
    list: null, loading: false, retrying: false, notice: '',
    get canRetry() {
      const status = link.status
      return !!this.list?.retryableTotal && status?.sourceStatus === 'ACTIVE' &&
        !status.scanning && !hasQuotaWait(status)
    },
    load, retry
  })

  function clear() {
    folder++
    read++
    state.list = null
    state.notice = ''
    state.loading = false
    state.retrying = false
  }

  async function load() {
    if (disposed || state.retrying) return
    const current = ++read
    state.list = null
    state.loading = false
    if (!link.paired || !link.ready || !link.status?.root || !link.status.failed) return
    state.loading = true
    try {
      const data = await link.request('listFailures')
      if (current === read) state.list = displayList(data)
    } catch {
      // The status count remains available even when the details cannot be read.
    } finally {
      if (current === read) state.loading = false
    }
  }

  async function retry() {
    if (disposed || !state.canRetry || state.retrying) return
    const current = folder
    state.retrying = true
    state.notice = ''
    try {
      const result = await link.request('retryFailed')
      if (current !== folder) return
      if (!count(result?.count)) throw Object.assign(new Error(), { code: 'INVALID_RESPONSE' })
      state.notice = result.count ? '已将 ' + result.count + ' 项重新加入整理队列。' : '当前没有可重试项'
    } catch (error) {
      if (current !== folder) return
      if (uncertain(error)) {
        state.notice = '未收到重试结果，请核对最新进度。'
        await recheck()
      } else state.notice = messageFor(error.code)
    } finally {
      if (current === folder) {
        state.retrying = false
        await load()
      }
    }
  }

  watch([() => link.ready && link.paired ? link.identity : null, () => link.status?.root,
    () => link.status?.failed], ([owner, root], [prevOwner, prevRoot]) => {
    if (owner !== prevOwner || root !== prevRoot) clear()
    load()
  }, { immediate: true, flush: 'sync' })
  onScopeDispose(() => {
    disposed = true
    clear()
  })
  return state
}
