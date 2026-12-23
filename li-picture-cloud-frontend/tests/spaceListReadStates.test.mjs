import test from 'node:test'
import assert from 'node:assert/strict'
import { reactive } from 'vue'
import {
  alerts, assertNoWrites, assertSameNode, button, byClass, byId, calls, card, click, deferred,
  descendants, flush, mount, openCard, page, row, summary, text, writeNames
} from './fixtures/spaceList.mjs'

const managePath = 'views/SpaceManageView.vue'
const myPath = 'views/MySpaceView.vue'
test('我的空间只显示已注册、解析一致且可用的入口，原入口始终保留', async t => {
  const access = reactive({ sessionKey: Symbol(), canManageDevices: false, canUseLocal: false })
  const extra = ['devices', 'folders'].map(key => ({
    name: 'desktop-' + key, path: '/desktop/' + key, component: { render: () => null }
  }))
  const options = { useDesktopSession: () => access }
  const { root } = await mount(t, myPath, options, undefined, extra)
  const links = async (node, ...expected) => {
    await flush()
    const actions = descendants(byClass(node, 'space-actions')).filter(n => n.tag === 'a')
    assert.deepEqual(actions.map(n => n.props.href), ['/recall', '/space/create', ...expected])
  }
  await links(root)
  access.canManageDevices = true
  await links(root, '/desktop/devices')
  access.canUseLocal = true
  await links(root, '/desktop/devices', '/desktop/folders')
  const wrong = await mount(t, myPath, options, undefined, [{ ...extra[0], path: '/elsewhere' }])
  await links(wrong.root)
  access.canUseLocal = false
  await links(root, '/desktop/devices')
  access.canManageDevices = false
  await links(root)
})

const manageEmpty = '还没有空间，可以创建一个。'
const privateEmpty = '你还没有私有空间，可以创建一个用于个人图片管理。'
const ownedTeamEmpty = '你还没有创建团队空间。'
const joinedEmpty = '你还没有加入其他团队。'
const privateSpace = { id: '9223372036854775806', userId: '42', spaceName: '保留的私有空间 🌿', spaceType: 0, spaceLevel: 0, totalCount: 7, maxCount: 100, totalSize: 2048, maxSize: 104857600 }
const ownedTeam = { ...privateSpace, id: '9223372036854775805', spaceName: '保留的自建团队', spaceType: 1 }
const joinedTeam = { ...privateSpace, id: '9223372036854775804', userId: '9', spaceName: '保留的加入团队', spaceType: 1 }
const membership = { userId: '42', spaceId: joinedTeam.id, space: joinedTeam, spaceRole: 'viewer' }

function assertNoOwnedEmpty(root) {
  assert.ok(!text(root).includes(privateEmpty))
  assert.ok(!text(root).includes(ownedTeamEmpty))
}

test('R14/R16 space management shows delayed reads before genuine empty, scoped to the current user', async t => {
  const pending = deferred()
  const fixture = await mount(t, managePath, { listSpaceVOByPage: () => pending.promise })
  assert.match(text(fixture.root), /正在加载空间…/)
  assert.ok(!text(fixture.root).includes(manageEmpty))
  assert.equal(byClass(fixture.root, 'space-list'), undefined)
  assert.equal(button(fixture.root, '重新加载空间').props.disabled, true)
  pending.resolve({ records: [], total: 0 })
  await flush()
  assert.ok(text(fixture.root).includes(manageEmpty))
  assert.doesNotMatch(text(fixture.root), /正在加载/)
  assert.deepEqual(alerts(fixture.root), [])
  assert.deepEqual(calls(fixture, 'listSpaceVOByPage').map(call => call.args), [[{ current: 1, pageSize: 12, userId: '42' }]])
  assertNoWrites(fixture)
})

for (const failure of [new Error('空间服务暂时不可用'), null]) {
  test(`R14/R16 space management failure is not empty and explicit retry recovers (${failure ? 'server' : 'fallback'})`, async t => {
    const fixture = await mount(t, managePath, { listSpaceVOByPage: async () => { throw failure } })
    await flush()
    assert.deepEqual(alerts(fixture.root), [failure?.message || '加载空间失败，请重新加载。'])
    assert.ok(!text(fixture.root).includes(manageEmpty))
    const retry = button(fixture.root, '重新加载空间')
    const pending = deferred()
    fixture.handlers.listSpaceVOByPage = () => pending.promise
    await click(retry)
    // Even two event deliveries in the same render interval cannot duplicate a retry.
    retry.props.onClick()
    assert.equal(calls(fixture, 'listSpaceVOByPage').length, 2)
    assertSameNode(button(fixture.root, '重新加载空间'), retry)
    assert.equal(retry.props.disabled, true)
    assert.deepEqual(alerts(fixture.root), [])
    assert.ok(!text(fixture.root).includes(manageEmpty))
    pending.resolve({ records: [privateSpace], total: 1 })
    await flush()
    assert.match(text(fixture.root), /保留的私有空间 🌿/)
    const link = descendants(card(fixture.root, privateSpace.spaceName)).find(node => node.tag === 'a')
    assert.equal(link.props.href, `/space/${privateSpace.id}`)
    assert.equal(calls(fixture, 'listSpaceVOByPage').length, 2, 'No background retry or polling')
    assertNoWrites(fixture)
  })
}

