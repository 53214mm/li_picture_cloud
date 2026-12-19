import assert from 'node:assert/strict'
import { test } from 'node:test'
import { deriveWorkspaceState } from '../src/utils/workspaceSummary.js'

const me = '101'
const own = { id: '9007199254740993', userId: me, spaceType: 0, totalCount: '0' }
const team = { id: '12', userId: me, spaceType: 1 }
const invited = { id: '13', userId: '201', spaceType: 1 }
const member = (space, spaceRole = 'viewer') => ({ userId: me, spaceId: space.id, space, spaceRole })
const row = (space, canUpload, counts = {}) => ({
  spaceId: space.id, group: space.userId === me ? 'owned' : 'joined', canUpload,
  originals: 0, ready: 0, preparing: 0, failed: 0, unclassified: 0, ...counts
})
function inputs(records = [own], memberships = [], spaces = [row(own, true)]) {
  const sessionKey = Symbol('login')
  const success = data => ({ sessionKey, generation: 1, status: 'success', data })
  return {
    userId: me, sessionKey, generation: { owned: 1, joined: 1, summary: 1 },
    owned: success({ records, total: String(records.length), current: '1', size: '20' }),
    joined: success(memberships),
    summary: success({ complete: true, recallEnabled: true, spaces })
  }
}

test('两组与汇总对齐才判空，自建团队交集只算一份，不能拿配额或筛选结果代替原件', () => {
  const input = inputs([own, team], [member(team, 'admin'), member(invited)], [
    row(own, true), row(team, true), row(invited, false, { originals: 2, ready: 2 })
  ])
  const state = deriveWorkspaceState({ ...input, filter: 'owned' })
  assert.equal(state.status, 'ready')
  assert.equal(state.canRecall, true)
  assert.equal(state.canFirstUpload, false)
  assert.equal(state.originals, 2)
  assert.deepEqual(state.spaces.map(x => x.spaceId), [own.id, team.id, invited.id])
  input.owned.data.total = '3'
  const missing = deriveWorkspaceState(input)
  assert.equal(missing.status, 'unknown')
  assert.equal(missing.originals, null)
  assert.equal(missing.canFirstUpload, false)
  assert.equal(missing.canRecall, false)
})

test('完整无空间、只读空空间与可写空空间分开，自建和明确选择只用当前会话', () => {
  const none = deriveWorkspaceState(inputs([], [], []))
  assert.equal(none.status, 'no-spaces')
  assert.equal(none.canFirstUpload, false)
  const read = deriveWorkspaceState(inputs([], [member(invited)], [row(invited, false)]))
  assert.equal(read.status, 'read-only')
  assert.equal(read.canFirstUpload, false)
  const one = deriveWorkspaceState(inputs())
  assert.equal(one.status, 'first-upload')
  assert.equal(one.canFirstUpload, true)
  assert.equal(one.targetId, own.id)
  assert.equal(one.targetType, 0)
  const many = inputs([own, team], [member(team, 'admin'), member(invited, 'editor')],
    [row(own, true), row(team, true), row(invited, true)])
  many.targetSessionKey = many.sessionKey
  assert.equal(deriveWorkspaceState(many).status, 'choose-target')
  assert.deepEqual(deriveWorkspaceState(many).writableIds, [own.id, '12', '13'])
  assert.equal(deriveWorkspaceState({ ...many, createdId: '13' }).targetId, null)
  many.createdId = own.id
  assert.equal(deriveWorkspaceState(many).targetId, own.id)
  many.selectedId = 13
  const selected = deriveWorkspaceState(many)
  assert.equal(selected.targetId, '13')
  assert.equal(selected.targetType, 1)
  assert.equal(deriveWorkspaceState({ ...many, targetSessionKey: Symbol() }).canFirstUpload, false)
})

test('明确选择失权、移除、ID 非法后必须重选，即使刚创建的空间是唯一可写项', () => {
  const input = inputs([own], [member(invited)], [row(own, true), row(invited, false)])
  for (const selectedId of ['13', '999', 9007199254740992, '', '0']) {
    const state = deriveWorkspaceState({ ...input, targetSessionKey: input.sessionKey, selectedId, createdId: own.id })
    assert.equal(state.status, 'reselect')
    assert.equal(state.canFirstUpload, false)
    assert.equal(state.targetId, null)
  }
})

