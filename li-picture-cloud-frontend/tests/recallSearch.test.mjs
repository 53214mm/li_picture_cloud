import test from 'node:test'
import assert from 'node:assert/strict'
import { createRecallSearchController } from '../src/composables/useRecallSearch.js'

function fakeTimer() {
  const queue = []
  return { setTimeout: (fn, ms) => { queue.push({ fn, ms }); return queue.length }, clearTimeout: () => {}, queue }
}

test('创建后轮询，直到 done', async () => {
  const calls = []
  const api = {
    create: async q => { calls.push(['create', q]); return { searchId: 's1', view: 'one', pendingInScope: 0 } },
    get: async (id, view) => {
      calls.push(['get', id, view])
      return calls.filter(c => c[0] === 'get').length < 2
        ? { items: [], done: false, shownCount: 0, totalCount: null, pendingInScope: 0, note: null }
        : { items: [{ assetId: 1, reason: 'r' }], done: true, shownCount: 1, totalCount: 1, pendingInScope: 0, note: null }
    }
  }
  const timer = fakeTimer()
  const c = createRecallSearchController({ api, timer, intervalMs: 1500 })
  await c.search('报错截图')
  assert.equal(c.state.phase, 'searching')
  assert.equal(timer.queue[0].ms, 1500)
  await timer.queue.shift().fn()
  assert.equal(c.state.phase, 'done')
  assert.equal(c.state.items.length, 1)
})

test('没找到时展示模型说明，整理中的数量保留', async () => {
  const api = {
    create: async () => ({ searchId: 's', view: 'one', pendingInScope: 3 }),
    get: async () => ({ done: true, items: [], note: '没有符合的对象' })
  }
  const c = createRecallSearchController({ api, timer: fakeTimer() })
  await c.search('猫')
  assert.equal(c.state.phase, 'empty')
  assert.equal(c.state.note, '没有符合的对象')
  assert.equal(c.state.scopeHint, '还有 3 张图在整理，这次只查了已经整理好的部分')
})

test('新查询开始后迟到的旧结果无效', async () => {
  let finish
  const oldResult = new Promise(resolve => { finish = resolve })
  const api = {
    create: async id => ({ searchId: id, view: 'one' }),
    get: async id => id === 'old' ? oldResult : { done: true, items: [{ assetId: 'new' }] }
  }
  const c = createRecallSearchController({ api, timer: fakeTimer() })
  const old = c.search('old')
  await Promise.resolve()
  await c.search('new')
  finish({ done: true, items: [{ assetId: 'old' }] })
  await old
  assert.equal(c.state.items[0].assetId, 'new')
})

test('额度错误显示后端提示', async () => {
  const api = { create: async () => { throw new Error('今天找图次数已用完') } }
  const c = createRecallSearchController({ api, timer: fakeTimer() })
  await c.search('猫')
  assert.equal(c.state.phase, 'error')
  assert.equal(c.state.errorText, '今天找图次数已用完')
})

test('40 次轮询仍未完成会结束等待', async () => {
  const timer = fakeTimer()
  const api = { create: async () => ({ searchId: 's', view: 'one' }), get: async () => ({ done: false }) }
  const c = createRecallSearchController({ api, timer })
  await c.search('猫')
  while (timer.queue.length) await timer.queue.shift().fn()
  assert.equal(c.state.phase, 'error')
  assert.match(c.state.errorText,/太久/)
})
