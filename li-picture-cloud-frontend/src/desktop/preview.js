import { watch } from 'vue'
import { exactEntityId } from '../utils/entityId.js'

const limit = 6

// One queue for thumbnails and originals. Cancellation invalidates delivery
// immediately, but the slot belongs to the fetch until the body settles.
export function createPreviewQueue({ link, user, session }) {
  const waiting = new Set()
  let running = 0

  function drain() {
    while (waiting.size && running < limit) {
      const next = waiting.values().next().value
      waiting.delete(next)
      running++
      next().finally(() => {
        running--
        drain()
      })
    }
  }

  return function requestPreview(item, { userId, signal, original = false } = {}) {
    const asset = exactEntityId(item?.assetId)
    const device = exactEntityId(item?.deviceId)
    const login = session.sessionKey
    const { identity, previewEpoch } = link
    const valid = () => session.sessionKey === login && session.canUseLocal && user.currentUser?.id === userId &&
      link.ready && link.readySession === login && link.paired && !link.revoking && link.identity === identity &&
      link.previewEpoch === previewEpoch && !!link.status?.root && exactEntityId(link.deviceId) === device &&
      item.kind === 'IMAGE' && item.origin === 'DEVICE' && exactEntityId(item.assetId) === asset &&
      exactEntityId(item.deviceId) === device
    if (!asset || !device || !login || !exactEntityId(userId) || !signal || signal.aborted || !valid())
      return Promise.resolve('')

    return new Promise(resolve => {
      const controller = new AbortController()
      let url = ''
      const stop = watch(valid, allowed => { if (!allowed) release() }, { flush: 'sync' })
      function release() {
        stop()
        signal.removeEventListener('abort', release)
        waiting.delete(read)
        controller.abort()
        if (url) URL.revokeObjectURL(url)
        url = ''
        resolve('')
      }

      async function read() {
        try {
          if (!valid()) return release()
          const kind = original ? 'original' : 'thumb'
          const response = await fetch(`https://device.lipicturecloud.local/${kind}/${asset}`, {
            mode: 'cors', credentials: 'omit', cache: 'no-store', redirect: 'error', signal: controller.signal
          })
          if (response.status !== 200 || controller.signal.aborted) return release()
          const blob = await response.blob()
          if (controller.signal.aborted || !valid() || !blob.size || !blob.type.startsWith('image/')) return release()
          url = URL.createObjectURL(blob)
          resolve(url)
        } catch {
          release()
        }
      }

      signal.addEventListener('abort', release, { once: true })
      waiting.add(read)
      drain()
    })
  }
}
