import test from 'node:test'
import assert from 'node:assert/strict'
import { connectHost, timeoutFor } from '../src/desktop/host.js'

function setup() {
  const sent = []
  let receive
  const webview = {
    addEventListener(name, callback) { assert.equal(name, 'message'); receive = callback },
    removeEventListener() { receive = null },
    postMessage(value) { sent.push(value) }
  }
  const scope = { chrome: { webview } }
  scope.top = scope
  const host = connectHost(scope)
  return { host, sent, scope, send(data) { receive({ data: JSON.stringify(data) }) } }
}

test('only the top level WebView is a bridge, ordinary pages do not probe it', async () => {
  const { scope, sent } = setup()
  for (const target of [undefined, {}, { ...scope, top: {} }, { chrome: { webview: {} } }]) {
    const host = connectHost(target)
    assert.equal(host.available, false)
    await assert.rejects(host.request('hello'), { code: 'UNAVAILABLE' })
  }
  assert.deepEqual(sent, [])
})

test('tray handshake and input focus work before hello and end on dispose', async t => {
  const { host, send, sent } = setup()
  const { createDesktopLink } = await import('../src/desktop/link.js')
  const { ref } = await import('vue')
  const router = { currentRoute: ref({ name: 'gallery' }), isReady: async () => {}, push: async route => { router.currentRoute.value = route } }
  const previous = globalThis.document
  const input = { value: '保持', focus: t.mock.fn() }
  globalThis.document = { querySelector: selector => selector === '#recall-query' ? input : null }
  t.after(() => { globalThis.document = previous })
  const link = createDesktopLink({ host, router, user: {}, session: { sessionKey: Symbol() }, resultsEpoch: ref(0) })
  t.after(() => link.dispose())
  assert.deepEqual(sent.map(x => x.type), ['hello', 'recallSubscribe'])
  const challenge = 'a'.repeat(32)
  send({ type: 'recallChallenge', payload: { challenge } })
  assert.deepEqual(sent.at(-1), { type: 'recallReady', payload: { challenge } })
  send({ type: 'focusRecall' })
  await t.waitFor(() => input.focus.mock.callCount() > 0)
  assert.equal(router.currentRoute.value.name, 'recall')
  assert.equal(input.value, '保持')
  assert.equal(link.ready, false)
  link.dispose()
  assert.deepEqual(sent.at(-1), { type: 'recallUnsubscribe', payload: { challenge } })
  assert.equal(sent.length, 4)
})

test('request ids distinguish concurrent operations, JSON pushes and structured failures', async () => {
  const { host, sent, send } = setup()
  const notices = []
  const stop = host.subscribe((type, payload) => notices.push([type, payload]))
  const first = host.request('hello')
  const second = host.request('status')
  const [{ id: a }, { id: b }] = sent
  assert.ok(a && b && a !== b)
  assert.deepEqual(sent[0], { id: a, type: 'hello', payload: {} })
  send({ type: 'identityChanged', payload: null })
  stop()
  send({ type: 'paired', payload: {} })
  send({ id: b, ok: true, data: { ready: 3 }, error: null })
  send({ id: a, ok: false, data: { rev: 2 }, error: 'KEEP_CHANGED' })
  assert.deepEqual(await second, { ready: 3 })
  await assert.rejects(first, { code: 'KEEP_CHANGED', data: { rev: 2 } })
  assert.deepEqual(notices, [['identityChanged', null]])
})

test('timeout and invalid replies do not replay a write or reach another caller', async () => {
  const { host, sent, send } = setup()
  await assert.rejects(host.request('pause', {}, 1), { code: 'TIMEOUT' })
  const next = host.request('resume')
  send({ id: sent[0].id, ok: true, data: {} })
  send({ id: sent[1].id, ok: 'yes', data: {} })
  await assert.rejects(next, { code: 'INVALID_RESPONSE' })
  assert.deepEqual(sent.map(v => v.type), ['pause', 'resume'])
})

test('close rejects outstanding folder picker, posting errors never leak their content', async () => {
  const { scope, host } = setup()
  const picker = host.request('pickFolder')
  scope.chrome.webview.postMessage = () => { throw Error('private') }
  await assert.rejects(host.request('status'), { code: 'REQUEST_FAILED', message: 'REQUEST_FAILED' })
  host.close()
  await assert.rejects(picker, { code: 'UNAVAILABLE' })
  await assert.rejects(host.request('hello'), { code: 'UNAVAILABLE' })
})

test('host deadlines leave the native chooser unbounded', () => {
  for (const [types, seconds] of [['hello', 5], ['pickFolder', 0], ['removeSource', 70],
    ['recallCreate recallGet keepPut keepPatch keepDelete', 25], ['pair enableSource pause resume', 35],
    ['listFailures status retryFailed recheck', 10]]) {
    for (const type of types.split(' ')) assert.equal(timeoutFor(type), seconds * 1000)
  }
})

for (const end of ['sessionChanged', 'navigation', 'dispose', 'release']) {
  test('tray waits behind other modals and cancels stale focus after ' + end, async t => {
    const { createDesktopLink } = await import('../src/desktop/link.js')
    const { ref } = await import('vue')
    const { host, send } = setup()
    const router = { currentRoute: ref({ name: 'gallery' }), isReady: async () => {},
      push: t.mock.fn(async route => { router.currentRoute.value = route }) }
    let mutator
    let busy = true
    const dialog = { hasAttribute: () => false }
    const saved = { document: globalThis.document, MutationObserver: globalThis.MutationObserver }
    globalThis.MutationObserver = class {
      constructor(callback) { mutator = callback }
      observe() {}
      disconnect() {}
    }
    const input = { focus: t.mock.fn() }
    globalThis.document = { querySelector: key => key === '#recall-query' ? input : busy ? dialog : null }
    const link = createDesktopLink({ host, router, user: {}, session: { sessionKey: Symbol() }, resultsEpoch: ref(0) })
    t.after(() => { link.dispose(); Object.assign(globalThis, saved) })
    send({ type: 'focusRecall' })
    send({ type: 'focusRecall' })
    await t.waitFor(() => !!mutator)
    assert.equal(router.push.mock.callCount(), 0)
    if (end === 'sessionChanged') send({ type: end })
    if (end === 'navigation') router.currentRoute.value = { name: 'spaces' }
    if (end === 'dispose') link.dispose()
    busy = false
    mutator()
    await new Promise(resolve => globalThis.setImmediate(resolve))
    const count = end === 'release' ? 1 : 0
    assert.equal(router.push.mock.callCount(), count)
    assert.equal(input.focus.mock.callCount(), count)
  })
}
