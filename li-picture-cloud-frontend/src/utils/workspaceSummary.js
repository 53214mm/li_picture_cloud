import { exactEntityId } from './entityId.js'
import { SPACE_ROLE, SPACE_TYPE } from '../constants/space.js'

function count(value) {
  if (typeof value === 'string' && /^(0|[1-9]\d*)$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) && value >= 0 ? value : null
}

function ownedSpaces(page, userId) {
  const size = count(page?.size)
  if (!Array.isArray(page?.records) || count(page.total) !== page.records.length ||
      !size || size < page.records.length ||
      count(page.current) !== 1 || (page.pages !== undefined && count(page.pages) !== (page.records.length ? 1 : 0))) return null
  const spaces = new Map()
  for (const space of page.records) {
    const id = exactEntityId(space?.id)
    if (!id || spaces.has(id) || exactEntityId(space.userId) !== userId ||
        ![SPACE_TYPE.PRIVATE, SPACE_TYPE.TEAM].includes(space.spaceType)) return null
    spaces.set(id, { spaceType: space.spaceType })
  }
  return spaces
}

function joinedSpaces(memberships, userId, owned, platformAdmin) {
  if (!Array.isArray(memberships)) return null
  const spaces = new Map()
  const seen = new Set()
  for (const membership of memberships) {
    const id = exactEntityId(membership?.spaceId)
    if (!id || seen.has(id) || exactEntityId(membership.userId) !== userId) return null
    seen.add(id)
    const space = membership.space
    // 两组旧接口会返回已删空间的空成员项和自己创建的团队。
    if (space === null) continue
    if (exactEntityId(space?.id) !== id || !exactEntityId(space.userId)) return null
    if (space.spaceType === SPACE_TYPE.PRIVATE) continue
    if (space.spaceType !== SPACE_TYPE.TEAM) return null
    if (exactEntityId(space.userId) === userId) {
      if (owned && owned.get(id)?.spaceType !== SPACE_TYPE.TEAM) return null
      continue
    }
    const role = membership.spaceRole
    if (owned?.has(id) || !Object.values(SPACE_ROLE).includes(role)) return null
    const canUpload = platformAdmin || role === SPACE_ROLE.ADMIN || role === SPACE_ROLE.EDITOR
    spaces.set(id, { spaceType: space.spaceType, canUpload })
  }
  return spaces
}

function current(input, key) {
  const result = input[key]
  const expected = input.generation?.[key]
  if (result?.sessionKey !== input.sessionKey || !Number.isSafeInteger(expected) ||
      expected < 0 || result.generation !== expected) return null
  return result
}

function firstUpload(input, spaces) {
  const writable = spaces.filter(space => space.canUpload)
  const writableIds = writable.map(space => space.spaceId)
  if (writable.length === 0) return { status: 'read-only' }
  const sameSession = input.targetSessionKey === input.sessionKey
  let target
  if (input.selectedId != null) {
    target = sameSession && writable.find(space => space.spaceId === exactEntityId(input.selectedId))
    if (!target) return { status: 'reselect', writableIds }
  } else {
    target = sameSession && writable.find(space => space.group === 'owned' && space.spaceId === exactEntityId(input.createdId))
    if (!target && writable.length === 1) target = writable[0]
  }
  if (!target) return { status: 'choose-target', writableIds }
  return { status: 'first-upload', writableIds, canFirstUpload: true, targetId: target.spaceId, targetType: target.spaceType }
}

function normalizedRow(row, spaceId, spaceType) {
  const originals = count(row.originals)
  const fields = ['ready', 'preparing', 'failed', 'unclassified']
  const values = fields.map(field => count(row[field]))
  const valid = originals !== null && !values.includes(null) && values.reduce((a, b) => a + b, 0) === originals
  const counts = Object.fromEntries(fields.map((field, i) => [field, valid ? values[i] : null]))
  return { spaceId, spaceType, group: row.group, canUpload: row.canUpload === true, originals, ...counts }
}

