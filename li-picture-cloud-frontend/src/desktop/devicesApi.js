import http from '../api/request.js'
import { exactEntityId } from '../utils/entityId.js'

const invalid = () => Object.assign(new Error('INVALID_RESPONSE'), { code: 'INVALID_RESPONSE' })

function count(value) {
  return (typeof value === 'string' || typeof value === 'number') && /^\d+$/.test(value) &&
    Number.isSafeInteger(Number(value)) ? Number(value) : null
}

function apiFailure(error) {
  const status = error?.status
  // A disabled route also returns HTTP 404, with no business response.
  const missing = status === 404 && error.code === 40400 && error.message === 'NOT_FOUND'
  const rejected = status >= 400 && status < 500 && status !== 404 && status !== 408
  const code = missing ? 'NOT_FOUND' : rejected ? 'REJECTED' : 'REQUEST_FAILED'
  return Object.assign(new Error(code), { code, status })
}

const normalPath = path => typeof path === 'string' ? path.replaceAll('/', '\\').replace(/\\+$/, '') : null

export async function listDevices(local) {
  const items = await http.get('/devices').catch(error => { throw apiFailure(error) })
  if (!Array.isArray(items)) throw invalid()
  return items.map(({ id, name, status, lastSeenAt, source }) => {
    if (!exactEntityId(id) || typeof name !== 'string' || typeof status !== 'string' ||
        (source !== null && !exactEntityId(source?.id))) throw invalid()
    // Don't copy folderPath, even for the current device. The local page uses the host's path.
    const summary = source && { id: String(source.id), status: source.status, readyCount: count(source.readyCount) }
    if (summary && local?.root && local.id === String(id))
      summary.matchesRoot = normalPath(local.root) === normalPath(source.folderPath)
    return { id: String(id), name, status, lastSeenAt, source: summary }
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
    if (error?.status === 204) return
    throw apiFailure(error)
  }
  // A JSON success envelope isn't the specified 204. Verify membership first.
  throw invalid()
}
