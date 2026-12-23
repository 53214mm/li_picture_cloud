import { computed, onBeforeUnmount, shallowReactive, shallowRef, watch } from 'vue'
import { listSpaceVOByPage } from '@/api/space'
import { listMyTeamSpaces } from '@/api/spaceUser'
import { getWorkspaceSummary } from '@/api/workspace'
import { SPACE_ROLE } from '@/constants/space'
import { exactEntityId } from '@/utils/entityId'
import { buildMySpaceQuery, groupMySpaces } from '@/utils/spaceAccess'
import { createdSpaceFor, isAccessDenied, readUsage } from '@/utils/spaceMaterial'
import { deriveWorkspaceState } from '@/utils/workspaceSummary'

const errors = { owned: '加载自己创建的空间失败', joined: '加载加入的团队失败', summary: '空间汇总暂时不可用' }
const keys = Object.keys(errors)

// 完整清单排除的 ID 不能因下一次超时重新出现。只有新清单能解除限制。
function confirmedScope(data) {
  if (data?.complete !== true || !Array.isArray(data.spaces)) return null
  const ids = new Map()
  for (const row of data.spaces) {
    const id = exactEntityId(row?.spaceId)
    if (!id || ids.has(id) || !['owned', 'joined'].includes(row.group)) return null
    ids.set(id, row.group)
  }
  return ids
}

function visibleGroups(sources, userId, scope) {
  const records = sources.owned.data?.records
  const members = sources.joined.data
  const visible = (id, group) => id && (!scope || scope.get(id) === group)
  const owned = new Map()
  for (const space of Array.isArray(records) ? records : []) {
    const id = exactEntityId(space?.id)
    if (visible(id, 'owned') && exactEntityId(space.userId) === userId) owned.set(id, space)
  }
  const joined = (Array.isArray(members) ? members : []).filter(member => {
    const id = exactEntityId(member?.spaceId)
    return visible(id, 'joined') && exactEntityId(member.userId) === userId &&
      exactEntityId(member.space?.id) === id && exactEntityId(member.space.userId) &&
      Object.values(SPACE_ROLE).includes(member.spaceRole)
  })
  return groupMySpaces([...owned.values()], joined, userId)
}

