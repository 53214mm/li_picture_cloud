import assert from 'node:assert/strict'
import test from 'node:test'
import { mountPage, flush } from './desktopHarness.mjs'
import { effectScope, shallowReactive } from 'vue'
import { useFailures } from '../src/desktop/folders/failures.js'

const source = { root: '示例', sourceStatus: 'ACTIVE', ready: 124, pending: 8, failed: 2 }
const retry = { name: '海面.png', hint: '.', code: 'TIMEOUT', retryable: true }
const manual = { name: '海面.png', hint: '远航', code: 'DECODE_ERROR', retryable: false }
const list = (...items) => ({ data: { total: items.length, retryableTotal: items.filter(x => x.retryable).length, items } })

test('failure names and disambiguation stay local, retry keeps the unrecoverable reason', async t => {
  let listCalls = 0
  const page = await mountPage(t, { source, handle(type, payload) {
    assert.deepEqual(payload, {})
    if (type === 'retryFailed') {
      page.push('statusChanged', { ...source, pending: 9, failed: 1 })
      return { data: { count: 1 } }
    }
    return type === 'listFailures' && listCalls++ === 0 ? list(retry, manual) : list(manual)
  } })
  assert.equal(page.root.content.match(/海面.png/g)?.length, 2)
  assert.match(page.root.content, /就在授权文件夹里/)
  assert.match(page.root.content, /远航/)
  assert.match(page.root.content, /超时/)
  await page.click('重试 1 项')
  assert.match(page.root.content, /已将 1 项/)
  assert.match(page.root.content, /可查124 张待处理9 张失败1 张/)
  assert.equal(page.root.content.match(/海面.png/g)?.length, 1)
  assert.match(page.root.content, /检查原图/)
  assert.doesNotMatch(page.root.content, /就在授权文件夹里|超时|DECODE_ERROR|重试 1 项/)
  assert.deepEqual(page.messages, ['hello', 'listFailures', 'retryFailed', 'listFailures'])
  assert.deepEqual(page.requests, [])
})

test('item 201 alone is retryable, and the reply can say none actually requeued', async t => {
  const items = Array.from({ length: 200 }, (_, i) => ({ ...manual, name: '图' + i + '.jpg', hint: null }))
  const data = { total: 201, retryableTotal: 1, items }
  const page = await mountPage(t, { source: { ...source, failed: 201 }, handle(type) {
    if (type === 'retryFailed') {
      data.retryableTotal = 0
      return { data: { count: 0 } }
    }
    return { data }
  } })
  assert.match(page.root.content, /图199.jpg/)
  assert.match(page.root.content, /最新 200 项/)
  await page.click('重试 1 项')
  assert.match(page.root.content, /当前没有可重试项/)
  assert.ok(!page.find('重试 1 项'))
  assert.deepEqual(page.messages, ['hello', 'listFailures', 'retryFailed', 'listFailures'])
})

test('paused, offline, scanning, quota and unrecognised states block even a stale retry handler', async t => {
  const page = await mountPage(t, { source, handle: () => list(retry, manual) })
  const stale = page.find('重试 1 项').props.onClick
  for (const override of [{ sourceStatus: 'PAUSED' }, { sourceStatus: 'UNAVAILABLE' },
    { quotaPausedUntil: '2027-01-01T00:00:00Z' }, { error: 'QUOTA_EXCEEDED' }, { scanning: true },
    { sourceStatus: 'UNKNOWN' }]) {
    page.push('statusChanged', { ...source, ...override })
    await flush()
    assert.ok(!page.find('重试 1 项'))
    stale()
    await flush()
  }
  assert.deepEqual(page.messages, ['hello', 'listFailures'])
  page.push('statusChanged', source)
  await flush()
  assert.ok(page.find('重试 1 项'))
})

test('failed detail reads stay explicitly retryable, do not expose absolute paths or raw errors', async t => {
  const replies = [{ error: 'INTERNAL' }, list({ ...retry, hint: 'D:\\private' }),
    list({ ...manual, name: '../secret' }), list({ ...retry, name: '<b>例子.png', code: 'UNEXPECTED_DATA' })]
  const page = await mountPage(t, { source, handle: () => replies.shift() })
  for (let i = 0; i < 3; i++) {
    assert.match(page.root.content, /失败2 张/)
    assert.doesNotMatch(page.root.content, /private|secret|INTERNAL|重试 1 项/)
    await page.click('重新获取明细')
  }
  assert.doesNotMatch(page.root.content, /UNEXPECTED_DATA/)
  assert.match(page.root.content, /<b>例子.png/)
})

