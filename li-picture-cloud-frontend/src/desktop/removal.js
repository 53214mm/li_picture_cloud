import { onScopeDispose, shallowReactive, watch } from 'vue'
import { listDevices, removeDevice } from './devicesApi.js'
import { uncertain } from './messages.js'

const changed = '授权或影响张数已变化，请重新核对后再确认。'
const unverified = '暂时无法核实授权或影响张数，请重新核对。'
const failed = '这次没能移除，授权仍在。'
const validSource = new Set(['ACTIVE', 'PAUSED', 'UNAVAILABLE'])

// Only the device endpoint can report an explicitly empty device. Missing
// fields, conflicting local data and unreadable counts cannot enable a write.
function impact(device, folder, local) {
  if (!device || device.status !== 'ACTIVE') return null
  const source = device.source
  if (source === null) return folder || local?.hasSource ? null : { id: null, count: null }
  if (!validSource.has(source.status) || source.readyCount == null || source.matchesRoot === false) return null
  return { id: source.id, count: source.readyCount }
}

export function useRemoval({ target, link, session, cancel, success }) {
  const folder = target.kind === 'folder'
  const login = session.sessionKey
  const identity = link.identity
  const here = link.ready && link.paired && link.deviceId === target.id
  const local = here ? { id: target.id, root: link.status?.root, hasSource: !!link.status } : null
  const sourceEpoch = link.resultsEpoch.value
  const state = shallowReactive({ busy: false, reading: false, impact: null, message: '', check, confirm })
  let stopped = false
  let unknown = false
  const sameAccount = () => login && session.sessionKey === login && link.identity === identity
  const sameDevice = () => sameAccount() && (!here || (link.ready && link.paired && link.deviceId === target.id))
  const sameTarget = () => sameDevice() && (!folder || (here && target.root === local.root)) &&
    (!here || (link.status?.root === local.root && link.resultsEpoch.value === sourceEpoch))
  const active = () => !stopped && sameTarget()

  function stop() {
    stopped = true
    state.impact = null
  }
  watch([() => session.sessionKey, () => link.identity, () => link.status?.root], () => {
    if (!sameTarget()) {
      stop()
      cancel()
    }
  }, { flush: 'sync' })
  onScopeDispose(stop)

  async function read() {
    const items = await listDevices(local)
    const matches = items.filter(device => device.id === target.id)
    if (matches.length > 1) throw new Error('INVALID_RESPONSE')
    const device = matches[0]
    return {
      items, gone: !device || device.status === 'REVOKED' || (folder && device.source === null),
      value: folder || device?.name === target.name ? impact(device, folder, local) : null
    }
  }

  // A confirmed device DELETE also retires that binding if the folder vanished
  // during the write. A folder removal must never clear a replacement source.
  function finish({ items, verify = true, reload = false } = {}) {
    if (folder ? !sameTarget() : !sameDevice()) return
    if (!stopped) success(items, reload)
    stop()
    if (folder) link.removedFolder()
    else if (here) link.removedDevice(target.id, verify)
  }

  async function check(first = false) {
    if (!active() || state.busy || state.reading) return
    state.impact = null
    state.reading = true
    state.message = ''
    try {
      const { value, gone, items } = await read()
      if (!active()) return
      if (unknown && gone) return finish({ items, verify: false })
      if (first && !folder && value && (target.sourceId !== value.id || target.count !== value.count)) {
        state.message = target.sourceId === value.id && target.count == null ? unverified : changed
        return
      }
      state.impact = value
      if (unknown && value) state.message = '未收到移除结果，核对时授权仍在。请确认后再试。'
    } catch (error) {
      if (active()) state.message = error.status === 404 ? '设备功能暂未开放，请稍后核对。' : '暂时无法获取设备信息，请稍后再试。'
    } finally {
      state.reading = false
    }
  }

  async function resolveFailure(error) {
    if (!folder && error.code === 'NOT_FOUND') {
      finish({ reload: true })
      return
    }
    if (!uncertain(error) && !['NOT_FOUND', 'SOURCE_NOT_ACTIVE'].includes(error.code)) {
      if (!stopped) state.message = failed
      return
    }
    unknown = true
    state.impact = null
    if (here) link.request('recheck').catch(() => { /* Only the subsequent reads are evidence. */ })
    state.busy = false
    await check()
  }

  async function confirm() {
    if (!active() || !state.impact || state.reading || state.busy) return
    state.busy = true
    state.message = ''
    const shown = state.impact
    try {
      let current
      try { current = (await read()).value } catch { /* Fail closed on unavailable evidence. */ }
      if (!active()) return
      if (!current || shown.id !== current.id || shown.count !== current.count) {
        state.impact = null
        state.message = current ? changed : unverified
        return
      }
      try {
        if (folder) {
          const reply = await link.request('removeSource')
          if (!reply || typeof reply !== 'object' || Array.isArray(reply))
            throw Object.assign(new Error(), { code: 'INVALID_RESPONSE' })
        } else await removeDevice(target.id)
      } catch (error) {
        if (folder ? sameTarget() : sameDevice()) await resolveFailure(error)
        return
      }
      finish()
    } finally {
      state.busy = false
    }
  }

  check(true)
  return state
}
