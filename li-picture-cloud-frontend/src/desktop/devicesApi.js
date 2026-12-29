import http from '../api/request.js'
import { exactEntityId } from '../utils/entityId.js'

const invalid = () => Object.assign(new Error('INVALID_RESPONSE'), { code: 'INVALID_RESPONSE' })

function count(value) {
  return (typeof value === 'string' || typeof value === 'number') && /^\d+$/.test(value) &&
    Number.isSafeInteger(Number(value)) ? Number(value) : null
}

function apiFailure(error) {
  const status = error?.status
  const code = status === 404 ? 'NOT_FOUND' : status >= 400 && status < 500 ? 'REJECTED' : 'REQUEST_FAILED'
  return Object.assign(new Error(code), { code, status })
}

export async function listDevices() {
  const items = await http.get('/devices').catch(error => { throw apiFailure(error) })
  if (!Array.isArray(items)) throw invalid()
  return items.map(({ id, name, status, lastSeenAt, source }) => {
    if (!exactEntityId(id) || typeof name !== 'string' || typeof status !== 'string' ||
        (source !== null && !exactEntityId(source?.id))) throw invalid()
    // Don't copy folderPath, even for the current device. The local page uses the host's path.
    return { id: String(id), name, status, lastSeenAt, source: source && {
      id: String(source.id), status: source.status, readyCount: count(source.readyCount)
    } }
  })
}

export async function approvePairing(code) {
  if (typeof code !== 'string' || !/^[A-HJ-NP-Z2-9]{8}$/.test(code)) throw invalid()
  try { await http.post('/device/pairings/' + code + '/approve') }
  catch (error) { throw apiFailure(error) }
}

export async function removeDevice(id) {
  if (!exactEntityId(id)) throw invalid()
  try { await http.delete('/devices/' + id, { timeout: 60000 }) }
  catch (error) {
    // request.js expects a JSON envelope, but the delete endpoint returns 204 without one.
    if (error?.status !== 204) throw apiFailure(error)
  }
}