test('a failed-count or root change invalidates earlier reads even when the device is unchanged', async t => {
  const replies = []
  const page = await mountPage(t, { source, handle: () => new Promise(resolve => replies.push(resolve)) })
  page.push('statusChanged', { ...source, ready: 125 })
  page.push('statusChanged', { ...source, failed: 1 })
  page.push('statusChanged', { ...source, failed: 1, root: '新目录' })
  await flush()
  assert.equal(replies.length, 3)
  replies[2](list({ ...manual, name: '新图.png' }))
  replies[1](list(retry))
  replies[0](list(retry, manual))
  await flush()
  assert.match(page.root.content, /新图.png/)
  assert.doesNotMatch(page.root.content, /海面.png/)
  page.push('statusChanged', { ...source, failed: 0 })
  await flush()
  assert.doesNotMatch(page.root.content, /新图.png|未整理成功/)
})

for (const action of ['leave', 'sessionChanged', 'deviceRevoked', 'removed']) {
  test('a late successful retry cannot show a result or read the list again after ' + action, async t => {
    const waiting = Promise.withResolvers()
    const page = await mountPage(t, { source, handle: type =>
      type === 'retryFailed' ? waiting.promise : list(retry, manual) })
    const doubleClick = page.find('重试 1 项').props.onClick
    doubleClick()
    doubleClick()
    page.hello.source = null
    if (action === 'leave') page.leave()
    else if (action === 'removed') page.push('statusChanged', {})
    else page.push(action)
    waiting.resolve({ data: { count: 1 } })
    await flush()
    assert.doesNotMatch(page.root.content, /海面.png|已将 1 项/)
    assert.equal(page.messages.filter(type => type === 'retryFailed').length, 1)
    assert.equal(page.messages.filter(type => type === 'listFailures').length, 1)
  })
}

test('losing the source and reauthorising the same path does not revive a pending read', async t => {
  const old = Promise.withResolvers()
  let loaded = 0
  const page = await mountPage(t, { source, handle: () => ++loaded === 1 ? old.promise : list(manual) })
  page.push('statusChanged', {})
  page.push('statusChanged', source)
  await flush()
  old.resolve(list(retry, manual))
  await flush()
  assert.equal(loaded, 2)
  assert.match(page.root.content, /检查原图/)
  assert.doesNotMatch(page.root.content, /就在授权文件夹里|重试 1 项/)
  page.push('previewsInvalidated')
  page.push('previewsInvalidated')
  await flush()
  assert.equal(loaded, 2)
})

test('on exit even a retained component reference has no file data and will ignore late replies', async () => {
  const scope = effectScope()
  const late = Promise.withResolvers()
  let reads = 0
  const link = shallowReactive({
    ready: true, paired: true, identity: Symbol(), status: source,
    request: async () => ++reads === 1 ? list(manual).data : late.promise
  })
  const state = scope.run(() => useFailures(link))
  await flush()
  assert.equal(state.list.rows[0].name, manual.name)
  link.status = { ...source, failed: 1 }
  scope.stop()
  assert.equal(state.list, null)
  late.resolve(list(retry).data)
  await flush()
  await state.load()
  await state.retry()
  assert.equal(state.list, null)
  assert.equal(reads, 2)
})

test('all four final errors give a local explanation and no retry', async t => {
  const codes = ['DECODE_ERROR', 'BAD_UPLOAD', 'TOO_LARGE', 'MODEL_REJECTED']
  const page = await mountPage(t, { source: { ...source, failed: 4 },
    handle: () => list(...codes.map((code, i) => ({ ...manual, name: i + '.jpg', hint: null, code }))) })
  for (const message of ['检查原图', '文件格式', '图片过大', '图片内容']) assert.ok(page.root.content.includes(message))
  for (const code of codes) assert.ok(!page.root.content.includes(code))
  assert.doesNotMatch(page.root.content, /重试/)
})

test('unknown retry outcome verifies once and re-reads without replaying a write', async t => {
  const page = await mountPage(t, { source, handle: type =>
    type === 'retryFailed' ? { error: 'TIMEOUT' } : list(retry, manual) })
  await page.click('重试 1 项')
  assert.match(page.root.content, /未收到重试结果/)
  assert.deepEqual(page.messages, ['hello', 'listFailures', 'retryFailed', 'recheck', 'hello', 'listFailures'])
})
