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
