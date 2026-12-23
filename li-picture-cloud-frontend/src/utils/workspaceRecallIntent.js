import { nextTick } from 'vue'
import { exactEntityId } from './entityId.js'

// 这一条指令只活在当前标签页的本次导航内。路由历史不保存线索或登录资料。
let pending = null

function clear(item) {
  item.query = null
  if (pending === item) pending = null
}

export function cancelWorkspaceRecall(login) {
  if (pending && pending.login === login) clear(pending)
}

export async function navigateWorkspaceRecall(router, login, value) {
  const query = value.trim()
  const userId = exactEntityId(login?.currentUser?.id)
  if (!userId || !login.sessionKey || !query || query.length > 200 || pending?.login === login) return false
  if (pending) clear(pending)
  const token = Array.from(globalThis.crypto.getRandomValues(new Uint8Array(16)),
    byte => byte.toString(16).padStart(2, '0')).join('')
  const item = { login, token, query, userId, role: login.currentUser.userRole, consumed: false }
  pending = item
  try {
    const failure = await router.push({ name: 'recall', state: { workspaceRecall: token } })
    if (failure) return false
    // 等待目标页挂载。旧页面先卸载是正常转场，不能提前删除。
    await nextTick()
    return item.consumed
  } catch {
    return false
  } finally {
    clear(item)
  }
}

export function consumeWorkspaceRecall(router, sessionKey, currentUser) {
  const item = pending
  const route = router.currentRoute.value
  if (!item || route.name !== 'recall' || router.options.history.state?.workspaceRecall !== item.token) return null
  const query = item.query
  clear(item)
  if (route.redirectedFrom || route.fullPath !== '/recall' || item.login.sessionKey !== sessionKey ||
      item.login.currentUser !== currentUser || item.userId !== exactEntityId(currentUser?.id) ||
      item.role !== currentUser.userRole) return null
  item.consumed = true
  return query
}
