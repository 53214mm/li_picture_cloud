import test from 'node:test'
import assert from 'node:assert/strict'
import { createSpacePolling } from '../src/utils/spacePolling.js'
import { RECALL_POLL_LIMIT_MS, RECALL_POLL_MS } from '../src/utils/recallStatus.js'

const processing = [{ recallStatus: 'PROCESSING' }]
test('C3 shared picture and document polling keeps one deadline through retries and can restart by hand', t => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1000 })
  const calls = []
  const poll = createSpacePolling(() => calls.push('read'), () => calls.push('expired'))
  poll.update(processing)
  t.mock.timers.tick(RECALL_POLL_MS - 1)
  assert.deepEqual(calls, [])
  t.mock.timers.tick(1)
  assert.deepEqual(calls, ['read'])
  poll.update(processing)
  t.mock.timers.tick(RECALL_POLL_LIMIT_MS - RECALL_POLL_MS)
  assert.deepEqual(calls, ['read', 'expired'])
  poll.stop()
  poll.update(processing)
  t.mock.timers.tick(RECALL_POLL_MS)
  assert.deepEqual(calls, ['read', 'expired', 'read'])
  poll.update(processing)
  poll.update([{ recallStatus: 'READY' }, { recallStatus: 'FAILED' }])
  t.mock.timers.tick(RECALL_POLL_LIMIT_MS)
  assert.equal(calls.length, 3)
})

test('C3 no delayed timer outlives a changed space, account, tab or an explicit refresh', t => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'] })
  const poll = createSpacePolling(() => assert.fail('stale fetch'), () => assert.fail('stale timeout'))
  poll.update(processing)
  poll.update(processing)
  poll.stop()
  t.mock.timers.tick(RECALL_POLL_LIMIT_MS)
})