for (const outcome of ['success', 'failure']) {
  test(`R14/R16 space management ${outcome} refresh keeps cards, edit controls and draft inputs mounted`, async t => {
    const snapshot = globalThis.structuredClone(privateSpace)
    const fixture = await mount(t, managePath, { listSpaceVOByPage: async () => ({ records: [privateSpace], total: 1 }) })
    await flush()
    const originalCard = card(fixture.root, privateSpace.spaceName)
    const edit = button(originalCard, '编辑'), remove = button(originalCard, '删除')
    const link = descendants(originalCard).find(node => node.tag === 'a' && text(node) === '查看图片')
    await click(edit)
    const input = descendants(fixture.root).find(node => node.tag === 'input')
    input.value = '尚未保存的名称'
    input.dispatch('input')
    await flush()
    const pending = deferred()
    fixture.handlers.listSpaceVOByPage = () => pending.promise
    await click(button(fixture.root, '重新加载空间'))
    const verifyNodes = () => {
      assertSameNode(card(fixture.root, privateSpace.spaceName), originalCard)
      assertSameNode(button(originalCard, '编辑'), edit)
      assertSameNode(button(originalCard, '删除'), remove)
      assertSameNode(descendants(originalCard).find(node => node.tag === 'a' && text(node) === '查看图片'), link)
      assertSameNode(descendants(fixture.root).find(node => node.tag === 'input'), input)
      assert.equal(input.value, '尚未保存的名称')
      assert.ok(!text(fixture.root).includes(manageEmpty))
    }
    verifyNodes()
    if (outcome === 'success') pending.resolve({ records: [{ ...privateSpace, totalCount: 8 }], total: 1 })
    else pending.reject(new Error('刷新读取失败'))
    await flush()
    verifyNodes()
    assert.deepEqual(alerts(fixture.root), outcome === 'failure' ? ['刷新读取失败'] : [])
    assert.deepEqual(privateSpace, snapshot)
    assertNoWrites(fixture)
  })
}

test('R14/R16 failed pagination preserves the displayed page and retries the intended page without relabeling old records', async t => {
  const fixture = await mount(t, managePath, { listSpaceVOByPage: async () => ({ records: [privateSpace], total: 13 }) })
  await flush()
  const original = card(fixture.root, privateSpace.spaceName)
  const pending = deferred()
  fixture.handlers.listSpaceVOByPage = () => pending.promise
  await click(button(fixture.root, '下一页'))
  assert.match(text(fixture.root), /第 2 页尚未加载，当前显示第 1 页/)
  assert.match(text(byClass(fixture.root, 'pagination')), /第 1 \/ 2 页/)
  assert.equal(button(fixture.root, '下一页').props.disabled, true)
  assertSameNode(card(fixture.root, privateSpace.spaceName), original)
  pending.reject(new Error('下一页读取失败'))
  await flush()
  assert.match(text(fixture.root), /第 2 页尚未加载，当前显示第 1 页/)
  assertSameNode(card(fixture.root, privateSpace.spaceName), original)
  fixture.handlers.listSpaceVOByPage = async () => ({ records: [ownedTeam], total: 13 })
  await click(button(fixture.root, '重新加载空间'))
  assert.match(text(byClass(fixture.root, 'pagination')), /第 2 \/ 2 页/)
  assert.ok(!text(fixture.root).includes(privateSpace.spaceName))
  assert.match(text(fixture.root), /保留的自建团队/)
  assert.deepEqual(calls(fixture, 'listSpaceVOByPage').map(call => call.args[0]), [
    { current: 1, pageSize: 12, userId: '42' },
    { current: 2, pageSize: 12, userId: '42' },
    { current: 2, pageSize: 12, userId: '42' }
  ])
  assertNoWrites(fixture)
})

test('R14/R16 my spaces resolves owned and joined reads independently, showing empty only after each success', async t => {
  const owned = deferred(), joined = deferred()
  const fixture = await mount(t, myPath, { listSpaceVOByPage: () => owned.promise, listMyTeamSpaces: () => joined.promise })
  assert.match(text(fixture.root), /正在加载已创建的空间….*正在加载加入的团队…/)
  assertNoOwnedEmpty(fixture.root)
  assert.ok(!text(fixture.root).includes(joinedEmpty))
  owned.resolve(page())
  await flush()
  assert.ok(text(fixture.root).includes(privateEmpty))
  assert.ok(text(fixture.root).includes(ownedTeamEmpty))
  assert.ok(!text(fixture.root).includes(joinedEmpty))
  assert.match(text(byId(fixture.root, 'joined-spaces')), /正在加载加入的团队…/)
  joined.resolve([])
  await flush()
  assert.ok(text(fixture.root).includes(joinedEmpty))
  assert.doesNotMatch(text(fixture.root), /正在加载/)
  assert.deepEqual(calls(fixture, 'listSpaceVOByPage').map(call => call.args), [[{ current: 1, pageSize: 20, userId: '42' }]])
  assert.deepEqual(calls(fixture, 'listMyTeamSpaces').map(call => call.args), [[]])
  assertNoWrites(fixture)
})

test('R14/R16 failed owned reads never claim empty while successfully joined teams remain usable', async t => {
  const fixture = await mount(t, myPath, {
    listSpaceVOByPage: async () => { throw new Error('已创建空间读取失败') },
    listMyTeamSpaces: async () => [membership]
  })
  await flush()
  assert.deepEqual(alerts(fixture.root), ['已创建空间读取失败'])
  assertNoOwnedEmpty(fixture.root)
  assert.ok(!text(fixture.root).includes(joinedEmpty))
  await openCard(fixture, card(fixture.root, joinedTeam.spaceName))
  assert.equal(fixture.router.currentRoute.value.path, `/space/${joinedTeam.id}`)
  assert.equal(calls(fixture, 'listSpaceVOByPage').length, 1)
  assert.equal(calls(fixture, 'listMyTeamSpaces').length, 1)
  assertNoWrites(fixture)
})

