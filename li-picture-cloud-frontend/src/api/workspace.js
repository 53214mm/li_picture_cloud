import request from './request.js'

export function getWorkspaceSummary({ signal } = {}) {
  return request.get('/workspace/summary', { signal })
}
