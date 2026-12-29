import test from 'node:test'
import assert from 'node:assert/strict'
import { shallowReactive } from 'vue'
import { createPairing } from '../src/desktop/folders/pairing.js'

function setup(t) {
  const pair = Promise.withResolvers()
  const approval = Promise.withResolvers()
  const calls = []
  const link = shallowReactive({
    identity: Symbol(), ready: true, paired: false, pairingVersion: 0, notice: '',
    request: type => { calls.push(type); return pair.promise },
    refresh: () => { calls.push('hello') }
  })
  const pending = createPairing(link, () => { calls.push('approve'); return approval.promise })
  t.after(pending.dispose)
  return { link, pending, pair, approval, calls }
}

const ticket = { userCode: 'A'.repeat(8), deviceName: '测试电脑' }

test('pairing is explicit twice, cancel + reopen reuses a valid ticket, no duplicate approval', async t => {
  const { pending, pair, calls, approval } = setup(t)
  const start = pending.open()
  await pending.open()
  assert.deepEqual(calls, ['pair'])
  pair.resolve(ticket)
  await start
  assert.equal(pending.name, ticket.deviceName)
  assert.equal(JSON.stringify(pending).includes(ticket.userCode), false)
  pending.cancel()
  await pending.confirm()
  assert.equal(pending.name, '')
  assert.deepEqual(calls, ['pair'])
  await pending.open()
  const task = pending.confirm()
  await pending.confirm()
  assert.deepEqual(calls, ['pair', 'approve'])
  approval.resolve()
  await task
  assert.equal(pending.name, '')
  assert.equal(pending.waiting, true)
  await pending.open()
  assert.deepEqual(calls, ['pair', 'approve'])
})

test('cancelling while the native response is in flight cannot reopen the modal', async t => {
  const { pending, pair, calls } = setup(t)
  const start = pending.open()
  pending.cancel()
  pair.resolve(ticket)
  await start
  assert.equal(pending.name, '')
  assert.deepEqual(calls, ['pair'])
})

test('expiry, login replacement and unverified session invalidate the old approval', async t => {
  for (const change of [l => l.pairingVersion++, l => { l.identity = Symbol() }, l => { l.ready = false }]) {
    const { pending, link, calls, pair } = setup(t)
    pair.resolve(ticket)
    await pending.open()
    change(link)
    assert.equal(pending.name, '')
    await pending.confirm()
    if (!link.ready) await pending.open()
    assert.deepEqual(calls, ['pair'])
  }
})

test('even when browser timers were suspended, an expired ticket cannot be approved', async t => {
  let now = 1000
  t.mock.method(Date, 'now', () => now)
  const { pending, link, pair, approval, calls } = setup(t)
  pair.resolve(ticket)
  approval.resolve()
  await pending.open()
  now += 600001
  await pending.confirm()
  assert.deepEqual(calls, ['pair'])
  assert.equal(pending.name, '')
  assert.match(link.notice, /过期/)
})

test('another account never takes a late ticket, approval or its error', async t => {
  for (const afterApproval of [false, true]) {
    const { pending, link, calls, pair, approval } = setup(t)
    let task = pending.open()
    pair.resolve(ticket)
    if (afterApproval) {
      await task
      task = pending.confirm()
      approval.reject({ code: 'REQUEST_FAILED' })
    }
    link.identity = Symbol()
    link.notice = ''
    await task
    assert.equal(pending.name, '')
    assert.equal(pending.waiting, false)
    assert.equal(link.notice, '')
    assert.deepEqual(calls, afterApproval ? ['pair', 'approve'] : ['pair'])
  }
})

test('PAIRING_IN_PROGRESS and alreadyPaired do not approve', async t => {
  const a = setup(t)
  a.pair.reject({ code: 'PAIRING_IN_PROGRESS' })
  await a.pending.open()
  assert.match(a.link.notice, /正在核对/)
  assert.deepEqual(a.calls, ['pair'])
  const b = setup(t)
  b.pair.resolve({ alreadyPaired: true })
  await b.pending.open()
  assert.deepEqual(b.calls, ['pair', 'hello'])
})

test('approval with an unknown outcome only checks identity; it is never repeated', async t => {
  const { pending, link, pair, approval, calls } = setup(t)
  pair.resolve(ticket)
  await pending.open()
  approval.reject({ code: 'REQUEST_FAILED' })
  await pending.confirm()
  await pending.open()
  assert.deepEqual(calls, ['pair', 'approve', 'hello'])
  assert.match(link.notice, /核实/)
  link.pairingVersion++
  assert.equal(pending.waiting, false)
})