function contentStatus(state, enabled) {
  if (enabled === false) return 'disabled'
  if (enabled === true && state.spaces.some(row => row.ready > 0)) return 'ready'
  if (enabled !== true || state.spaces.some(row => row.ready === null)) return 'classification-unknown'
  if (state.spaces.some(row => row.unclassified > 0)) return 'unclassified'
  if (state.spaces.every(row => row.preparing === row.originals)) return 'preparing'
  if (state.spaces.every(row => row.failed === row.originals)) return 'failed'
  return 'mixed'
}

/**
 * 三个请求各带 { status, data, sessionKey, generation }。局部重试只递增失败组和汇总的代次。
 * 可选 identity 为当前登录快照 { sessionKey, currentUser }，只用于核对平台管理员例外。
 * 选择和新建提示也要携带当时的 targetSessionKey。retry 是建议复核的来源，不自动请求。
 */
export function deriveWorkspaceState(input) {
  const unknown = {
    status: 'unknown', complete: false, originals: null, spaces: [], retry: [],
    canViewOriginals: false, canRecall: false, partial: false, canFirstUpload: false,
    writableIds: [], targetId: null, targetType: null
  }
  const userId = exactEntityId(input.userId)
  if (!userId || !input.sessionKey) return unknown
  const sources = ['owned', 'joined', 'summary'].map(key => current(input, key))
  if (sources.some(source => source?.status === 'revoked')) return unknown
  const loading = sources.some(source => source?.status === 'loading')
  const [page, memberships, summary] = sources.map(source => source?.status === 'success' ? source.data : null)
  const owned = ownedSpaces(page, userId)
  const user = input.identity?.currentUser
  const platformAdmin = input.identity?.sessionKey === input.sessionKey &&
    exactEntityId(user?.id) === userId && user.userRole === 'admin'
  const joined = joinedSpaces(memberships, userId, owned, platformAdmin)
  const retry = []
  const incomplete = state => loading
    ? { ...state, status: 'loading' }
    : { ...state, retry: [...retry, 'summary'] }
  if (!owned) retry.push('owned')
  if (!joined) retry.push('joined')
  if (!Array.isArray(summary?.spaces)) return incomplete(unknown)

  const rows = new Map()
  for (const row of summary.spaces) {
    const id = exactEntityId(row?.spaceId)
    if (!id || rows.has(id) || !['owned', 'joined'].includes(row.group) || typeof row.canUpload !== 'boolean') {
      return incomplete(unknown)
    }
    rows.set(id, row)
  }
  // 只保留当前两边都确认的项。已撤回的空间即使仍在旧列表中也不显示。
  const spaces = []
  for (const [group, list] of [['owned', owned], ['joined', joined]]) {
    if (!list) continue
    for (const [id, space] of list) {
      const row = rows.get(id)
      if (row?.group !== group) {
        if (summary.complete === true && !retry.includes(group)) retry.push(group)
        continue
      }
      const item = normalizedRow(row, id, space.spaceType)
      // 三个请求不共享数据库快照。成员与汇总冲突时，双方均不能单独授予写能力。
      if (group === 'joined' && space.canUpload !== row.canUpload) {
        item.canUpload = false
        if (!retry.includes(group)) retry.push(group)
      }
      spaces.push(item)
    }
  }
  for (const [id, row] of rows) {
    const list = row.group === 'owned' ? owned : joined
    if (list && !list.has(id) && !retry.includes(row.group)) retry.push(row.group)
  }
  const state = { ...unknown, spaces, canViewOriginals: spaces.some(row => row.originals > 0) }
  const originals = spaces.reduce((sum, row) => sum + row.originals, 0)
  if (retry.length || summary.complete !== true || spaces.some(row => row.originals === null) ||
      !Number.isSafeInteger(originals)) return incomplete(state)
  state.complete = true
  state.originals = originals
  if (!spaces.length) return { ...state, status: 'no-spaces' }
  if (originals === 0) {
    if (spaces.some(row => row.ready === null)) return { ...state, status: 'classification-unknown', retry: ['summary'] }
    return { ...state, ...firstUpload(input, spaces) }
  }
  const status = contentStatus(state, summary.recallEnabled)
  const canRecall = status === 'ready'
  const partial = canRecall && spaces.some(row => row.ready === null || row.ready < row.originals)
  if (status === 'classification-unknown' || spaces.some(row => row.ready === null)) state.retry = ['summary']
  return { ...state, status, canRecall, partial }
}
