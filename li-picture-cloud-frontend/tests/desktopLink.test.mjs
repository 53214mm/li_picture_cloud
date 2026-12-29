import test from 'node:test'
import assert from 'node:assert/strict'
import { reactive, ref, watch } from 'vue'
import { createDesktopLink } from '../src/desktop/link.js'

const folder = { sourceStatus: 'ACTIVE', root: 'sample', ready: 3, pending: 0, failed: 0 }
const hello = (userId = '1', deviceId = '2') => ({
  session: { verified: true, userId }, deviceId, deviceName: deviceId && '工作机',
  boundUserId: deviceId && userId, source: deviceId && folder
})
const tick = () => Promise.resolve()
function setup(t, available = true) {
  const user = reactive({ currentUser: { id: 1 } })
  const session = reactive({ sessionKey: Symbol() })
  const sent = []
  let push
  const host = {
    available, subscribe(fn) { push = fn; return () => { push = null } },
    request(type, payload) {
      const reply = Promise.withResolvers()
      sent.push({ type, payload, ...reply })
      return reply.promise
    }
  }
  const resultsEpoch = ref(0)
  const link = createDesktopLink({ host, user, session, resultsEpoch })
  t.after(link.dispose)
  return { link, session, user, sent, resultsEpoch, push: (...args) => push(...args) }
}

test('confirmed device removal hides previews immediately and ignores old hello and status until revoked', async t => {
  const { link, sent, push, resultsEpoch } = setup(t)
  sent[0].resolve(hello())
  await tick()
  const preview = link.previewEpoch
  const reading = link.refresh()
  link.removedDevice('2')
  assert.equal(link.paired, false)
  assert.equal(link.revoking, true)
  assert.equal(link.status, null)
  assert.ok(link.previewEpoch > preview)
  assert.equal(resultsEpoch.value, 1)
  assert.equal(sent[2].type, 'recheck')
  sent[2].resolve({})
  sent[1].resolve(hello())
  await reading
  push('statusChanged', folder)
  await assert.rejects(link.request('pair'))
  assert.equal(link.status, null)
  assert.equal(link.revoking, true)
  push('identityChanged')
  sent[3].resolve(hello())
  await tick()
  assert.equal(link.paired, false)
  push('deviceRevoked')
  sent[4].resolve(hello('1', null))
  await tick()
  assert.equal(link.revoking, false)
  assert.equal(link.paired, false)
  assert.equal(link.status, null)
})

test('unrelated removal leaves the local source untouched; local removal keeps the binding', async t => {
  const { link, sent, push, resultsEpoch } = setup(t)
  sent[0].resolve(hello())
  await tick()
  const before = link.previewEpoch
  link.removedDevice('3')
  assert.equal(link.previewEpoch, before)
  assert.deepEqual(link.status, folder)
  assert.equal(sent.length, 1)
  const reading = link.refresh()
  link.removedFolder()
  sent[1].resolve(hello())
  await reading
  push('statusChanged', folder)
  assert.equal(link.status, null)
  assert.equal(link.paired, true)
  assert.ok(link.previewEpoch > before)
  assert.equal(resultsEpoch.value, 1)
  push('statusChanged', {})
  push('statusChanged', { ...folder, root: 'new' })
  assert.equal(link.status.root, 'new')
})

test('ordinary pages and logged-out sessions do not call the host', async t => {
  const { sent, link } = setup(t, false)
  await assert.rejects(link.request('pair'), { code: 'ACCOUNT_CHANGED' })
  assert.equal(sent.length, 0)
  const other = setup(t)
  other.session.sessionKey = null
  other.push('identityChanged')
  other.sent[0].resolve(hello())
  await tick()
  assert.equal(other.sent.length, 1)
  assert.equal(other.link.ready, false)
})

test('switching accounts during hello, including same-account relogin, rejects prior replies', async t => {
  const { link, session, user, sent } = setup(t)
  user.currentUser = { id: '3' }
  session.sessionKey = Symbol()
  session.sessionKey = Symbol()
  sent[1].resolve(hello('3'))
  await tick()
  assert.equal(link.ready, false)
  sent[2].resolve(hello('3', null))
  sent[0].resolve(hello())
  await tick()
  assert.equal(link.readySession, session.sessionKey)
  assert.equal(link.ready, true)
  assert.equal(link.paired, false)
  assert.equal(link.status, null)
})

test('old host, unverified, different login or different binding never unlock a source', async t => {
  for (const data of [{ ...hello(), session: undefined }, { ...hello(), session: { verified: false, userId: '1' } },
    hello('4'), { ...hello(), boundUserId: '4' }, hello('1', '0'), hello('1', '9223372036854775808')]) {
    const { sent, link } = setup(t)
    sent[0].resolve(data)
    await tick()
    assert.equal(link.ready, false)
    assert.equal(link.readySession, null)
    assert.equal(link.status, null)
    await assert.rejects(link.request('pickFolder'), { code: 'ACCOUNT_CHANGED' })
    assert.equal(sent.length, 1)
  }
})

