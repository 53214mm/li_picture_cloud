import { messageFor } from '../messages.js'

// The collection editor advances this on a successful change. No notes or results are cached here.
const revisions = new WeakMap()
export function markKeepsChanged(link) {
  revisions.set(link, Symbol())
}

function failure(code, detail) {
  const message = typeof detail === 'string' && detail.trim() ? detail : messageFor(code)
  return Object.assign(new Error(message), { code })
}

export function pickRecallApi(link, session) {
  if (!link || !session?.sessionKey) return null
  const { identity, deviceId, resultsEpoch } = link
  const key = session.sessionKey
  const epoch = resultsEpoch.value
  const valid = () => session.canUseLocal && session.sessionKey === key && link.readySession === key &&
    link.ready && link.paired && !link.revoking && !!deviceId && deviceId === link.deviceId &&
    link.identity === identity && resultsEpoch.value === epoch
  if (!valid()) return null

  async function send(type, payload) {
    if (!valid()) throw failure('ACCOUNT_CHANGED')
    let data
    try {
      data = await link.request(type, payload)
    } catch (error) {
      if (!valid()) throw failure('ACCOUNT_CHANGED')
      throw failure(error?.code, error?.data?.message)
    }
    if (!valid()) throw failure('ACCOUNT_CHANGED')
    if (!data || typeof data !== 'object' || Array.isArray(data)) throw failure('INVALID_RESPONSE')
    return data
  }

  return {
    create: query => send('recallCreate', { query }),
    async get(searchId, view, cursor = 0) {
      const version = revisions.get(link)
      const page = await send('recallGet', { searchId, view, cursor })
      if (version === revisions.get(link) || !('kept' in page)) return page
      const current = { ...page }
      delete current.kept
      return current
    }
  }
}