test('归属去重只允许两组交集，不能信重复、残缺、越权或截断的输入', () => {
  for (const mutate of [
    input => { input.owned.data.total = null },
    input => { input.owned.data.current = '2' },
    input => { input.owned.data.pages = '2' },
    input => { input.owned.data.size = 0 },
    input => { input.owned.data = { records: [own, own], current: '1', total: '2', size: '20' } },
    input => { input.owned.data.records = [{ ...own, userId: '2' }] },
    input => { input.owned.data.records = [{ ...own, id: 9007199254740992 }] },
    input => { input.owned.data.records = [{ ...own, spaceType: null }] },
    input => { input.joined.data = [{ ...member(invited), userId: '2' }] },
    input => { input.joined.data = [{ ...member(invited), spaceId: '2' }] },
    input => { input.summary.data.spaces[0].group = 'joined' },
    input => { input.summary.data.spaces[0].originals = -1 },
    input => { input.summary.data.spaces[0].originals = null },
    input => { input.summary.data.spaces[0].originals = 0.1 },
    input => { input.summary.data.spaces[0].originals = '1e3' },
    input => { input.summary.data.complete = false },
    input => { input.summary.data.spaces = [] },
    input => { input.summary.data.spaces = [row(own, true), row(own, true)] }
  ]) {
    const input = inputs()
    mutate(input)
    const state = deriveWorkspaceState(input)
    assert.equal(state.complete, false, String(mutate))
    assert.equal(state.originals, null)
    assert.equal(state.canFirstUpload, false)
    assert.equal(state.canRecall, false)
  }
})

test('会话、代次或授权已失效时不沿用空态、入口和旧图数量，独立重试保留另一成功组', () => {
  const input = inputs([own], [member(invited)], [row(own, true), row(invited, false)])
  for (const key of ['owned', 'joined', 'summary']) {
    for (const stale of [
      { sessionKey: Symbol('previous login') }, { generation: 0 }, { status: 'loading' },
      { status: 'error' }, { status: 'timeout' }, { status: 'revoked' }
    ]) {
      const result = deriveWorkspaceState({ ...input, [key]: { ...input[key], ...stale } })
      assert.equal(result.canFirstUpload, false)
      assert.equal(result.canRecall, false)
      assert.equal(result.originals, null)
      assert.equal(result.targetId, null)
      if (stale.status === 'revoked') assert.deepEqual(result.spaces, [])
    }
  }
  for (const change of [{ sessionKey: Symbol('same user') }, { sessionKey: null }, { userId: '202' }]) {
    const state = deriveWorkspaceState({ ...input, ...change })
    assert.deepEqual(state.spaces, [])
    assert.equal(state.canFirstUpload, false)
  }
  const failed = deriveWorkspaceState({ ...input, owned: { ...input.owned, status: 'error' } })
  assert.deepEqual(failed.retry, ['owned', 'summary'])
  assert.deepEqual(failed.spaces.map(space => space.spaceId), ['13'])
  const retry = { ...input, generation: { owned: 2, joined: 1, summary: 2 } }
  retry.owned = { ...input.owned, generation: 2 }
  assert.deepEqual(deriveWorkspaceState(retry).spaces, [])
  retry.summary = { ...input.summary, generation: 2 }
  assert.equal(deriveWorkspaceState(retry).targetId, own.id)
  // 上传后新汇总未到、旧空响应迟到。
  retry.generation.summary = 3
  assert.equal(deriveWorkspaceState(retry).canFirstUpload, false)
  retry.summary = { ...retry.summary, generation: 3, data: { ...input.summary.data, spaces: [row(own, true)] } }
  assert.deepEqual(deriveWorkspaceState(retry).spaces.map(s => s.spaceId), [own.id])
  assert.equal(deriveWorkspaceState(retry).canFirstUpload, false)
})

test('原件与整理可信度独立，分类缺失、矛盾或开关关闭不许推断可查', () => {
  const state = (counts, enabled = true) => {
    const i = inputs([own], [], [row(own, true, counts)])
    i.summary.data.recallEnabled = enabled
    return deriveWorkspaceState(i)
  }
  for (const counts of [
    { originals: 1, ready: null, preparing: null, failed: null, unclassified: null },
    { originals: 1, ready: 2 }, { originals: 2, ready: 1 }, { originals: 1, ready: 2, failed: -1 },
    { originals: 1, ready: true }, { originals: 1, preparing: 0.5, failed: 0.5 }
  ]) {
    const result = state(counts)
    assert.equal(result.status, 'classification-unknown')
    assert.equal(result.canRecall, false)
    assert.equal(result.canViewOriginals, true)
    assert.equal(result.originals, counts.originals)
    assert.equal(result.spaces[0].ready, null)
  }
  assert.equal(state({ originals: 1, unclassified: 1 }).status, 'unclassified')
  assert.equal(state({ originals: 1, preparing: 1 }).status, 'preparing')
  assert.equal(state({ originals: 1, failed: 1 }).status, 'failed')
  assert.equal(state({ originals: 2, preparing: 1, failed: 1 }).status, 'mixed')
  const partial = state({ originals: 4, ready: 2, preparing: 1, failed: 1 })
  assert.equal(partial.canRecall, true)
  assert.equal(partial.partial, true)
  assert.equal(state({ originals: 2, ready: 2 }).partial, false)
  const disabled = state({ originals: 1, ready: 1 }, false)
  assert.equal(disabled.status, 'disabled')
  assert.equal(disabled.canRecall, false)
  assert.equal(disabled.canViewOriginals, true)
  assert.equal(state({ originals: 0, ready: 1 }).canFirstUpload, false)
  assert.equal(state({ originals: '0', ready: '0' }).canFirstUpload, true)
})

