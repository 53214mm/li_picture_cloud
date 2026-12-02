import { reactive } from 'vue'

export function createRecallSearchController({ api, timer = globalThis, intervalMs = 1500 }) {
  const state = reactive({ phase: 'idle', items: [], note: '', errorText: '', scopeHint: '' })
  let generation = 0
  let scheduled = null

  function dispose() {
    generation++
    if (scheduled !== null) timer.clearTimeout(scheduled)
    scheduled = null
  }

  function scopeHint(value) {
    const count = Number(value)
    state.scopeHint = count > 0 ? `还有 ${count} 张图在整理，这次只查了已经整理好的部分` : ''
  }

  async function search(query) {
    dispose()
    const current = generation
    Object.assign(state, { phase: 'searching', items: [], note: '', errorText: '', scopeHint: '' })
    const fail = error => {
      if (current !== generation) return
      state.phase = 'error'
      state.errorText = error?.message || '找图失败，请再试一次'
    }

    try {
      const created = await api.create(query)
      if (current !== generation) return
      scopeHint(created.pendingInScope)
      let attempts = 0
      async function poll() {
        if (current !== generation) return
        try {
          const result = await api.get(created.searchId, created.view)
          if (current !== generation) return
          scopeHint(result.pendingInScope ?? created.pendingInScope)
          if (result.done) {
            state.items = result.items || []
            state.note = result.note || ''
            state.phase = state.items.length ? 'done' : 'empty'
          } else if (++attempts >= 40) {
            fail(new Error('绫页这次找得太久了，请再试一次'))
          } else {
            scheduled = timer.setTimeout(poll, intervalMs)
          }
        } catch (error) { fail(error) }
      }
      await poll()
    } catch (error) { fail(error) }
  }

  return { state, search, dispose }
}
