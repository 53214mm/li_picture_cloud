import assert from 'node:assert/strict'
import test from 'node:test'
import { mountPage, flush } from './desktopHarness.mjs'

const active = { root: '演示目录', ready: 3, pending: 2, failed: 0, sourceStatus: 'ACTIVE' }
const paused = { ...active, sourceStatus: 'PAUSED' }

test('pause needs explicit confirmation, cancel is local, resume needs one click', async t => {
  const page = await mountPage(t, { source: active, handle(type, payload) {
    assert.deepEqual(payload, {})
    const source = type === 'pause' ? paused : active
    page.hello.source = source
    page.push('statusChanged', source)
    return { data: {} }
  } })
  await page.click('暂停整理')
  assert.match(page.root.content, /关闭自动整理（暂停）时，本机删除仍会同步给平台，不发送任何图片/)
  await page.click('取消')
  assert.deepEqual(page.messages, ['hello'])
  await page.click('暂停整理')
  await page.click('确认暂停')
  assert.match(page.root.content, /已暂停/)
  assert.ok(!page.find('确认暂停'))
  await page.click('恢复整理')
  assert.ok(page.find('暂停整理'))
  assert.deepEqual(page.messages, ['hello', 'pause', 'resume'])
  assert.deepEqual(page.requests, [])
})

test('no second pause or cancellation while the confirmed operation is in progress', async t => {
  const waiting = Promise.withResolvers()
  const page = await mountPage(t, { source: active, handle: () => waiting.promise })
  await page.click('暂停整理')
  const send = page.find('确认暂停').props.onClick
  send()
  send()
  await flush()
  assert.equal(page.find('取消').props.disabled, true)
  page.hello.source = paused
  waiting.resolve({ data: {} })
  await flush()
  assert.deepEqual(page.messages, ['hello', 'pause', 'hello'])
  assert.ok(page.find('恢复整理'))
})

for (const error of ['TIMEOUT', 'REQUEST_FAILED', 'INTERNAL', 'INVALID_RESPONSE']) {
  test('uncertain pause verifies once without a replay after ' + error, async t => {
    const page = await mountPage(t, { source: active, handle(type) {
      if (type === 'recheck') page.hello.source = paused
      return type === 'pause' ? { error } : { data: {} }
    } })
    await page.click('暂停整理')
    await page.click('确认暂停')
    assert.deepEqual(page.messages, ['hello', 'pause', 'recheck', 'hello'])
    assert.ok(page.find('恢复整理'))
  })
}

test('a recheck acknowledgement alone cannot turn a paused folder into an active one', async t => {
  const page = await mountPage(t, { source: paused, handle: type =>
    type === 'resume' ? { error: 'RETRY_LATER' } : { data: {} } })
  await page.click('恢复整理')
  assert.deepEqual(page.messages, ['hello', 'resume', 'recheck', 'hello'])
  assert.match(page.root.content, /未确认恢复结果/)
  assert.match(page.root.content, /已暂停/)
})

test('an offline, replaced or externally paused folder invalidates its earlier confirmation', async t => {
  const page = await mountPage(t, { source: active })
  for (const status of [{ ...active, root: '新目录' }, paused, { ...active, sourceStatus: 'UNAVAILABLE' }]) {
    await page.click('暂停整理')
    const stale = page.find('确认暂停').props.onClick
    page.push('statusChanged', status)
    await flush()
    assert.ok(!page.find('确认暂停'))
    stale()
    await flush()
    page.push('statusChanged', active)
    await flush()
  }
  assert.deepEqual(page.messages, ['hello'])
})

test('a late pause error after leaving the page never rechecks a different login', async t => {
  const waiting = Promise.withResolvers()
  const page = await mountPage(t, { source: active, handle: () => waiting.promise })
  await page.click('暂停整理')
  await page.click('确认暂停')
  page.push('sessionChanged')
  waiting.resolve({ error: 'TIMEOUT' })
  await flush()
  assert.deepEqual(page.messages, ['hello', 'pause'])
  assert.equal(page.link.notice, '')
  assert.doesNotMatch(page.root.content, /演示目录|确认暂停/)
})
