import { reactive } from 'vue'

export function createRecallSearchController({ api, timer = globalThis, intervalMs = 1500, pageSize = 12 }) {
  const blankOne = () => ({ phase: 'idle', items: [], note: '', done: false })
  const blankMany = () => ({ ...blankOne(), total: null, hasMore: false, target: pageSize })
  const blankState = () => ({ phase: 'idle', query: '', view: '', searchId: '', scopeHint: '', errorText: '',
    one: blankOne(), many: blankMany() })
  const state = reactive(blankState())
  let generation = 0
  let scheduled = null
  let pending = false
  let attempts = 0
  let cursor = 0
  let displayBatch = 1
  const batchByAsset = new Map()
  let received = []
  let serverMore = false

  function dispose() {
    generation++
    if (scheduled !== null) timer.clearTimeout(scheduled)
    scheduled = null
    pending = false
    attempts = 0
  }
  function scopeHint(value) {
    if (value !== undefined && value !== null) state.scopeHint = Number(value) > 0
      ? `还有 ${value} 张图在整理，这次只查了已经整理好的部分` : ''
  }
  function fail(error) {
    state.phase = 'error'
    state.errorText = error?.message || '找图失败，请再试一次'
  }
  function showMany() {
    const many = state.many
    // 只给首次显示的项分批，保留已有卡片和进行中的预览。前缀失效时两份列表会一起清空。
    const added = received.slice(many.items.length, many.target).map(item => {
      const id = String(item.assetId)
      if (!batchByAsset.has(id)) batchByAsset.set(id, displayBatch)
      return { ...item, batch: batchByAsset.get(id) }
    })
    if (added.length) many.items.push(...added)
    many.hasMore = serverMore || received.length > many.target
    many.phase = many.items.length ? 'done' : (many.done ? 'empty' : 'loading')
  }
  function appendPage(page) {
    const seen = new Set(received.map(item => String(item.assetId)))
    for (const item of page.items || []) {
      const id = String(item.assetId)
      if (!seen.has(id)) {
        received.push(item)
        seen.add(id)
      }
    }
    cursor = page.nextCursor ?? page.shownCount ?? received.length
  }
  async function poll() {
    if (pending) return
    const current = generation
    const view = state.view
    const part = state[view]
    pending = true
    part.phase = part.items.length ? 'done' : 'loading'
    try {
      let result = await api.get(state.searchId, view, view === 'many' ? cursor : 0)
      if (current !== generation) return
      scopeHint(result.pendingInScope)
      part.done = result.done
      part.note = result.note || ''
      if (view === 'one') {
        part.items = result.items || []
        if (!result.done) part.phase = 'loading'
        else if (part.items.length) part.phase = 'done'
        else part.phase = result.pickUnavailable ? 'inconclusive' : 'empty'
      } else {
        const continuing = cursor > 0
        appendPage(result)
        if (continuing && result.shownCount != null && received.length !== result.shownCount) {
          // Earlier matches changed visibility. Rebuild the visible prefix in the same session.
          received = []
          part.items = []
          cursor = 0
          do {
            const previous = cursor
            result = await api.get(state.searchId, view, cursor)
            if (current !== generation) return
            appendPage(result)
            if (cursor <= previous) break
          } while (received.length < part.target && result.hasMore)
          part.done = result.done
          part.note = result.note || ''
          scopeHint(result.pendingInScope)
        }
        part.total = result.totalCount ?? null
        serverMore = Boolean(result.hasMore)
        showMany()
      }
      state.phase = part.phase === 'loading' ? 'searching' : 'ready'
      if (!result.done && (view === 'one' || part.items.length < part.target)) {
        if (++attempts >= 40) fail(new Error('绫页这次找得太久了，请再试一次'))
        else scheduled = timer.setTimeout(() => current === generation && poll(), intervalMs)
      }
    } catch (error) {
      if (current === generation) fail(error)
    } finally {
      if (current === generation) pending = false
    }
  }
  async function switchView(view) {
    if (!state.searchId || !['one', 'many'].includes(view) || state.view === view) return
    dispose()
    state.errorText = ''
    state.view = view
    const part = state[view]
    if (part.done || (view === 'many' && part.items.length >= part.target)) {
      state.phase = 'ready'
      return
    }
    state.phase = part.items.length ? 'ready' : 'searching'
    await poll()
  }
  function reset() {
    dispose()
    Object.assign(state, blankState())
    received = []
    displayBatch = 1
    batchByAsset.clear()
    cursor = 0
    serverMore = false
  }
  async function search(query) {
    reset()
    const current = generation
    state.phase = 'searching'
    state.query = query
    try {
      const created = await api.create(query)
      if (current !== generation) return
      state.searchId = created.searchId
      scopeHint(created.pendingInScope)
      await switchView(created.view)
    } catch (error) {
      if (current === generation) fail(error)
    }
  }
  async function loadMore() {
    const many = state.many
    if (state.view !== 'many' || pending || !many.hasMore) return
    dispose()
    displayBatch++
    many.target += pageSize
    showMany()
    if (many.items.length < many.target && serverMore) await poll()
  }
  return { state, search, switchView, loadMore, reset, dispose }
}
