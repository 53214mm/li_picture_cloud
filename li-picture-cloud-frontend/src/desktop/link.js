import { shallowReactive, watch } from 'vue'
import { exactEntityId } from '../utils/entityId.js'
import { messageFor } from './messages.js'

const changed = () => Object.assign(new Error('ACCOUNT_CHANGED'), { code: 'ACCOUNT_CHANGED' })

export function createDesktopLink({ host, user, session, resultsEpoch }) {
  const link = shallowReactive({
    ready: false, readySession: null, paired: false, deviceId: null, deviceName: '',
    status: null, notice: '', previewEpoch: 0, resultsEpoch, identity: Symbol(),
    pairingVersion: 0, request, refresh, dispose
  })
  let generation = 0
  let statusVersion = 0
  let disposed = false

  function forgetDevice() {
    link.paired = false
    link.identity = Symbol()
    link.deviceId = null
    link.deviceName = ''
    link.status = null
    link.previewEpoch++
  }

  function lock() {
    generation++
    if (link.ready) resultsEpoch.value++
    link.ready = false
    link.readySession = null
    link.notice = ''
    forgetDevice()
  }

  function updateStatus(status) {
    const next = status?.sourceStatus ? status : null
    if (link.status && (!next || link.status.root !== next.root)) {
      link.previewEpoch++
      resultsEpoch.value++
    }
    link.status = next
    statusVersion++
  }

  async function refresh() {
    const key = session.sessionKey
    if (disposed || !host.available || key == null) return
    const check = ++generation
    const before = statusVersion
    let data
    try { data = await host.request('hello') } catch { /* A failed probe cannot confirm an identity. */ }
    if (disposed || check !== generation || key !== session.sessionKey) return
    const id = exactEntityId(user.currentUser?.id)
    const bound = data?.deviceId != null
    if (!id || data?.session?.verified !== true || data.session.userId !== id ||
        (bound && (!exactEntityId(data.deviceId) || data.boundUserId !== id))) {
      lock()
      return
    }
    if (link.deviceId !== (data.deviceId ?? null)) {
      if (link.paired) resultsEpoch.value++
      forgetDevice()
      link.notice = ''
    }
    link.deviceId = data.deviceId ?? null
    link.deviceName = bound ? data.deviceName : ''
    link.paired = bound
    if (bound && statusVersion === before) updateStatus(data.source)
    link.readySession = key
    link.ready = true
  }

  async function request(type, payload = {}) {
    const identity = link.identity
    const valid = () => !disposed && link.ready && link.readySession === session.sessionKey &&
      link.identity === identity && (type === 'pair' || link.paired)
    if (!valid()) throw changed()
    const data = await host.request(type, payload).catch(error => { throw valid() ? error : changed() })
    if (!valid()) throw changed()
    return data
  }

  function notice(type, payload) {
    if (type === 'sessionChanged') return lock()
    if (type === 'identityChanged') return refresh()
    if (!link.ready) return
    if (type === 'paired' || type === 'pairFailed') {
      link.pairingVersion++
      if (type === 'pairFailed' && !link.paired) link.notice = messageFor(payload?.error)
      return refresh()
    }
    if (type === 'deviceRevoked') {
      if (link.paired) resultsEpoch.value++
      forgetDevice()
      return refresh()
    }
    if (!link.paired) return
    if (type === 'statusChanged') updateStatus(payload)
    if (type === 'previewsInvalidated') link.previewEpoch++
  }

  const unsubscribe = host.subscribe(notice)
  const stop = watch(() => session.sessionKey, () => {
    lock()
    refresh()
  }, { immediate: true, flush: 'sync' })

  function dispose() {
    disposed = true
    stop()
    unsubscribe()
    lock()
    host.close?.()
  }

  return link
}