export function useMyWorkspace(user, session) {
  const identity = shallowRef(null)
  const selection = shallowRef(null)
  const scope = shallowRef(null)
  const sources = shallowReactive({})
  const generation = { owned: 0, joined: 0, summary: 0 }
  const groups = computed(() => visibleGroups(sources, identity.value?.userId, scope.value))
  const spaces = computed(() => {
    const { privateSpaces, ownedTeamSpaces, joinedTeamSpaces } = groups.value
    return [...privateSpaces, ...ownedTeamSpaces, ...joinedTeamSpaces]
  })
  const state = computed(() => {
    const login = identity.value
    const result = deriveWorkspaceState({
      ...sources, generation, identity: login, sessionKey: login?.sessionKey, userId: login?.userId,
      createdId: login?.createdId, selectedId: selection.value?.id,
      targetSessionKey: selection.value ? selection.value.sessionKey : login?.sessionKey
    })
    // 旧版换图可能多计额度。用量不能代替原件数，也不能据矛盾的零值推荐首传。
    if (result.originals === 0 && spaces.value.some(s => readUsage(s.totalCount) > 0 || readUsage(s.totalSize) > 0)) {
      return { ...result, status: 'unknown', complete: false, canFirstUpload: false, targetId: null,
        writableIds: [], retry: ['owned', 'joined', 'summary'], usageConflict: true }
    }
    return result
  })
  const counts = computed(() => new Map(state.value.spaces.map(row => [row.spaceId, row])))
  function select(space) {
    // 空字符串代表必须重选。null 才允许按本次创建提示或唯一可写空间预选。
    selection.value = {
      id: space ? String(space.id) : '', sessionKey: identity.value.sessionKey,
      name: space?.spaceName, owner: String(space?.userId), type: space?.spaceType
    }
  }
  function denied(space) {
    select(null)
    scope.value = new Map(spaces.value.filter(s => String(s.id) !== String(space?.id))
      .map(s => [String(s.id), String(s.userId) === identity.value.userId ? 'owned' : 'joined']))
    return refresh()
  }
  watch(state, next => {
    const last = selection.value
    if (!last?.id || next.status === 'loading') return
    const item = spaces.value.find(s => String(s.id) === last.id)
    const permission = counts.value.get(last.id)
    if (!item || item.spaceName !== last.name || String(item.userId) !== last.owner ||
        item.spaceType !== last.type || permission?.canUpload === false || next.status === 'reselect') select(null)
  })
  const ownerComplete = computed(() => {
    const page = sources.owned.data
    return sources.owned.status === 'success' && Array.isArray(page?.records) &&
      readUsage(page.current) === 1 && readUsage(page.size) > 0 &&
      (page.pages === undefined || readUsage(page.pages) === (page.records.length ? 1 : 0)) &&
      readUsage(page.total) === page.records.length && page.records.length <= page.size &&
      page.records.length === groups.value.privateSpaces.length + groups.value.ownedTeamSpaces.length
  })

  let controller
  let batch
  function invalidate(key, status = 'idle', error = '') {
    if (key === 'summary') controller?.abort()
    sources[key] = { status, error, generation: ++generation[key], sessionKey: identity.value?.sessionKey }
  }

  async function read(key, login) {
    if (key === 'summary') {
      controller?.abort()
      controller = new AbortController()
    }
    const request = { sessionKey: login.sessionKey, generation: ++generation[key] }
    // 普通刷新保留上次成功的显示内容。纯函数只会采纳本代 success。
    sources[key] = { ...request, status: 'loading', data: sources[key].data }
    const current = () => identity.value === login && request.generation === generation[key]
    try {
      const data = await (key === 'owned' ? listSpaceVOByPage(buildMySpaceQuery(login.userId))
        : key === 'joined' ? listMyTeamSpaces() : getWorkspaceSummary({ signal: controller.signal }))
      if (!current()) return
      if (key === 'summary') scope.value = confirmedScope(data) ?? scope.value
      sources[key] = { ...request, status: 'success', data }
    } catch (error) {
      if (!current()) return
      if (isAccessDenied(error)) {
        const all = key === 'summary' || error.status === 401 || error.code === 40100
        if (all) scope.value = new Map()
        for (const source of all ? keys : [key]) invalidate(source, 'revoked', '访问权限已变化，请重新核对。')
        return
      }
      sources[key] = { ...sources[key], status: 'failed', error: error?.message || errors[key] }
    }
  }

  function refresh(key = 'all') {
    const login = identity.value
    if (!login || sources[key]?.status === 'loading') return
    if (keys.every(k => sources[k].status === 'revoked')) key = 'all'
    const reads = []
    for (const group of ['owned', 'joined']) {
      if (key === 'all' || key === group) reads.push(read(group, login))
    }
    // 同一轮两个分组一同重试只补一份汇总。之后的新重试替换旧汇总。
    if (!batch || key === 'all') {
      const pending = read('summary', login)
      batch = pending
      queueMicrotask(() => { if (batch === pending) batch = null })
    }
    return Promise.all([...reads, batch])
  }

  function reset() {
    identity.value = null
    selection.value = null
    scope.value = null
    batch = null
    for (const key of keys) invalidate(key)
  }

  watch([() => user.currentUser, () => user.currentUser?.id, () => user.currentUser?.userRole,
    () => user.authReady, () => user.isLoggedIn, () => session.sessionKey],
  ([currentUser, id, , ready, loggedIn, sessionKey], previous) => {
    reset()
    const userId = exactEntityId(id)
    if (!ready || !loggedIn || !sessionKey || !userId) return
    const login = { key: Symbol(), currentUser, userId, sessionKey, createdId: createdSpaceFor(currentUser) }
    identity.value = login
    // 登录对象与 Pinia 的会话标识可能在同一轮依次更换。
    if (!previous.length) refresh()
    else queueMicrotask(() => { if (identity.value === login) refresh() })
  }, { immediate: true, flush: 'sync' })
  onBeforeUnmount(reset)
  return { sources, identity, select, denied, groups, spaces, counts, state, ownerComplete, refresh }
}