test('session notice locks synchronously, ignores late chooser and previous status', async t => {
  const { link, sent, push, resultsEpoch } = setup(t)
  sent[0].resolve(hello())
  await tick()
  const picker = link.request('pickFolder')
  push('sessionChanged')
  assert.equal(link.ready, false)
  assert.equal(link.paired, false)
  assert.equal(link.deviceName, '')
  assert.equal(link.status, null)
  push('statusChanged', folder)
  assert.equal(link.status, null)
  push('identityChanged')
  sent[2].resolve(hello())
  sent[1].resolve({ path: 'sample' })
  await assert.rejects(picker, { code: 'ACCOUNT_CHANGED' })
  assert.equal(link.ready, true)
  assert.equal(resultsEpoch.value, 1)
})

test('routine identity push keeps the verified page and respects a newer status update', async t => {
  const { link, sent, push, resultsEpoch } = setup(t)
  sent[0].resolve(hello())
  await tick()
  const changes = []
  const stop = watch(() => link.ready, value => changes.push(value), { flush: 'sync' })
  push('identityChanged')
  push('statusChanged', { ...folder, ready: 4 })
  sent[1].resolve(hello())
  await tick()
  stop()
  assert.equal(link.status.ready, 4)
  assert.deepEqual(changes, [])
  assert.equal(resultsEpoch.value, 0)
})

test('pause and restore notices both reach preview consumers without clearing results', async t => {
  const { link, sent, push, resultsEpoch } = setup(t)
  sent[0].resolve(hello())
  await tick()
  const before = link.previewEpoch
  push('previewsInvalidated')
  push('previewsInvalidated')
  assert.equal(link.previewEpoch - before, 2)
  assert.equal(resultsEpoch.value, 0)
  push('statusChanged', { sourceStatus: null, root: null })
  assert.equal(link.status, null)
  assert.equal(resultsEpoch.value, 1)
  push('deviceRevoked')
  assert.equal(link.paired, false)
  assert.equal(link.deviceId, null)
  assert.equal(resultsEpoch.value, 2)
  assert.equal(sent[1].type, 'hello')
})

test('pair pushes must be proved by a fresh hello; a stale confirmation cannot undo revocation', async t => {
  const { link, sent, push } = setup(t)
  sent[0].resolve(hello('1', null))
  await tick()
  push('paired', { deviceId: '2' })
  assert.equal(link.paired, false)
  push('deviceRevoked')
  sent[2].resolve(hello('1', null))
  sent[1].resolve(hello())
  await tick()
  assert.equal(link.paired, false)
  push('pairFailed', { error: 'PAIRING_EXPIRED' })
  assert.match(link.notice, /过期/)
  assert.equal(sent[3].type, 'hello')
})

test('a new verification failure drops old readiness without an immediate retry', async t => {
  const { link, sent, push } = setup(t)
  sent[0].resolve(hello())
  await tick()
  push('identityChanged')
  sent[1].reject(new Error('private'))
  await tick()
  assert.equal(link.status, null)
  assert.equal(link.readySession, null)
  assert.equal(link.ready, false)
  assert.equal(sent.length, 2)
})

function timed(t) {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  return { ...setup(t), advance: ms => t.mock.timers.tick(ms) }
}

test('no hello reply locks immediately and retries only hello at 2s until confirmed', async t => {
  const { link, sent, push, advance } = timed(t)
  sent[0].resolve(hello())
  await tick()
  const write = link.request('pause')
  push('identityChanged')
  sent[2].reject(new Error('TIMEOUT'))
  await tick()
  assert.equal(link.ready, false)
  assert.equal(link.status, null)
  sent[1].resolve({})
  await assert.rejects(write, { code: 'ACCOUNT_CHANGED' })
  advance(1999)
  assert.equal(sent.length, 3)
  advance(1)
  assert.equal(sent.length, 4)
  advance(10000)
  assert.equal(sent.length, 4)
  sent[3].reject(new Error('TIMEOUT'))
  await tick()
  advance(2000)
  sent[4].resolve(hello())
  await tick()
  advance(20000)
  assert.equal(link.ready, true)
  assert.equal(link.status.ready, 3)
  assert.deepEqual(sent.map(s => s.type), ['hello', 'pause', 'hello', 'hello', 'hello'])
})

test('explicit unverified response after a timeout waits for identityChanged', async t => {
  const { link, sent, push, advance } = timed(t)
  sent[0].reject(new Error('TIMEOUT'))
  await tick()
  advance(2000)
  sent[1].resolve({ session: { verified: false, userId: null } })
  await tick()
  advance(30000)
  assert.equal(link.ready, false)
  assert.equal(sent.length, 2)
  push('identityChanged')
  sent[2].resolve(hello())
  await tick()
  assert.equal(link.ready, true)
})