test('缺行、撤权和部分计数未知只返回两边都确认的项，不把未知补为零', () => {
  const input = inputs([own], [member(invited)], [row(own, true), row(invited, false, { originals: null })])
  input.summary.data.complete = false
  const partial = deriveWorkspaceState(input)
  assert.equal(partial.complete, false)
  assert.equal(partial.originals, null)
  assert.equal(partial.canFirstUpload, false)
  assert.deepEqual(partial.spaces.map(s => s.originals), [0, null])
  assert.deepEqual(partial.retry, ['summary'])
  input.summary.data.spaces = [row(own, true), row(own, true)]
  assert.deepEqual(deriveWorkspaceState(input).spaces, [])
  input.summary.data.spaces = [row(invited, false)]
  assert.deepEqual(deriveWorkspaceState(input).spaces.map(s => s.spaceId), [invited.id])
})

test('汇总请求仅发起一次 GET，不附身份、筛选和空间参数', async () => {
  const { default: request } = await import('../src/api/request.js')
  const { getWorkspaceSummary } = await import('../src/api/workspace.js')
  const calls = []
  const controller = new globalThis.AbortController()
  const old = request.defaults.adapter
  request.defaults.adapter = async config => {
    calls.push(config)
    return { status: 200, data: { code: 0, data: { spaces: [], complete: true, recallEnabled: false } }, config }
  }
  try {
    assert.equal((await getWorkspaceSummary({ signal: controller.signal, userId: '2', spaceId: '4' })).complete, true)
    assert.equal(calls.length, 1)
    assert.equal(calls[0].method, 'get')
    assert.equal(calls[0].url, '/workspace/summary')
    assert.equal(calls[0].data, undefined)
    assert.equal(calls[0].params, undefined)
    assert.equal(calls[0].signal, controller.signal)
  } finally {
    request.defaults.adapter = old
  }
})

test('加载中不提示重试，旧会话迟到的权限错误不能越过当前会话', () => {
  const input = inputs()
  for (const key of ['owned', 'joined', 'summary']) {
    const loading = deriveWorkspaceState({ ...input, [key]: { ...input[key], status: 'loading' } })
    assert.equal(loading.status, 'loading')
    assert.equal(loading.canFirstUpload, false)
    assert.deepEqual(loading.retry, [])
  }
  input.summary.status = 'revoked'
  input.summary.sessionKey = Symbol('old')
  assert.deepEqual(deriveWorkspaceState(input).retry, ['summary'])
  input.summary.sessionKey = input.sessionKey
  assert.deepEqual(deriveWorkspaceState(input).retry, [])
})

test('两组的过期残留按实际空间类型过滤，重行、无效权限和缺页大小不能触发唯一目标', () => {
  const stale = inputs([own, team], [member(team, 'admin'), { ...member(invited), space: null },
    member({ ...invited, id: '16', spaceType: 0 }, 'admin')], [row(team, true), row(own, true)])
  assert.equal(deriveWorkspaceState(stale).status, 'choose-target')
  stale.joined.data.push(member(team, 'admin'))
  assert.equal(deriveWorkspaceState(stale).complete, false)
  const missing = inputs([own, team], [], [row(own, true), row(team, null)])
  assert.equal(deriveWorkspaceState(missing).canFirstUpload, false)
  const noPage = inputs([], [], [])
  noPage.owned.data.size = '0'
  assert.equal(deriveWorkspaceState(noPage).complete, false)
})

test('另一空间分类不明时只提示已经核准可查的部分，汇总未完成时不得推荐', () => {
  const input = inputs([own], [member(invited)], [
    row(own, true, { originals: 1, ready: 1 }),
    row(invited, false, { originals: 1, ready: null, failed: null, preparing: null, unclassified: null })
  ])
  const known = deriveWorkspaceState(input)
  assert.equal(known.canRecall, true)
  assert.equal(known.partial, true)
  assert.equal(known.spaces[1].ready, null)
  input.summary.data.complete = false
  assert.equal(deriveWorkspaceState(input).canRecall, false)
})

