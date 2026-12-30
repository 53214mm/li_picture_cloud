export function timeoutFor(type) {
  if (type === 'hello') return 5000
  if (type === 'pickFolder') return 0
  if (type === 'removeSource') return 70000
  if (['recallCreate', 'recallGet', 'keepPut', 'keepPatch', 'keepDelete'].includes(type)) return 25000
  if (['pair', 'enableSource', 'pause', 'resume'].includes(type)) return 35000
  return 10000
}

const failure = (code, data) => Object.assign(new Error(code), { code, data })

// BridgeHost uses PostWebMessageAsString for both replies and notices. Never listen on window.
export function connectHost(scope) {
  const channel = scope && scope === scope.top && scope.chrome?.webview
  let available = typeof channel?.postMessage === 'function' && typeof channel.addEventListener === 'function'
  const waiting = new Map()
  const subscribers = new Set()

  function receive({ data }) {
    let message
    try { message = JSON.parse(data) } catch { return }
    if (!message || typeof message !== 'object') return
    if (typeof message.id === 'string') {
      waiting.get(message.id)?.(message)
    } else if (!('id' in message) && typeof message.type === 'string') {
      for (const handler of subscribers) handler(message.type, message.payload)
    }
  }

  function request(type, payload = {}, timeoutMs = timeoutFor(type)) {
    return new Promise((resolve, reject) => {
      if (!available) return reject(failure('UNAVAILABLE'))
      const id = crypto.randomUUID()
      const timer = timeoutMs ? setTimeout(() => finish({ ok: false, error: 'TIMEOUT' }), timeoutMs) : null
      function finish(reply) {
        if (!waiting.delete(id)) return
        clearTimeout(timer)
        if (reply.ok === true && 'data' in reply) resolve(reply.data)
        else if (reply.ok === false && typeof reply.error === 'string' && /^[A-Z0-9_]+$/.test(reply.error))
          reject(failure(reply.error, reply.data))
        else reject(failure('INVALID_RESPONSE'))
      }
      waiting.set(id, finish)
      try { channel.postMessage({ id, type, payload }) }
      catch { finish({ ok: false, error: 'REQUEST_FAILED' }) }
    })
  }

  if (available) channel.addEventListener('message', receive)
  return {
    get available() { return available },
    request,
    notify(type, payload = {}) {
      if (!available || !['recallSubscribe', 'recallReady', 'recallUnsubscribe'].includes(type)) return
      try { channel.postMessage({ type, payload }) }
      catch { /* A closing document has no receiver. */ }
    },
    subscribe(fn) {
      subscribers.add(fn)
      return () => subscribers.delete(fn)
    },
    close() {
      if (available) channel.removeEventListener('message', receive)
      available = false
      subscribers.clear()
      for (const finish of waiting.values()) finish({ ok: false, error: 'UNAVAILABLE' })
    }
  }
}