test('one current hello, no stale release after a newer identity notice', async t => {
  const { link, sent, push, advance } = timed(t)
  sent[0].reject(new Error('TIMEOUT'))
  await tick()
  advance(100)
  push('identityChanged')
  for (let i = 0; i < 10; i++) {
    link.refresh()
    push('identityChanged')
  }
  advance(2000)
  assert.equal(sent.length, 2)
  sent[1].resolve(hello())
  await tick()
  assert.equal(link.ready, false)
  assert.equal(sent.length, 3)
  sent[2].resolve(hello('1', null))
  await tick()
  assert.equal(link.paired, false)
  assert.equal(link.ready, true)
})

for (const event of ['logout', 'new session', 'sessionChanged', 'dispose']) {
  test('no delayed timer or late reply after ' + event, async t => {
    const { link, sent, session, advance, push } = timed(t)
    const invalidate = () => {
      if (event === 'dispose') link.dispose()
      else if (event === 'sessionChanged') push(event)
      else session.sessionKey = event === 'logout' ? null : Symbol()
    }
    sent[0].reject(new Error('TIMEOUT'))
    await tick()
    invalidate()
    advance(2000)
    assert.equal(sent.length, event === 'new session' ? 2 : 1)
    if (event === 'dispose') return
    if (event === 'logout') session.sessionKey = Symbol()
    if (event === 'sessionChanged') push('identityChanged')
    sent[1].reject(new Error('TIMEOUT'))
    await tick()
    advance(2000)
    assert.equal(sent.length, 3)
    invalidate()
    sent[2].resolve(hello())
    await tick()
    assert.equal(link.ready, false)
  })
}

for (const next of [null, '3']) {
  test('removed local device cannot return after hello failure, next binding ' + next, async t => {
    const { link, sent, push, advance } = timed(t)
    sent[0].resolve(hello())
    await tick()
    link.removedDevice('2', false)
    push('identityChanged')
    sent[1].reject(new Error('TIMEOUT'))
    await tick()
    advance(2000)
    sent[2].resolve(hello())
    await tick()
    assert.equal(link.paired, false)
    assert.equal(link.status, null)
    push('deviceRevoked')
    sent[3].resolve(hello('1', next))
    await tick()
    assert.equal(link.ready, true)
    assert.equal(link.deviceId, next)
    assert.equal(link.revoking, false)
  })
}

test('removed folder survives a failed probe until an empty status is observed', async t => {
  const { link, sent, advance, push } = timed(t)
  sent[0].resolve(hello())
  await tick()
  link.removedFolder()
  push('identityChanged')
  sent[1].reject(new Error('TIMEOUT'))
  await tick()
  advance(2000)
  sent[2].resolve(hello())
  await tick()
  assert.equal(link.paired, true)
  assert.equal(link.status, null)
  push('statusChanged', folder)
  assert.equal(link.status, null)
  push('statusChanged', {})
  push('statusChanged', { ...folder, root: 'new' })
  assert.equal(link.status.root, 'new')
})

test('deviceRevoked during a failed check does not accept an old binding from the next hello', async t => {
  const { sent, link, push, advance } = timed(t)
  sent[0].resolve(hello())
  await tick()
  push('identityChanged')
  sent[1].reject(new Error('TIMEOUT'))
  await tick()
  push('deviceRevoked')
  advance(2000)
  assert.equal(sent.length, 3)
  sent[2].resolve(hello())
  await tick()
  assert.equal(link.paired, false)
  assert.equal(link.status, null)
  push('identityChanged')
  sent[3].resolve(hello('1', null))
  await tick()
  assert.equal(link.ready, true)
  assert.equal(link.paired, false)
})

test('a stale failure after another session succeeds must not schedule a timer', async t => {
  const { sent, link, session, advance } = timed(t)
  session.sessionKey = Symbol()
  sent[1].resolve(hello())
  await tick()
  sent[0].reject(new Error('TIMEOUT'))
  await tick()
  advance(10000)
  assert.equal(sent.length, 2)
  assert.equal(link.ready, true)
})

test('a newer notice cannot extend access after an explicit unverified answer', async t => {
  const { sent, link, push, advance } = timed(t)
  sent[0].resolve(hello())
  await tick()
  push('identityChanged')
  push('identityChanged')
  sent[1].resolve({ session: { verified: false, userId: null } })
  await tick()
  assert.equal(link.ready, false)
  assert.equal(sent.length, 3)
  sent[2].resolve({ session: { verified: false, userId: null } })
  await tick()
  advance(10000)
  assert.equal(sent.length, 3)
})