for (const target of ['owned', 'joined']) {
  test(`R14/R16 ${target} retry remains scoped, independent and read-only when both lists failed`, async t => {
    const fixture = await mount(t, myPath, {
      listSpaceVOByPage: () => { throw null },
      listMyTeamSpaces: () => { throw null }
    })
    await flush()
    assert.deepEqual(alerts(fixture.root), ['加载自己创建的空间失败', '加载加入的团队失败'])
    assertNoOwnedEmpty(fixture.root)
    assert.ok(!text(fixture.root).includes(joinedEmpty))
    const api = target === 'owned' ? 'listSpaceVOByPage' : 'listMyTeamSpaces'
    const otherApi = target === 'owned' ? 'listMyTeamSpaces' : 'listSpaceVOByPage'
    const label = target === 'owned' ? '重新加载已创建空间' : '重新加载加入的团队'
    const pending = deferred()
    fixture.handlers[api] = () => pending.promise
    const retry = button(fixture.root, label)
    const action = click(retry)
    retry.props.onClick()
    await flush()
    assert.equal(calls(fixture, api).length, 2)
    assert.equal(calls(fixture, otherApi).length, 1)
    assertSameNode(button(fixture.root, label), retry)
    assert.equal(retry.props.disabled, true)
    assert.deepEqual(alerts(fixture.root), [target === 'owned' ? '加载加入的团队失败' : '加载自己创建的空间失败'])
    pending.resolve(target === 'owned' ? page(ownedTeam) : [membership])
    await action
    assert.ok(card(fixture.root, target === 'owned' ? ownedTeam.spaceName : joinedTeam.spaceName))
    assert.equal(calls(fixture, otherApi).length, 1)
    assertNoWrites(fixture)
  })
}

for (const outcome of ['success', 'failure']) {
  test(`R14/R16 my spaces ${outcome} refresh preserves all cards, scoped retry controls and the real AI draft`, async t => {
    const ownedRecords = [privateSpace, ownedTeam]
    const memberships = [membership]
    const snapshot = globalThis.structuredClone({ ownedRecords, memberships })
    const fixture = await mount(t, myPath, {
      listSpaceVOByPage: async () => page(...ownedRecords),
      getWorkspaceSummary: async () => summary(...[privateSpace, ownedTeam, joinedTeam].map((space, index) =>
        row(space, index === 2 ? 'joined' : 'owned', index !== 2, { originals: 7, ready: 7 }))),
      listMyTeamSpaces: async () => memberships
    })
    await flush()
    const originals = [privateSpace, ownedTeam, joinedTeam].map(space => card(fixture.root, space.spaceName))
    assert.match(text(originals[0]), /7 项素材/)
    assert.doesNotMatch(text(originals[0]), /张图片/)
    const clear = button(fixture.root, '清空对话')
    const input = descendants(fixture.root).find(node => node.tag === 'input' && node.props.placeholder === '输入消息…')
    assert.ok(input, 'The actual AiAgentPanel must be rendered')
    input.value = '未发送的草稿，不要丢失'
    input.dispatch('input')
    await flush()
    const owned = deferred(), joined = deferred()
    fixture.handlers.listSpaceVOByPage = () => owned.promise
    fixture.handlers.listMyTeamSpaces = () => joined.promise
    const actions = [click(button(fixture.root, '重新加载已创建空间')), click(button(fixture.root, '重新加载加入的团队'))]
    await flush()
    const verifyNodes = () => {
      for (const [index, space] of [privateSpace, ownedTeam, joinedTeam].entries()) assertSameNode(card(fixture.root, space.spaceName), originals[index])
      assertSameNode(button(fixture.root, '清空对话'), clear)
      assertSameNode(descendants(fixture.root).find(node => node.tag === 'input' && node.props.placeholder === '输入消息…'), input)
      assert.equal(input.value, '未发送的草稿，不要丢失')
      assertNoOwnedEmpty(fixture.root)
      assert.ok(!text(fixture.root).includes(joinedEmpty))
    }
    verifyNodes()
    if (outcome === 'success') {
      owned.resolve(page(...ownedRecords.map(space => ({ ...space, totalCount: 8 }))))
      joined.resolve([{ ...membership, space: { ...joinedTeam, totalCount: 8 } }])
    } else {
      owned.reject(new Error('已创建空间刷新失败'))
      joined.reject(new Error('加入团队刷新失败'))
    }
    await Promise.all(actions)
    verifyNodes()
    assert.deepEqual(alerts(fixture.root), outcome === 'success' ? [] : ['已创建空间刷新失败', '加入团队刷新失败'])
    assert.deepEqual({ ownedRecords, memberships }, snapshot, 'Do not rewrite returned content or membership roles')
    await openCard(fixture, originals[0])
    assert.equal(fixture.router.currentRoute.value.path, `/space/${privateSpace.id}`)
    assertNoWrites(fixture)
  })
}

