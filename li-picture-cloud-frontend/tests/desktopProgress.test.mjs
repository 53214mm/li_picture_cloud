import assert from 'node:assert/strict'
import test from 'node:test'
import { mountPage, flush } from './desktopHarness.mjs'

const active = { root: '示例', sourceStatus: 'ACTIVE', ready: 124, pending: 8, failed: 0, scanning: false }

test('folder progress shows only known counts, never zeros or a ratio when scanning', async t => {
  const page = await mountPage(t, { source: { ...active, scanning: true, ready: 0, pending: 0 } })
  assert.equal(page.root.content.match(/待统计/g)?.length, 3)
  assert.doesNotMatch(page.root.content, /0 张|%/)
  page.push('statusChanged', active)
  await flush()
  assert.match(page.root.content, /可查124 张待处理8 张失败0 张/)
  assert.match(page.root.content, /托盘仍会继续整理/)
  assert.match(page.root.content, /截图缩小后经平台服务器转发给云模型识别，平台不保存图片/)
  page.push('statusChanged', { ...active, pending: 0 })
  await flush()
  assert.match(page.root.content, /已整理/)
  assert.deepEqual(page.messages, ['hello'])
})

test('status can indicate both an OCR interruption and a quota wait, without promising a time', async t => {
  const page = await mountPage(t, { source: { ...active, error: 'OCR_UNAVAILABLE',
    ocrUnavailable: true, quotaPausedUntil: '2027-01-01T00:05:00+08:00' } })
  assert.match(page.root.content, /文字识别暂不可用/)
  assert.match(page.root.content, /识别额度已用完/)
  assert.doesNotMatch(page.root.content, /00:05|点恢复/)
  page.push('statusChanged', { ...active, sourceStatus: 'PAUSED' })
  await flush()
  assert.match(page.root.content, /已暂停/)
  assert.match(page.root.content, /删除仍会同步/)
  assert.doesNotMatch(page.root.content, /托盘仍会继续整理|识别额度已用完/)
  page.push('statusChanged', { ...active, sourceStatus: 'UNAVAILABLE' })
  await flush()
  assert.match(page.root.content, /来源暂不可用/)
  assert.match(page.root.content, /上次可用/)
  assert.match(page.root.content, /可查124 张/)
  assert.match(page.root.content, /不会把断盘当作删除/)
  await page.click('重新检查')
  assert.deepEqual(page.messages, ['hello', 'recheck', 'hello'])
})
