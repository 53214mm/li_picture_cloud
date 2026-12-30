import test from 'node:test'
import assert from 'node:assert/strict'
import { ref } from 'vue'
import { pickRecallApi, markKeepsChanged } from '../src/desktop/recall/api.js'
import { createRecallSearchController } from '../src/composables/useRecallSearch.js'

function setup() {
  const calls = []
  const session = { sessionKey: Symbol(), canUseLocal: true }
  const link = { identity: Symbol(), ready: true, readySession: session.sessionKey, paired: true,
    deviceId: '81', resultsEpoch: ref(0), request(type, payload) {
      const job = Promise.withResolvers()
      calls.push({ type, payload, ...job })
      return job.promise
    } }
  return { calls, link, session, choose: () => pickRecallApi(link, session) }
}

test('unverified, unpaired, revoking and wrong-session contexts cannot select desktop', () => {
  const { choose, link, session } = setup()
  assert.ok(choose())
  for (const change of [{ ready: false }, { paired: false }, { revoking: true }, { deviceId: null }, { readySession: Symbol() }])
    assert.equal(pickRecallApi({ ...link, ...change }, session), null)
  session.canUseLocal = false
  assert.equal(choose(), null)
  assert.equal(pickRecallApi(null, session), null)
})

test('one create, view change and paging use only that chosen channel', async t => {
  const { calls, choose } = setup()
  const controller = createRecallSearchController({ api: choose(), pageSize: 1 })
  t.after(controller.dispose)
  const start = controller.search('线索')
  assert.equal(calls[0].type, 'recallCreate')
  assert.deepEqual(calls[0].payload, { query: '线索' })
  calls[0].resolve({ view: 'one', searchId: 'k' })
  await t.waitFor(() => calls.length === 2)
  calls[1].resolve({ done: true, items: [] })
  await start
  const many = controller.switchView('many')
  calls[2].resolve({ done: true, items: [{ assetId: '1' }], nextCursor: 1, hasMore: true })
  await many
  const more = controller.loadMore()
  calls[3].resolve({ done: true, items: [{ assetId: '2' }], shownCount: 2 })
  await more
  assert.deepEqual(calls.slice(1).map(c => [c.type, c.payload]), ['one', 'many', 'many'].map((view, i) =>
    ['recallGet', { searchId: 'k', view, cursor: i === 2 ? 1 : 0 }]))
  assert.equal(controller.state.many.items.length, 2)
})

for (const code of ['NOT_READY', 'TIMEOUT', 'REQUEST_FAILED', 'SEARCH_FAILED']) {
  test(code + ' does not replay create/get and maps the message for the page', async () => {
    const { calls, choose } = setup()
    const api = choose()
    for (const send of [() => api.create('测试'), () => api.get('s', 'one')]) {
      const response = send()
      const data = code === 'SEARCH_FAILED' ? { message: '查询服务暂不可用' } : null
      calls.at(-1).reject({ code, data })
      await assert.rejects(response, error => error.code === code &&
        (data ? error.message === data.message : !!error.message && error.message !== code))
    }
    assert.deepEqual(calls.map(c => c.type), ['recallCreate', 'recallGet'])
  })
}

for (const [name, change] of [
  ['same-user login', ({ session, link }) => { link.readySession = session.sessionKey = Symbol() }],
  ['revocation', ({ link }) => { link.paired = false }],
  ['binding', ({ link }) => { link.identity = Symbol() }],
  ['removed folder', ({ link }) => { link.resultsEpoch.value++ }]
]) {
  test('in-flight success and errors discarded on ' + name, async () => {
    const ctx = setup()
    const api = ctx.choose()
    const created = api.create('测试')
    const read = api.get('s', 'one')
    change(ctx)
    ctx.calls[0].resolve({ searchId: 's' })
    ctx.calls[1].reject({ code: 'SEARCH_FAILED', data: { message: '旧提示' } })
    await Promise.all([created, read, api.get('s', 'many')].map(p => assert.rejects(p, { code: 'ACCOUNT_CHANGED' })))
    assert.equal(ctx.calls.length, 2)
  })
}

test('only a get started before the collection revision change loses its kept array', async () => {
  const { calls, choose, link } = setup()
  const api = choose()
  const raw = Object.freeze({ items: [{ assetId: '1' }], kept: [{ assetId: '2' }], done: true })
  const old = api.get('s', 'one')
  markKeepsChanged(link)
  const fresh = api.get('s', 'many')
  calls[1].resolve(raw)
  calls[0].resolve(raw)
  assert.equal(await fresh, raw)
  assert.deepEqual(await old, { items: raw.items, done: true })
})
