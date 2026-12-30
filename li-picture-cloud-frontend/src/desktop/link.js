import { shallowReactive, watch } from 'vue'
import { exactEntityId } from '../utils/entityId.js'
import { messageFor } from './messages.js'
import { trayReceiver } from './recall/tray.js'

const changed = () => Object.assign(new Error('ACCOUNT_CHANGED'), { code: 'ACCOUNT_CHANGED' })

export function createDesktopLink({ host, user, session, resultsEpoch, router }) {
  const tray = router && host.available ? trayReceiver(host, router, session) : null
  const link = shallowReactive({
    ready: false, readySession: null, paired: false, deviceId: null, deviceName: '',
    status: null, notice: '', previewEpoch: 0, resultsEpoch, identity: Symbol(),
    pairingVersion: 0, revoking: false, request, refresh, removedDevice, removedFolder, dispose
  })
  let generation = 0
  let statusVersion = 0
  let disposed = false
  let removedId = null
  let lastBoundId = null
  let removedFolderDevice = null
  let inFlight = null
  let retryTimer = null

  function invalidateProbe() {
    generation++
    inFlight = null
    clearTimeout(retryTimer)
    retryTimer = null
  }

  function forgetDevice() {
    link.paired = false
    link.identity = Symbol()
    link.deviceId = null
    link.deviceName = ''
    link.status = null
    link.previewEpoch++
  }

  function lock() {
    invalidateProbe()
    link.revoking = false
    if (link.ready) resultsEpoch.value++
    link.ready = false
    link.readySession = null
    link.notice = ''
    forgetDevice()
  }

  function updateStatus(status) {
    const next = status?.sourceStatus ? status : null
    if (next && removedFolderDevice === link.deviceId) return
    if (!next && removedFolderDevice === link.deviceId) removedFolderDevice = null
    if (link.status && (!next || link.status.root !== next.root)) {
      link.previewEpoch++
      resultsEpoch.value++
    }
    link.status = next
    statusVersion++
  }

  function removedFolder() {
    if (!link.status) return
    updateStatus(null)
    link.notice = '已移除文件夹，本机原文件保留。'
    // An older status push can still be queued behind the successful reply.
    removedFolderDevice = link.deviceId
  }

  function removedDevice(id, check = true) {
    if (!link.ready || !link.paired || link.deviceId !== id) return
    invalidateProbe()
    removedId = id
    link.revoking = true
    resultsEpoch.value++
    forgetDevice()
    if (check) request('recheck').catch(() => { /* Wait for deviceRevoked or a new verified binding. */ })
  }

  function refresh() {
    const key = session.sessionKey
    if (disposed || !host.available || key == null) return
    if (inFlight) return inFlight.promise
    invalidateProbe()
    const probe = { again: false }
    inFlight = probe
    probe.promise = verify(key, probe)
    return probe.promise
  }

  function notified() {
    // One new read after a burst of notices. The earlier answer cannot unlock the page.
    if (inFlight) inFlight.again = true
    else refresh()
  }

  async function verify(key, probe) {
    const before = statusVersion
    let data
    try {
      data = await host.request('hello')
    } catch {
      if (probe !== inFlight || key !== session.sessionKey) return
      lock()
      const current = generation
      retryTimer = setTimeout(() => {
        if (generation === current && key === session.sessionKey) refresh()
      }, 2000)
      return
    }
    if (probe !== inFlight || key !== session.sessionKey) return
    inFlight = null
    const id = exactEntityId(user.currentUser?.id)
    const bound = data?.deviceId != null
    if (!id || data?.session?.verified !== true || data.session.userId !== id ||
        (bound && (!exactEntityId(data.deviceId) || data.boundUserId !== id))) {
      lock()
      if (probe.again) return refresh()
      return
    }
    if (probe.again) return refresh()
    if (bound && data.deviceId === removedId) return
    lastBoundId = data.deviceId ?? null
    link.revoking = false
    removedId = null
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
      link.identity === identity && (link.revoking ? type === 'recheck' : type === 'pair' || link.paired)
    if (!valid()) throw changed()
    if (type === 'enableSource') removedFolderDevice = null
    const data = await host.request(type, payload).catch(error => { throw valid() ? error : changed() })
    if (!valid()) throw changed()
    return data
  }

  function notice(type, payload) {
    if (type === 'focusRecall' || type === 'recallChallenge') return tray?.notice(type, payload)
    if (type === 'sessionChanged') {
      tray?.clear()
      return lock()
    }
    if (type === 'identityChanged') return notified()
    if (type === 'deviceRevoked' && (link.ready || removedId != null || lastBoundId != null)) {
      invalidateProbe()
      removedId = link.deviceId ?? lastBoundId ?? removedId
      if (link.paired) resultsEpoch.value++
      forgetDevice()
      return refresh()
    }
    if (!link.ready) return
    if (type === 'paired' || type === 'pairFailed') {
      link.pairingVersion++
      if (type === 'pairFailed' && !link.paired) link.notice = messageFor(payload?.error)
      return notified()
    }
    if (!link.paired) return
    if (type === 'statusChanged') updateStatus(payload)
    if (type === 'previewsInvalidated') link.previewEpoch++
  }

  const unsubscribe = host.subscribe(notice)
  const stop = watch(() => session.sessionKey, () => {
    lastBoundId = null
    lock()
    refresh()
  }, { immediate: true, flush: 'sync' })

  function dispose() {
    if (disposed) return
    disposed = true
    tray?.dispose()
    stop()
    unsubscribe()
    lock()
    host.close?.()
  }

  if (tray) host.notify('recallSubscribe')
  return link
}
