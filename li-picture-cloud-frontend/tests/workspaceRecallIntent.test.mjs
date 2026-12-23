import test from 'node:test'
import assert from 'node:assert/strict'
import { alerts, assertNoWrites, byClass, click, deferred, descendants, flush, mount, page, row, summary } from './fixtures/spaceList.mjs'

const space = { id: '9223372036854775806', userId: '42', spaceType: 0, spaceName: '示例', totalCount: 1 }
const helper = () => import('../src/utils/workspaceRecallIntent.js')
async function start(t) {
  const f = await mount(t, 'views/MySpaceView.vue', {
    listSpaceVOByPage: async () => page(space),
    getWorkspaceSummary: async () => summary(row(space, 'owned', true, { originals: 1, ready: 1 }))
  }, undefined, [{ path: '/recall', name: 'recall', component: { render() { return null } } }])
  await flush()
  const form = descendants(f.root).find(n => n.tag === 'form' && n.props['aria-label'] === '绫页找回')
  assert.ok(form, '可找回时首页应提供具名表单')
  const input = descendants(form).find(n => n.tag === 'input')
  assert.equal(String(input.props.maxlength), '200')
  const pushes = []
  const push = f.router.push.bind(f.router)
  f.router.push = to => { pushes.push(to); return push(to) }
  const type = value => { input.value = value; input.dispatch('input') }
  const submit = () => form.props.onSubmit({ preventDefault() {} })
  const { consumeWorkspaceRecall } = await helper()
  const consume = () => consumeWorkspaceRecall(f.router, f.session.sessionKey, f.store.currentUser)
  return { ...f, input, type, pushes, submit, consume }
}

test('P2-D D12 示例只填入并聚焦，纯空白与超长输入不进入导航', async t => {
  const f = await start(t)
  for (const example of descendants(byClass(f.root, 'examples')).filter(n => n.tag === 'button')) {
    assert.equal(example.props.type, 'button')
    await click(example)
    assert.ok(f.input.value.trim())
    assert.equal(f.input.focused, true)
  }
  for (const invalid of ['  \n ', '字'.repeat(201)]) {
    f.type(invalid)
    await f.submit()
  }
  assert.equal(f.pushes.length, 0)
  assertNoWrites(f)
  await click(descendants(f.root).find(n => n.props.href === '/recall'))
  assert.equal(f.consume(), null)
})

test('P2-D D12 一次明确提交只由当前路由消费一次，历史和地址不含原文或身份', async t => {
  const f = await start(t)
  const results = []
  f.router.afterEach(() => results.push(f.consume(), f.consume()))
  f.type('  本地合成条件  ')
  const first = f.submit()
  await f.submit()
  await first
  assert.equal(f.pushes.length, 1)
  const [to] = f.pushes
  assert.deepEqual(Object.keys(to).sort(), ['name', 'state'])
  assert.equal(to.name, 'recall')
  assert.deepEqual(Object.keys(to.state), ['workspaceRecall'])
  assert.match(to.state.workspaceRecall, /^[0-9a-f-]{32,36}$/i)
  assert.equal(f.router.currentRoute.value.fullPath, '/recall')
  assert.doesNotMatch(JSON.stringify(f.router.options.history.state), /本地合成|userId|currentUser|sessionKey|spaceId/)
  assert.deepEqual(results, ['本地合成条件', null])
  await f.router.push('/space/my')
  await f.router.push(to)
  assert.deepEqual(results.slice(2), [null, null, null, null])
  assertNoWrites(f)
})

for (const reason of ['cancel', 'redirect', 'same-user', 'logout', 'role', 'replace', 'session', 'exception']) {
  test(`P2-D D12 ${reason} 不消费，旧状态即使回放也无效`, async t => {
    const f = await start(t)
    const blocked = deferred()
    const entered = deferred()
    const old = { sessionKey: f.session.sessionKey, user: f.store.currentUser }
    const { consumeWorkspaceRecall } = await helper()
    const results = []
    f.router.afterEach(() => results.push(f.consume()))
    const release = f.router.beforeEach(to => {
      if (to.name === 'recall') { entered.resolve(); return blocked.promise }
    })
    f.type('只用于本地测试')
    const active = f.submit()
    await entered.promise
    assert.equal(f.consume(), null)
    if (reason === 'same-user') f.store.currentUser = { id: '42' }
    if (reason === 'session') f.session.sessionKey = Symbol()
    if (reason === 'logout') f.store.currentUser = null
    if (reason === 'role') f.store.currentUser.userRole = 'admin'
    if (reason === 'replace') await f.router.replace('/other')
    release()
    if (reason === 'exception') {
      f.router.onError(() => {})
      blocked.reject(new Error('模拟守卫异常'))
    } else blocked.resolve(reason === 'cancel' ? false : reason === 'redirect' ? '/elsewhere' : true)
    await active
    await flush()
    if (reason === 'cancel' || reason === 'exception') {
      assert.match(alerts(f.root).join(), /重试/)
      assert.equal(f.input.value, '只用于本地测试')
    }
    await f.router.push('/other')
    await f.router.push(f.pushes[0])
    assert.equal(consumeWorkspaceRecall(f.router, old.sessionKey, old.user), null)
    assert.ok(results.every(result => result === null))
    assertNoWrites(f)
  })
}

test('P2-D D12 标识不匹配、同号不同对象和旧导航 finally 均不影响新的明确提交', async () => {
  const { navigateWorkspaceRecall, consumeWorkspaceRecall, cancelWorkspaceRecall } = await helper()
  const history = { state: {} }
  const user = { id: '42' }
  const first = { currentUser: user, sessionKey: Symbol() }
  const next = { currentUser: { id: '42' }, sessionKey: Symbol() }
  const old = deferred(), active = deferred()
  let task = old
  const router = {
    options: { history }, currentRoute: { value: { name: 'recall', fullPath: '/recall' } },
    push(to) { history.state = to.state; return task.promise }
  }
  const previous = navigateWorkspaceRecall(router, first, '第一次')
  const stale = history.state
  cancelWorkspaceRecall(first)
  task = active
  const last = navigateWorkspaceRecall(router, next, '第二次')
  const latest = history.state
  assert.notEqual(stale.workspaceRecall, latest.workspaceRecall)
  old.resolve(false)
  await previous
  history.state = stale
  assert.equal(consumeWorkspaceRecall(router, next.sessionKey, next.currentUser), null)
  history.state = latest
  assert.equal(consumeWorkspaceRecall(router, next.sessionKey, next.currentUser), '第二次')
  active.resolve()
  await last
  for (const [key, person] of [[next.sessionKey, user], [first.sessionKey, next.currentUser]]) {
    const pending = navigateWorkspaceRecall(router, next, '身份校验')
    assert.equal(consumeWorkspaceRecall(router, key, person), null)
    assert.equal(consumeWorkspaceRecall(router, next.sessionKey, next.currentUser), null)
    await pending
  }
})
