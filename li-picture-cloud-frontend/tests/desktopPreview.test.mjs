import test from 'node:test'
import assert from 'node:assert/strict'
import { reactive, shallowReactive } from 'vue'
import { createPreviewQueue } from '../src/desktop/preview.js'

const { AbortController, AbortSignal, Blob, Response, URL, setImmediate } = globalThis
const item = { kind: 'IMAGE', origin: 'DEVICE', deviceId: '81', assetId: '9012345678901234567', sourceStatus: 'UNAVAILABLE' }
const settle = () => new Promise(resolve => setImmediate(resolve))
const ok = () => new Response(new Blob(['sample'], { type: 'image/jpeg' }))
function setup(t) {
  const session = reactive({ sessionKey: Symbol(), canUseLocal: true })
  const user = reactive({ currentUser: { id: '29' } })
  const link = shallowReactive({ ready: true, paired: true, readySession: session.sessionKey,
    status: { root: 'sample' }, identity: Symbol(), deviceId: '81', previewEpoch: 0 })
  const calls = [], created = [], revoked = []
  t.mock.method(globalThis, 'fetch', (url, options) => {
    const pending = Promise.withResolvers()
    calls.push({ url, options, ...pending })
    return pending.promise
  })
  t.mock.method(URL, 'createObjectURL', () => {
    const url = 'blob:sample-' + created.length
    created.push(url)
    return url
  })
  t.mock.method(URL, 'revokeObjectURL', url => revoked.push(url))
  const request = createPreviewQueue({ link, user, session })
  function begin(record = item, extra = {}) {
    const controller = new AbortController()
    const promise = request(record, { userId: '29', signal: controller.signal, ...extra })
    return { promise, abort: () => controller.abort() }
  }
  return { user, session, link, calls, created, revoked, begin }
}

test('exact thumbnail and original URLs, anonymous GET only, release once on abort', async t => {
  const { begin, calls, created, revoked } = setup(t)
  const thumb = begin()
  const full = begin(item, { original: true })
  assert.deepEqual(calls.map(x => x.url), ['thumb', 'original'].map(path =>
    'https://device.lipicturecloud.local/' + path + '/' + item.assetId))
  for (const { options, resolve } of calls) {
    assert.equal(options.mode, 'cors')
    assert.equal(options.credentials, 'omit')
    assert.equal(options.cache, 'no-store')
    assert.equal(options.redirect, 'error')
    assert.ok(options.signal instanceof AbortSignal)
    assert.equal(options.method || 'GET', 'GET')
    assert.equal(options.body, undefined)
    assert.equal(options.headers, undefined)
    resolve(ok())
  }
  assert.deepEqual(await Promise.all([thumb.promise, full.promise]), created)
  assert.equal(created.length, 2)
  thumb.abort()
  thumb.abort()
  full.abort()
  assert.deepEqual(revoked, created)
})

test('40 pictures eventually complete with at most six simultaneous reads', { timeout: 10000 }, async t => {
  const { calls, begin, created, revoked } = setup(t)
  const queue = Array.from({ length: 40 }, (_, i) => begin({ ...item, assetId: i + 1 }))
  for (let i = 0; i < queue.length; ++i) {
    const expected = Math.min(queue.length, i + 6)
    await t.waitFor(() => calls.length >= expected, { timeout: 2000, interval: 1 })
    assert.equal(calls.length, expected)
    assert.ok(calls[i].url.endsWith('/thumb/' + (i + 1)))
    calls[i].resolve(ok())
    await queue[i].promise
  }
  assert.deepEqual(await Promise.all(queue.map(r => r.promise)), created)
  assert.equal(created.length, 40)
  queue.forEach(r => r.abort())
  assert.deepEqual(revoked, created)
})

test('bad inputs, other computers, unverified sessions and unbound devices never fetch', async t => {
  const { begin, calls, link, session } = setup(t)
  const records = [{ origin: 'CLOUD' }, { kind: 'DOCUMENT' }, { deviceId: 82 }, { deviceId: undefined },
    { assetId: '0' }, { assetId: '1?other' }, { assetId: '9223372036854775808' }, { assetId: 2 ** 54 }]
  for (const patch of records) assert.equal(await begin({ ...item, ...patch }).promise, '')
  assert.equal(await begin(item, { userId: '30' }).promise, '')
  assert.equal(await begin(item, { signal: AbortSignal.abort() }).promise, '')
  session.canUseLocal = false
  assert.equal(await begin().promise, '')
  session.canUseLocal = true
  link.paired = false
  assert.equal(await begin().promise, '')
  link.paired = true
  link.status = null
  assert.equal(await begin().promise, '')
  assert.equal(calls.length, 0)
})