for (const path of [managePath, myPath]) {
  for (const lateOutcome of ['success', 'failure']) {
    test(`R14/R16 ${path} ignores late ${lateOutcome} reads after a user change and never queries unscoped`, async t => {
      const oldOwned = deferred(), oldJoined = deferred(), newOwned = deferred(), newJoined = deferred()
      const fixture = await mount(t, path, { listSpaceVOByPage: () => oldOwned.promise, listMyTeamSpaces: () => oldJoined.promise })
      fixture.handlers.listSpaceVOByPage = () => newOwned.promise
      fixture.handlers.listMyTeamSpaces = () => newJoined.promise
      fixture.store.currentUser = { id: '99' }
      await flush()
      assert.equal(calls(fixture, 'listSpaceVOByPage').length, 2)
      if (lateOutcome === 'success') {
        oldOwned.resolve({ records: [privateSpace], total: 1 })
        oldJoined.resolve([membership])
      } else {
        oldOwned.reject(new Error('旧账号失败不应显示'))
        // SpaceManage does not request memberships.
        if (path === myPath) oldJoined.reject(new Error('旧团队失败不应显示'))
      }
      await flush()
      assert.doesNotMatch(text(fixture.root), /保留的私有空间|保留的加入团队|旧账号失败|旧团队失败/)
      assert.match(text(fixture.root), /正在加载/)
      assert.deepEqual(alerts(fixture.root), [])
      newOwned.resolve({ records: [{ ...privateSpace, userId: '99', spaceName: '新账号空间' }], total: 1 })
      newJoined.resolve([])
      await flush()
      assert.match(text(fixture.root), /新账号空间/)
      fixture.store.currentUser = null
      fixture.store.isLoggedIn = false
      await flush()
      assert.doesNotMatch(text(fixture.root), /新账号空间|保留的私有空间/)
      assert.match(text(fixture.root), /请先登录/)
      assert.deepEqual(calls(fixture, 'listSpaceVOByPage').map(call => call.args[0].userId), ['42', '99'])
      assert.equal(calls(fixture, 'listMyTeamSpaces').length, path === myPath ? 2 : 0)
      assertNoWrites(fixture)
    })
  }

  test(`R14/R16 ${path} performs no unscoped read before login and no automatic reads after unmount`, async t => {
    const fixture = await mount(t, path, {}, reactive({ currentUser: null, isLoggedIn: false, isAdmin: false }))
    await flush()
    assert.match(text(fixture.root), /请先登录/)
    assert.equal(calls(fixture, 'listSpaceVOByPage').length, 0)
    assert.equal(calls(fixture, 'listMyTeamSpaces').length, 0)
    const pending = deferred()
    fixture.handlers.listSpaceVOByPage = () => pending.promise
    fixture.store.currentUser = { id: '42' }
    fixture.store.isLoggedIn = true
    await flush()
    fixture.unmount()
    pending.resolve({ records: [privateSpace], total: 1 })
    await flush()
    assert.equal(fixture.root.children.length, 0)
    assert.equal(calls(fixture, 'listSpaceVOByPage').length, 1)
    assertNoWrites(fixture)
  })
}

for (const path of [managePath, myPath]) {
  test(`R14/R16 ${path} clears already-rendered account data before the next account read`, async t => {
    const fixture = await mount(t, path, {
      listSpaceVOByPage: async () => ({ records: [privateSpace, ownedTeam], total: 2 }),
      listMyTeamSpaces: async () => [membership]
    })
    await flush()
    assert.match(text(fixture.root), /保留的私有空间/)
    let input
    if (path === myPath) {
      input = descendants(fixture.root).find(node => node.props.placeholder === '输入消息…')
    } else {
      await click(button(card(fixture.root, privateSpace.spaceName), '编辑'))
      input = descendants(fixture.root).find(node => node.tag === 'input')
    }
    input.value = '旧账号未保存的输入'
    input.dispatch('input')
    const owned = deferred(), joined = deferred()
    fixture.handlers.listSpaceVOByPage = () => owned.promise
    fixture.handlers.listMyTeamSpaces = () => joined.promise
    fixture.store.currentUser = { id: '99' }
    await flush()
    assert.doesNotMatch(text(fixture.root), /保留的私有空间|保留的自建团队|保留的加入团队/)
    assert.ok(!descendants(fixture.root).includes(input), 'Inputs for the previous account must not remain mounted')
    assertNoOwnedEmpty(fixture.root)
    owned.resolve({ records: [{ ...privateSpace, userId: '99', spaceName: '新账号自己的空间' }], total: 1 })
    joined.resolve([])
    await flush()
    assert.match(text(fixture.root), /新账号自己的空间/)
    if (path === myPath) {
      const newInput = descendants(fixture.root).find(node => node.props.placeholder === '输入消息…')
      assert.equal(newInput.value, '')
      assert.equal(newInput === input, false)
    } else {
      assert.equal(byClass(fixture.root, 'modal-overlay'), undefined)
    }
    assert.deepEqual(calls(fixture, 'listSpaceVOByPage').map(call => call.args[0].userId), ['42', '99'])
    assertNoWrites(fixture)
  })

  test(`R14/R16 ${path} does not turn a failed refresh of a previously empty result into an empty claim`, async t => {
    const fixture = await mount(t, path)
    await flush()
    const label = path === myPath ? '重新加载已创建空间' : '重新加载空间'
    const empty = path === myPath ? privateEmpty : manageEmpty
    assert.ok(text(fixture.root).includes(empty))
    const pending = deferred()
    fixture.handlers.listSpaceVOByPage = () => pending.promise
    const action = click(button(fixture.root, label))
    await flush()
    assert.ok(!text(fixture.root).includes(empty))
    pending.reject(new Error('无法确认当前空间列表'))
    await action
    await flush()
    assert.ok(!text(fixture.root).includes(empty))
    assert.deepEqual(alerts(fixture.root), ['无法确认当前空间列表'])
    fixture.handlers.listSpaceVOByPage = async () => page()
    await click(button(fixture.root, label))
    assert.ok(text(fixture.root).includes(empty))
    assert.deepEqual(alerts(fixture.root), [])
    assertNoWrites(fixture)
  })

  test(`R14/R16 ${path} refuses an empty user ID rather than issuing an unscoped read`, async t => {
    const fixture = await mount(t, path, {}, reactive({ currentUser: { id: '' }, isLoggedIn: true, isAdmin: false }))
    await flush()
    assert.match(text(fixture.root), /请先登录/)
    assert.equal(calls(fixture, 'listSpaceVOByPage').length, 0)
    assert.equal(calls(fixture, 'listMyTeamSpaces').length, 0)
    assertNoWrites(fixture)
  })
}

