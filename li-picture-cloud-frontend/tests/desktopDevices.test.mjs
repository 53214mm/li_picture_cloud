import assert from 'node:assert/strict'
import test from 'node:test'
import { mountPage, flush } from './desktopHarness.mjs'

const current = { id: '2', name: '示例笔记本', status: 'ACTIVE', lastSeenAt: '2026-12-18T00:15:00Z',
  source: { id: '15', status: 'PAUSED', readyCount: '113', folderPath: '隐私甲' } }
const other = { id: '9012345678901234567', name: '旧工作机', status: 'ACTIVE', lastSeenAt: null,
  source: { id: '18', status: 'UNAVAILABLE', readyCount: 0, folderPath: '隐私乙' } }
const response = (...items) => ({ status: 200, data: { code: 0, data: items } })
const respond = () => response(current, other, { ...other, id: '21', name: '已撤销样本', status: 'REVOKED' })

for (const options of [{ browser: true }, { verified: false }, { paired: false }, {}]) {
  test('active devices only, label local computer from a verified binding ' + JSON.stringify(options), async t => {
    const page = await mountPage(t, { key: 'devices', ...options, respond })
    const text = page.root.content
    for (const item of ['示例笔记本', '113 张可查', '0 张可查', '已暂停整理', '来源暂不可用', '旧工作机', '上次连接'])
      assert.ok(text.includes(item), item)
    assert.doesNotMatch(text, /隐私甲|隐私乙|已撤销样本|在线|9012345678901234567/)
    const local = Object.keys(options).length === 0
    assert.equal(text.includes('这台电脑'), local)
    assert.equal(text.includes('本机文件夹'), local)
    assert.deepEqual(page.messages, options.browser ? [] : ['hello'])
    assert.deepEqual(page.requests, ['get'])
  })
}

test('disabled endpoint, transient error and successful empty list are distinct', async t => {
  let n = 0
  const page = await mountPage(t, { key: 'devices', browser: true, respond() {
    if (++n === 1) throw { response: { status: 404, data: {} } }
    if (n === 2) throw Error('不可显示的错误')
    return response({ ...current, status: 'REVOKED' })
  } })
  assert.match(page.root.content, /设备功能暂未开放/)
  await page.click('重新加载')
  assert.match(page.root.content, /暂时无法读取设备/)
  assert.doesNotMatch(page.root.content, /不可显示|还没有绑定/)
  await page.click('重新加载')
  assert.match(page.root.content, /还没有绑定的设备/)
  assert.deepEqual(page.messages, [])
})

test('a previous list cannot appear for another account even if the GET finishes late', async t => {
  const late = Promise.withResolvers()
  let n = 0
  const page = await mountPage(t, { key: 'devices', browser: true,
    respond: () => ++n === 1 ? late.promise : response(other) })
  page.user.currentUser = { id: '41', userName: '新用户' }
  await flush()
  late.resolve(response(current))
  await flush()
  assert.match(page.root.content, /新用户/)
  assert.match(page.root.content, /旧工作机/)
  assert.doesNotMatch(page.root.content, /示例笔记本|示例用户|隐私甲/)
  assert.deepEqual(page.messages, [])
})

test('session invalidation removes the previous list immediately, even before user info refreshes', async t => {
  const page = await mountPage(t, { key: 'devices', respond })
  assert.match(page.root.content, /示例笔记本/)
  page.push('sessionChanged')
  await flush()
  assert.doesNotMatch(page.root.content, /示例笔记本|旧工作机|本机文件夹|这台电脑/)
  page.push('identityChanged')
  await flush()
  assert.match(page.root.content, /示例笔记本/)
})