for (const [name, invalidate] of [
  ['relogin', x => { x.session.sessionKey = Symbol() }],
  ['account', x => { x.user.currentUser.id = '30' }],
  ['revocation', x => { x.link.paired = false }],
  ['binding', x => { x.link.identity = Symbol() }],
  ['source', x => { x.link.previewEpoch++ }]
]) {
  test('drop queued, in-flight and delivered URLs on ' + name, async t => {
    const ctx = setup(t)
    const { begin, calls, created, revoked } = ctx
    const shown = begin()
    calls[0].resolve(ok())
    assert.ok(await shown.promise)
    const pending = Array.from({ length: 10 }, () => begin())
    await t.waitFor(() => calls.length >= 7, { timeout: 2000 })
    assert.equal(calls.length, 7)
    invalidate(ctx)
    assert.deepEqual(revoked, created)
    for (const call of calls.slice(1)) {
      assert.equal(call.options.signal.aborted, true)
      call.resolve(ok())
    }
    assert.deepEqual(await Promise.all(pending.map(x => x.promise)), Array(10).fill(''))
    assert.equal(calls.length, 7)
    assert.deepEqual(created, revoked)
  })
}

test('cancelled queue slots count until fetch settles and cancelled waiters never start', async t => {
  const { begin, calls } = setup(t)
  const tasks = Array.from({ length: 8 }, () => begin())
  tasks[6].abort()
  tasks[0].abort()
  await settle()
  assert.equal(calls.length, 6)
  calls[0].resolve(ok())
  await t.waitFor(() => calls.length >= 7, { timeout: 2000 })
  assert.equal(calls.length, 7)
  calls.slice(1).forEach(call => call.resolve(ok()))
  assert.equal(await tasks[6].promise, '')
  assert.equal(await tasks[0].promise, '')
  assert.ok(await tasks[7].promise)
  tasks.forEach(task => task.abort())
})

test('404 and network failures release slots and a future preview can recover', async t => {
  const { begin, calls, created, revoked } = setup(t)
  const a = begin()
  calls[0].resolve(new Response(null, { status: 404 }))
  assert.equal(await a.promise, '')
  const b = begin()
  calls[1].reject(new Error('offline'))
  assert.equal(await b.promise, '')
  const c = begin()
  calls[2].resolve(ok())
  assert.ok(await c.promise)
  c.abort()
  assert.equal(created.length, 1)
  assert.deepEqual(revoked, created)
})

test('a response being converted to a blob cannot deliver after abort', async t => {
  const { begin, calls, created, revoked } = setup(t)
  const pending = Promise.withResolvers()
  const task = begin()
  const started = t.mock.fn(() => pending.promise)
  calls[0].resolve({ status: 200, ok: true, blob: started })
  await t.waitFor(() => started.mock.callCount() > 0, { timeout: 2000 })
  task.abort()
  pending.resolve(new Blob(['photo'], { type: 'image/jpeg' }))
  assert.equal(await task.promise, '')
  await settle()
  assert.deepEqual(created, revoked)
})

test('desktop entry selects paired searches but cannot preview a different device', async t => {
  const { mountPage } = await import('./desktopHarness.mjs')
  const page = await mountPage(t, { source: { root: 'sample', sourceStatus: 'ACTIVE' } })
  const entry = await import('../src/desktop/entry.js')
  assert.equal(page.link.paired, true)
  assert.equal(typeof entry.pickRecallApi()?.create, 'function')
  assert.equal(typeof entry.pickRecallApi()?.get, 'function')
  assert.ok(entry.recallParts.Image)
  assert.equal(typeof entry.requestPreview, 'function')
  const fetch = t.mock.method(globalThis, 'fetch', async () => ok())
  assert.equal(await entry.requestPreview(item, { userId: '1', signal: new AbortController().signal }), '')
  assert.equal(fetch.mock.callCount(), 0)
})