for (const actionName of ['editSpace', 'updateSpace', 'deleteSpace']) {
  for (const outcome of ['success', 'failure']) {
    test(`R14 space management ignores stale ${actionName} ${outcome} UI followups after an account change`, async t => {
      const pending = deferred()
      const store = reactive({ currentUser: { id: '42' }, isLoggedIn: true, isAdmin: actionName === 'updateSpace' })
      const fixture = await mount(t, managePath, {
        listSpaceVOByPage: async () => ({ records: [privateSpace], total: 1 }),
        [actionName]: () => pending.promise
      }, store)
      await flush()
      let action
      if (actionName === 'deleteSpace') {
        action = click(button(card(fixture.root, privateSpace.spaceName), '删除'))
      } else {
        await click(button(card(fixture.root, privateSpace.spaceName), '编辑'))
        action = click(button(fixture.root, '保存'))
      }
      await flush()
      assert.equal(calls(fixture, actionName).length, 1)
      const newSpace = { ...privateSpace, id: '9223372036854775803', userId: '99', spaceName: '新账号空间' }
      fixture.handlers.listSpaceVOByPage = async () => ({ records: [newSpace], total: 1 })
      store.currentUser = { id: '99' }
      await flush()
      await click(button(card(fixture.root, newSpace.spaceName), '编辑'))
      const modal = byClass(fixture.root, 'modal-overlay')
      const input = descendants(modal).find(node => node.tag === 'input')
      input.value = '新账号尚未保存的编辑'
      input.dispatch('input')
      if (outcome === 'success') pending.resolve({})
      else pending.reject(new Error('旧账号写入失败不得显示'))
      await action
      await flush()
      assertSameNode(byClass(fixture.root, 'modal-overlay'), modal)
      assertSameNode(descendants(modal).find(node => node.tag === 'input'), input)
      assert.equal(input.value, '新账号尚未保存的编辑')
      assert.doesNotMatch(text(fixture.root), /旧账号写入失败不得显示/)
      assert.equal(calls(fixture, 'alert').length, 0)
      assert.deepEqual(calls(fixture, 'listSpaceVOByPage').map(call => call.args[0].userId), ['42', '99'], 'An old-account write cannot cause a new-account reload')
      assert.deepEqual(fixture.calls.filter(call => writeNames.has(call.name)).map(call => call.name), [actionName], 'Only the explicit original mutation may run')
      assert.equal(calls(fixture, actionName)[0].args[0]?.id || calls(fixture, actionName)[0].args[0], privateSpace.id)
    })
  }
}

test('AI 助手只展示可用的对话入口', async t => {
  const fixture = await mount(t, myPath, {
    listSpaceVOByPage: async () => ({ records: [privateSpace] }),
    listMyTeamSpaces: async () => []
  })
  await flush()
  assert.ok(descendants(fixture.root).some(node => node.props.placeholder === '输入消息…'))
  const buttons = descendants(fixture.root).filter(node => node.tag === 'button').map(text).join(' ')
  assert.doesNotMatch(buttons, /生成图片|查询结果|以图生图/)
})

const rangeCalls = f => ['listSpaceVOByPage', 'listMyTeamSpaces', 'getWorkspaceSummary'].map(name => calls(f, name).length)
const viewState = f => byClass(f.root, 'my-space-page').props['data-state']
const blankTeam = { ...joinedTeam, totalCount: 0, totalSize: 0 }
const readOnly = { ...membership, space: blankTeam }

test('P2-D D01/D03 三路相互独立，未就绪零请求，汇总迟到期间不判空或首传', async t => {
  const store = reactive({ authReady: false, isLoggedIn: true, currentUser: { id: '42' } })
  const last = deferred()
  const f = await mount(t, myPath, {
    listMyTeamSpaces: async () => [readOnly],
    getWorkspaceSummary: () => last.promise
  }, store)
  await flush()
  assert.deepEqual(rangeCalls(f), [0, 0, 0])
  assert.match(text(f.root), /正在确认登录状态/)
  f.session.sessionKey = null
  store.authReady = true
  await flush()
  assert.deepEqual(rangeCalls(f), [0, 0, 0])
  f.session.sessionKey = Symbol()
  await flush()
  assert.deepEqual(rangeCalls(f), [1, 1, 1])
  assert.ok(card(f.root, joinedTeam.spaceName))
  assert.equal(viewState(f), 'loading')
  assert.doesNotMatch(text(f.root), /从第一个空间开始|上传图片|上传 PDF/)
  last.resolve(summary(row(joinedTeam, 'joined', false)))
  await flush()
  assert.equal(viewState(f), 'read-only')
  assert.deepEqual(rangeCalls(f), [1, 1, 1])
  assertNoWrites(f)
})

for (const outcome of ['success', '403']) {
  test(`P2-D D05 同 ID 新登录隔离旧 ${outcome}、旧助手和旧汇总`, async t => {
    const old = deferred()
    const f = await mount(t, myPath, {
      listSpaceVOByPage: async () => page(privateSpace),
      getWorkspaceSummary: () => old.promise
    })
    await flush()
    assert.deepEqual(rangeCalls(f), [1, 1, 1])
    const oldInput = byClass(f.root, 'ai-card')
    assert.ok(oldInput)
    const next = { ...privateSpace, spaceName: '当前账号私有空间' }
    f.handlers.listSpaceVOByPage = async () => page(next)
    f.handlers.getWorkspaceSummary = async () => summary(row(next, 'owned', true, { originals: 7, ready: 7 }))
    f.store.currentUser = { id: '42' }
    f.session.sessionKey = Symbol()
    await flush()
    assert.equal(calls(f, 'getWorkspaceSummary')[0].args[0].signal.aborted, true)
    assert.deepEqual(rangeCalls(f), [2, 2, 2])
    if (outcome === '403') old.reject({ status: 403 })
    else old.resolve(summary())
    await flush()
    assert.equal(viewState(f), 'ready')
    assert.ok(card(f.root, next.spaceName))
    assert.ok(!descendants(f.root).includes(oldInput))
    assert.doesNotMatch(text(f.root), /保留的私有空间/)
    assertNoWrites(f)
  })
}

