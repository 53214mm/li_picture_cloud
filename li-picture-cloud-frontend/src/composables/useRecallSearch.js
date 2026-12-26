import { reactive } from 'vue'
import { exactEntityId } from '../utils/entityId.js'

export function createRecallSearchController({ api, timer = globalThis, intervalMs = 1500, pageSize = 12 }) {
  const blankOne = () => ({ phase: 'idle', items: [], note: '', done: false })
  const blankMany = () => ({ ...blankOne(), total: null, hasMore: false, target: pageSize })
  const blankState = () => ({ phase: 'idle', query: '', view: '', searchId: '', scopeHint: '', errorText: '',
    kept: [], rechecking: false, one: blankOne(), many: blankMany() })
  const state = reactive(blankState())
  let generation = 0
  let keptVersion = 0
  let scheduled = null
  let pending = false
  let attempts = 0
  let cursor = 0
  let displayBatch = 1
  const batchByAsset = new Map()
  let received = []
  let serverMore = false
  let rebuildPending = false

  function dispose() {
    generation++
    if (rebuildPending) clearReceived()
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
  // 非首屏通常省略 kept。取消期间的旧回包仍可更新普通结果，但不能恢复已取消的收藏。
  function takeKept(page, version) {
    if (version === keptVersion && Array.isArray(page.kept)) state.kept = page.kept
  }
  function dropKept(assetId) {
    const id = exactEntityId(assetId)
    if (!id) return
    keptVersion++
    state.kept = state.kept.filter(item => exactEntityId(item.assetId) !== id)
  }
  // 团队权限变化不一定伴随设备通知。两种视图和收藏共用可见范围，
  // 只保留原查询、目标条数和批次归属。中断重建也不能留下半页或旧游标。
  function discardPrefix() {
    rebuildPending = true
    state.rechecking = true
    state.one = blankOne()
    Object.assign(state.many, blankMany(), { target: state.many.target })
    state.scopeHint = ''
    clearReceived()
  }
  function clearReceived() {
    if (state.rechecking) state.kept = []
    received = []
    cursor = 0
    serverMore = false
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
    return page.shownCount == null || received.length === page.shownCount
  }
  async function poll() {
    if (pending) return
    const current = generation
    const view = state.view
    const part = state[view]
    pending = true
    part.phase = part.items.length ? 'done' : 'loading'
    try {
      let result
      // 零游标也可能只是在等普通命中。继续看只扩大读取目标，不能撤下当前收藏组件。
      const readToTarget = view === 'many' && cursor === 0 && part.target > pageSize
      for (;;) {
        const previous = view === 'many' ? cursor : 0
        const version = keptVersion
        result = await api.get(state.searchId, view, previous)
        if (current !== generation) return
        if (view === 'many' && !appendPage(result)) {
          // 只允许一次从头核对。重建中的每一页仍须与本次可见累计一致。
          if (rebuildPending || previous === 0) {
            reset()
            fail(new Error('授权有变化，请重新查找。'))
            return
          }
          discardPrefix()
          part.phase = 'loading'
          state.phase = 'searching'
          continue
        }
        takeKept(result, version)
        if (view === 'one' || (!rebuildPending && !readToTarget) || !result.hasMore ||
            received.length >= part.target || cursor <= previous) break
      }
      // 重建中断时丢弃半页。切到另一视图可先核准新收藏，切回续读仍接受它的取消事件。
      if (view === 'many') rebuildPending = false
      state.rechecking = false
      scopeHint(result.pendingInScope)
      part.done = result.done
      part.note = result.note || ''
      if (view === 'one') {
        part.items = result.items || []
        if (!result.done) part.phase = 'loading'
        else if (part.items.length) part.phase = 'done'
        else part.phase = result.pickUnavailable ? 'inconclusive' : 'empty'
      } else {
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
      if (current === generation) {
        if (rebuildPending) clearReceived()
        fail(error)
      }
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
    rebuildPending = false
    clearReceived()
    displayBatch = 1
    batchByAsset.clear()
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
  return { state, search, switchView, loadMore, reset, dispose, dropKept }
}