test('分类或开关未取到时保留已核过的非空原件，只建议重试汇总', () => {
  const input = inputs([own], [], [row(own, true, { originals: 1, ready: 1 })])
  for (const change of [{ recallEnabled: null }, { spaces: [row(own, true, { originals: 1, ready: null })] }]) {
    const state = deriveWorkspaceState({ ...input, summary: { ...input.summary, data: { ...input.summary.data, ...change } } })
    assert.equal(state.status, 'classification-unknown')
    assert.equal(state.originals, 1)
    assert.equal(state.canViewOriginals, true)
    assert.deepEqual(state.retry, ['summary'])
  }
})

function assertRoleRecheck(state) {
  assert.equal(state.complete, false)
  assert.equal(state.canFirstUpload, false)
  assert.equal(state.targetId, null)
  assert.deepEqual(state.writableIds, [])
  assert.deepEqual(state.retry, ['joined', 'summary'])
  assert.ok(!state.spaces.some(space => space.spaceId === invited.id && space.canUpload))
}

test('R1-01 普通成员已降级时，唯一目标和显式选择都不沿用旧汇总的可写标志', () => {
  const input = inputs([], [member(invited)], [row(invited, true)])
  for (const selectedId of [null, invited.id]) {
    assertRoleRecheck(deriveWorkspaceState({ ...input, selectedId, targetSessionKey: input.sessionKey }))
  }
})

test('R1-01 明确选择与成员权限冲突时不改投另一个刚建的可写空间', () => {
  const input = inputs([own], [member(invited)], [row(own, true), row(invited, true)])
  input.selectedId = invited.id
  input.targetSessionKey = input.sessionKey
  input.createdId = own.id
  assertRoleRecheck(deriveWorkspaceState(input))
  input.joined = { ...input.joined, generation: 2 }
  input.summary = { ...input.summary, generation: 2, data: { ...input.summary.data, spaces: [row(own, true), row(invited, false)] } }
  input.generation = { ...input.generation, joined: 2, summary: 2 }
  const confirmed = deriveWorkspaceState(input)
  assert.equal(confirmed.status, 'reselect')
  assert.equal(confirmed.targetId, null)
  assert.deepEqual(confirmed.writableIds, [own.id])
})

test('R1-01 汇总拒绝优先，编辑者和团队管理员不能凭角色自行开放首传', () => {
  for (const role of ['editor', 'admin']) {
    const input = inputs([], [member(invited, role)], [row(invited, false)])
    assertRoleRecheck(deriveWorkspaceState(input))
  }
})

test('R1-01 角色缺失、未知或成员重复冲突时不能选取旧目标', () => {
  for (const role of [undefined, null, '', 'owner', 'Admin', true]) {
    const input = inputs([], [{ ...member(invited), spaceRole: role }], [row(invited, true)])
    assertRoleRecheck(deriveWorkspaceState(input))
  }
  const conflict = inputs([], [member(invited), member(invited, 'admin')], [row(invited, true)])
  assertRoleRecheck(deriveWorkspaceState(conflict))
})

test('R1-01 仅当前登录者的平台管理员例外可解释 viewer 的可写汇总，仍服从服务拒绝', () => {
  const input = inputs([], [member(invited)], [row(invited, true)])
  const currentUser = { id: me, userRole: 'admin' }
  input.identity = { sessionKey: input.sessionKey, currentUser }
  assert.equal(deriveWorkspaceState(input).targetId, invited.id)
  for (const identity of [
    { sessionKey: Symbol('previous login'), currentUser },
    { sessionKey: input.sessionKey, currentUser: { ...currentUser, id: '202' } },
    { sessionKey: input.sessionKey, currentUser: { id: me, userRole: 'user' } },
    { sessionKey: input.sessionKey, isAdmin: true }
  ]) {
    assertRoleRecheck(deriveWorkspaceState({ ...input, identity }))
  }
  input.summary.data.spaces[0].canUpload = false
  assertRoleRecheck(deriveWorkspaceState(input))
})

test('R1-01 两组重新核准才恢复原选择，旧会话和旧代次的成功都无效', () => {
  const input = inputs([], [member(invited)], [row(invited, true)])
  input.selectedId = invited.id
  input.targetSessionKey = input.sessionKey
  assertRoleRecheck(deriveWorkspaceState(input))
  input.generation = { ...input.generation, joined: 2, summary: 2 }
  input.joined = { ...input.joined, generation: 2, data: [member(invited, 'editor')] }
  assert.equal(deriveWorkspaceState(input).canFirstUpload, false)
  input.summary = { ...input.summary, generation: 2, sessionKey: Symbol('logged out') }
  assert.equal(deriveWorkspaceState(input).canFirstUpload, false)
  input.summary.sessionKey = input.sessionKey
  const recovered = deriveWorkspaceState(input)
  assert.equal(recovered.targetId, invited.id)
  assert.equal(recovered.canFirstUpload, true)
  assert.deepEqual(recovered.retry, [])
})
