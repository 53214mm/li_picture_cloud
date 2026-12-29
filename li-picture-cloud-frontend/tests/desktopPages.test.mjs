import test from 'node:test'
import assert from 'node:assert/strict'
import { mountPage, flush } from './desktopHarness.mjs'

test('real folder page binds only after checking the actual computer name in the dialog', async t => {
  const page = await mountPage(t, { paired: false, handle: () => ({
    data: { deviceName: '模拟电脑', userCode: 'A'.repeat(8) }
  }) })
  assert.match(page.root.content, /示例用户/)
  assert.deepEqual(page.messages, ['hello'])
  await page.click('核对并绑定')
  assert.match(page.root.content, /模拟电脑/)
  await page.click('取消')
  assert.deepEqual(page.requests, [])
  await page.click('核对并绑定')
  await page.click('确认绑定')
  assert.deepEqual(page.messages, ['hello', 'pair'])
  assert.deepEqual(page.requests, ['post'])
  Object.assign(page.hello, { deviceId: '2', boundUserId: '1', deviceName: '模拟电脑' })
  page.push('paired', { deviceId: '2' })
  await flush()
  assert.ok(page.find('选择文件夹'))
})

test('real folder page presents all consent information, cancellation is completely local', async t => {
  const page = await mountPage(t, { handle: () => ({
    data: { path: '示例目录', imageCount: 1000, estSeconds: 7000, estCost: 1.2, capped: false }
  }) })
  await page.click('选择文件夹')
  for (const item of ['示例目录', '1,000 张', '1 小时 57 分', '¥1.20', '截图缩小后经平台服务器转发给云模型识别，平台不保存图片',
    '登录 Windows 后自动启动', '包含子文件夹']) assert.ok(page.root.content.includes(item), item)
  const before = [...page.requests]
  await page.click('取消')
  assert.equal(page.root.content.includes('示例目录'), false)
  assert.ok(page.find('选择文件夹'))
  assert.deepEqual(page.requests, before)
  assert.deepEqual(page.messages, ['hello', 'pickFolder'])
})

test('the folder page cannot show a zero estimate or enable when the estimate is missing', async t => {
  const page = await mountPage(t, { handle: () => ({ data: { path: '示例目录' } }) })
  await page.click('选择文件夹')
  assert.ok(page.find('重新估算'))
  assert.ok(!page.find('确认并开启整理'))
  assert.match(page.root.content, /待统计/)
  assert.match(page.root.content, /待估算/)
})