test('P2-D D05 汇总失败只补一次汇总，完整撤回后重试失败也不能复活卡片和助手', async t => {
  const f = await mount(t, myPath, {
    listSpaceVOByPage: async () => page(privateSpace),
    getWorkspaceSummary: async () => { throw new Error('汇总未完成') }
  })
  await flush()
  assert.deepEqual(rangeCalls(f), [1, 1, 1])
  assert.ok(card(f.root, privateSpace.spaceName))
  const pending = deferred()
  f.handlers.getWorkspaceSummary = () => pending.promise
  const retry = button(f.root, '重新核对汇总')
  const action = click(retry)
  retry.props.onClick()
  await flush()
  assert.deepEqual(rangeCalls(f), [1, 1, 2])
  pending.resolve(summary())
  await action
  assert.equal(viewState(f), 'unknown')
  f.handlers.getWorkspaceSummary = async () => { throw new Error('超时') }
  await click(button(f.root, '重新加载已创建空间'))
  assert.deepEqual(rangeCalls(f), [2, 1, 3])
  assert.doesNotMatch(text(f.root), /保留的私有空间|清空对话|上传图片/)
  f.handlers.getWorkspaceSummary = async () => summary(row(privateSpace, 'owned', true, { originals: 7, ready: 7 }))
  await click(button(f.root, '重新核对汇总'))
  assert.ok(card(f.root, privateSpace.spaceName))
  f.handlers.listSpaceVOByPage = async () => { throw { status: 403 } }
  await click(button(f.root, '重新加载已创建空间'))
  assert.doesNotMatch(text(f.root), /保留的私有空间|清空对话/)
  assertNoWrites(f)
})

test('P2-D D06 缺页、跨号、重复、空成员、矛盾计量和坏计数不产生首传', async t => {
  const p = { ...privateSpace, totalCount: 0, totalSize: 0 }
  for (const [owned, joined, data] of [
    [{ records: [p] }, [], summary(row(p))],
    [{ ...page(p), total: 2 }, [], summary(row(p))],
    [page(p, p), [], summary(row(p))],
    [page(p), [{ ...readOnly, userId: '99' }], summary(row(p))],
    [page({ ...p, userId: '99' }), [], summary(row(p))],
    [page(privateSpace), [], summary(row(privateSpace))],
    [page(p), [], summary(row(p, 'owned', true, { originals: null }))],
    [page(p), [], summary(row(p, 'owned', true, { originals: -1 }))]
  ]) {
    const f = await mount(t, myPath, { listSpaceVOByPage: async () => owned,
      listMyTeamSpaces: async () => joined, getWorkspaceSummary: async () => data })
    await flush()
    assert.equal(viewState(f), 'unknown')
    assert.doesNotMatch(text(f.root), /从第一个空间开始|上传图片|上传 PDF/)
    if (owned.records[0].userId === '99') assert.doesNotMatch(text(f.root), /保留的私有空间/)
    if (joined.length) assert.doesNotMatch(text(f.root), /保留的加入团队/)
    assertNoWrites(f)
    f.unmount()
  }
  const f = await mount(t, myPath, { listMyTeamSpaces: async () => [{ ...membership, space: null }],
    getWorkspaceSummary: async () => summary() })
  await flush()
  assert.equal(viewState(f), 'no-spaces')
})

function linksIn(node) {
  return descendants(node).filter(n => n.tag === 'a').map(n => n.props.href)
}
function cardsIn(node) {
  return descendants(node).filter(n => n.props.class?.split(' ').includes('space-card'))
}
test('P2-D D06 自建分页自相矛盾时不声称已齐或用管理替代创建', async t => {
  const f = await mount(t, myPath, {
    listSpaceVOByPage: async () => ({ ...page(privateSpace, ownedTeam), pages: 2 }),
    getWorkspaceSummary: async () => summary(...[privateSpace, ownedTeam].map(s =>
      row(s, 'owned', true, { originals: 7, ready: 7 })))
  })
  await flush()
  assert.equal(viewState(f), 'unknown')
  assert.deepEqual(linksIn(byClass(f.root, 'space-actions')), ['/recall', '/space/create'])
  assert.equal(cardsIn(f.root).length, 2)
  f.handlers.listSpaceVOByPage = async () => ({ ...page(privateSpace, ownedTeam), pages: 1 })
  await click(button(f.root, '重新加载已创建空间'))
  assert.deepEqual(linksIn(byClass(f.root, 'space-actions')), ['/recall', '/spaces'])
  assert.deepEqual(rangeCalls(f), [2, 1, 2])
  assertNoWrites(f)
})

test('P2-D D06/D08 三张真实卡片、长名称与精确分区链接，归属筛选不重读', async t => {
  const p = { ...privateSpace, totalCount: 2, totalSize: 22, spaceName: '私有空间'.repeat(15) }
  const team = { ...ownedTeam, maxSize: null, totalSize: null }
  const data = summary(row(p, 'owned', true, { originals: 1, ready: 1 }),
    row(team, 'owned', true, { originals: 7, preparing: 7 }),
    row(joinedTeam, 'joined', false, { originals: 7, failed: 7 }))
  const f = await mount(t, myPath, {
    listSpaceVOByPage: async () => page(team, p),
    listMyTeamSpaces: async () => [{ ...membership, space: team, spaceId: team.id, spaceRole: 'admin' }, membership],
    getWorkspaceSummary: async () => data
  })
  await flush()
  const cards = cardsIn(f.root)
  assert.equal(cards.length, 3)
  const rows = [p, team, joinedTeam]
  for (const [i, s] of rows.entries()) {
    const base = '/space/' + s.id
    assert.deepEqual(linksIn(cards[i]), [base, base + '?tab=pictures', base + '?tab=documents'])
    assert.ok(text(cards[i]).includes(s.spaceName))
    assert.equal(descendants(cards[i]).filter(n => n.tag === 'button').length, 0)
    assert.equal(descendants(cards[i]).filter(n => n.tag === 'a').every(a => linksIn(a).length === 1), true)
  }
  assert.match(text(cards[0]), /私有.*创建者.*1 项素材.*22 B.*核对/)
  assert.doesNotMatch(text(cards[0]), /2 项素材/)
  assert.match(text(cards[1]), /我创建的.*管理员.*用量待确认/)
  assert.doesNotMatch(text(cards[1]), /0 B/)
  assert.match(text(cards[2]), /我加入的.*查看者/)
  assert.ok(linksIn(f.root).includes('/spaces'))
  assert.equal(viewState(f), 'ready')
  assert.match(text(f.root), /仅.*已整理/)
  const guide = byClass(f.root, 'workspace-guide')
  const assistant = byClass(f.root, 'ai-card')
  for (const [i, name] of ['私有', '我创建的', '我加入的', '全部'].entries()) {
    await click(button(f.root, name))
    assert.equal(button(f.root, name).props['aria-pressed'], true)
    assert.equal(cardsIn(f.root).length, i === 3 ? 3 : 1)
    if (i !== 3) assert.ok(card(f.root, rows[i].spaceName))
    assertSameNode(byClass(f.root, 'workspace-guide'), guide)
    assertSameNode(byClass(f.root, 'ai-card'), assistant)
    assert.deepEqual(rangeCalls(f), [1, 1, 1])
  }
  assertNoWrites(f)
})

test('P2-D D02/D08 新人看本人用户 ID，不用部分数据推断全空，空筛选可还原', async t => {
  const f = await mount(t, myPath, { getWorkspaceSummary: async () => summary() })
  await flush()
  assert.match(text(f.root), /从第一个空间开始/)
  assert.match(text(f.root), /用户 ID.*42/)
  assert.ok(linksIn(f.root).includes('/space/create'))
  assert.doesNotMatch(text(f.root), /上传图片|上传 PDF|你还没有私有空间|你还没有加入其他团队/)
  f.handlers.listSpaceVOByPage = async () => page(privateSpace, ownedTeam)
  f.handlers.getWorkspaceSummary = async () => summary(...[privateSpace, ownedTeam].map(s =>
    row(s, 'owned', true, { originals: 7, ready: 7 })))
  await click(button(f.root, '重新加载已创建空间'))
  await click(button(f.root, '我加入的'))
  assert.equal(cardsIn(f.root).length, 0)
  await click(button(f.root, '查看全部'))
  assert.equal(cardsIn(f.root).length, 2)
  assert.deepEqual(rangeCalls(f), [2, 1, 2])
})

test('P2-D D07 各个整理状态只给真实入口，分类坏账不造已就绪、示例或操作', async t => {
  for (const [status, counts, description] of [
    ['preparing', { preparing: 7 }, /正在整理 7/],
    ['failed', { failed: 7 }, /7 .*整理失败/],
    ['mixed', { failed: 5, preparing: 2 }, /5 .*整理失败.*2 .*正在整理/],
    ['unclassified', { unclassified: 7 }, /暂无法确定/],
    ['classification-unknown', { ready: 2 }, /整理状态待核实/],
    ['disabled', { ready: 7 }, /未启用/],
    ['ready', { ready: 7 }, /还记得哪些细节/]
  ]) {
    const f = await mount(t, myPath, {
      listSpaceVOByPage: async () => page(privateSpace),
      getWorkspaceSummary: async () => ({
        ...summary(row(privateSpace, 'owned', true, { originals: 7, ...counts })), recallEnabled: status !== 'disabled'
      })
    })
    await flush()
    assert.equal(viewState(f), status)
    const guide = byClass(f.root, 'workspace-guide')
    assert.ok(guide)
    assert.match(text(guide), description)
    if (status !== 'ready') assert.ok(linksIn(guide).includes('/space/' + privateSpace.id))
    assert.ok(linksIn(f.root).includes('/recall'))
    assert.ok(!byClass(f.root, 'space-tabs'))
    if (status !== 'ready') assert.doesNotMatch(text(f.root), /试一试|上传图片|重试整理/)
    assert.deepEqual(rangeCalls(f), [1, 1, 1])
    assertNoWrites(f)
    f.unmount()
  }
})

test('P2-D D13 标题清空仅在主动操作时生效，同号重登关闭旧助手连接', async t => {
  const finished = deferred()
  let closed = 0
  const stream = { close() { closed++ }, addEventListener() {} }
  const f = await mount(t, myPath, {
    listSpaceVOByPage: async () => page(privateSpace),
    fetch: () => finished.promise, stream: () => stream
  })
  await flush()
  const draft = byClass(f.root, 'chat-input')
  draft.value = '合成的未发送草稿'
  draft.dispatch('input')
  assertNoWrites(f)
  const clear = button(f.root, '清空对话')
  const action = click(clear)
  clear.props.onClick()
  await flush()
  assert.equal(calls(f, 'fetch').length, 1)
  const [url, config] = calls(f, 'fetch')[0].args
  assert.match(url, /^\/api\/ai\/chat\/clear\?chatId=/)
  assert.equal(config.method, 'POST')
  finished.resolve({})
  await action
  assert.equal(draft.value, '合成的未发送草稿')
  await click(byClass(f.root, 'send-btn'))
  assert.equal(calls(f, 'EventSource').length, 1)
  f.store.currentUser = { id: '42' }
  await flush()
  assert.equal(closed, 1)
  const before = f.storage.getItem('ai_msgs_42')
  stream.onmessage({ data: '旧会话回包' })
  assert.equal(f.storage.getItem('ai_msgs_42'), before)
  assert.doesNotMatch(text(f.root), /旧会话回包/)
})

const sendPrompt = async root => {
  const draft = byClass(root, 'chat-input')
  draft.value = '仅本地桩'
  draft.dispatch('input')
  await flush()
  await click(byClass(root, 'send-btn'))
}
function chatStream() {
  return {
    closed: 0, close() { this.closed++ },
    addEventListener(name, handler) { this[name] = handler },
    stale() { this.onmessage({ data: '不应写回' }); this.onerror(); this.done() }
  }
}
for (const outcome of ['success', 'failure']) {
  test(`P2-D D13 主动清空用旧 ID 一次，等待期的新对话与旧 ${outcome} 隔离`, async t => {
    const pending = deferred()
    const streams = [chatStream(), chatStream()]
    let i = 0
    const f = await mount(t, myPath, {
      listSpaceVOByPage: async () => page(privateSpace),
      fetch: () => pending.promise, stream: () => streams[i++]
    })
    await flush()
    await sendPrompt(f.root)
    const oldId = calls(f, 'EventSource')[0].args[0].split('chatId=')[1]
    const clear = button(f.root, '清空对话')
    const action = click(clear)
    await flush()
    assert.equal(streams[0].closed, 1)
    assert.equal(byClass(f.root, 'clear-btn'), undefined)
    assert.equal(calls(f, 'fetch')[0].args[0], '/api/ai/chat/clear?chatId=' + oldId)
    streams[0].stale()
    await sendPrompt(f.root)
    streams[1].onmessage({ data: '新回答' })
    streams[1].done()
    if (outcome === 'failure') pending.reject(new Error('网络失败'))
    else pending.resolve({})
    await action
    const latest = f.storage.getItem('ai_cid_42')
    assert.notEqual(latest, oldId)
    assert.match(f.storage.getItem('ai_msgs_42'), /新回答/)
    assert.doesNotMatch(f.storage.getItem('ai_msgs_42'), /不应写回/)
    assert.equal(calls(f, 'fetch').length, 1)
  })
}
for (const end of ['same', 'different', 'revoked']) {
  test(`P2-D D13 清空未返回时 ${end} 关闭活动流，不补清空或写回`, async t => {
    const pending = deferred(), stream = chatStream()
    const f = await mount(t, myPath, { listSpaceVOByPage: async () => page(privateSpace), fetch: () => pending.promise, stream: () => stream })
    await flush()
    const action = click(button(f.root, '清空对话'))
    await sendPrompt(f.root)
    if (end === 'revoked') {
      f.handlers.listSpaceVOByPage = async () => { throw { status: 403 } }
      await click(button(f.root, '重新加载已创建空间'))
    } else f.store.currentUser = { id: end === 'same' ? '42' : '99' }
    await flush()
    assert.equal(stream.closed, 1)
    const history = () => ['ai_cid_42', 'ai_msgs_42', 'ai_cid_99', 'ai_msgs_99'].map(f.storage.getItem)
    const before = history()
    stream.stale()
    if (end === 'different') pending.reject(new Error('旧请求失败'))
    else pending.resolve({})
    await action
    assert.deepEqual(history(), before)
    assert.equal(calls(f, 'fetch').length, 1)
  })
}

test('P2-D D05 本会话分组重读替换慢汇总，旧 403 不能复活失败或撤掉新卡片', async t => {
  const pending = deferred()
  const f = await mount(t, myPath, {
    listSpaceVOByPage: async () => page(privateSpace),
    getWorkspaceSummary: () => pending.promise
  })
  await flush()
  assert.equal(viewState(f), 'loading')
  f.handlers.getWorkspaceSummary = async () => summary(row(privateSpace, 'owned', true, { originals: 7, ready: 7 }))
  await click(button(f.root, '重新加载加入的团队'))
  assert.deepEqual(rangeCalls(f), [1, 2, 2])
  assert.equal(calls(f, 'getWorkspaceSummary')[0].args[0].signal.aborted, true)
  pending.reject({ status: 403 })
  await flush()
  assert.equal(viewState(f), 'ready')
  assert.ok(card(f.root, privateSpace.spaceName))
  assert.deepEqual(alerts(f.root), [])
})

test('P2-D D13 同号替换的一刻旧流即失效，新对话两项本地键也不被覆盖', async t => {
  const old = chatStream(), current = chatStream()
  const f = await mount(t, myPath, { listSpaceVOByPage: async () => page(privateSpace), stream: () => old })
  await flush()
  await sendPrompt(f.root)
  const snapshot = () => ['ai_cid_42', 'ai_msgs_42'].map(f.storage.getItem)
  const before = snapshot()
  f.store.currentUser = { id: '42' }
  old.onmessage({ data: '旧流同步迟到' })
  assert.deepEqual(snapshot(), before)
  await flush()
  f.handlers.stream = () => current
  await sendPrompt(f.root)
  current.onmessage({ data: '当前会话新内容' })
  current.done()
  await flush()
  const latest = snapshot()
  old.stale()
  await flush()
  assert.deepEqual(snapshot(), latest)
  assert.match(latest[1], /当前会话新内容/)
  assert.doesNotMatch(latest[1], /旧流同步迟到/)
})
