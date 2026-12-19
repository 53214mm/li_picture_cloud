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
  assert.equal(c.state.one.phase, 'done')
  assert.equal(c.state.one.items.length, 1)
})

test('没找到时展示模型说明，整理中的数量保留', async () => {
  const api = {
    create: async () => ({ searchId: 's', view: 'one', pendingInScope: 3 }),
    get: async () => ({ done: true, items: [], note: '没有符合的对象' })
  }
  const c = createRecallSearchController({ api, timer: fakeTimer() })
  await c.search('猫')
  assert.equal(c.state.one.phase, 'empty')
  assert.equal(c.state.one.note, '没有符合的对象')
  assert.equal(c.state.scopeHint, '还有 3 张图在整理，这次只查了已经整理好的部分')
})

test('挑选失败且无字面命中时，显示重试提示并区分于确认未找到', async () => {
  const note = '绫页这次没来得及细看，也没找到字面上对得上的内容，可以稍后再试'
  const api = {
    create: async () => ({ searchId: 's', view: 'one' }),
    get: async () => ({ done: true, items: [], pickUnavailable: true, note })
  }
  const c = createRecallSearchController({ api, timer: fakeTimer() })
  await c.search('土豆火星驾驶舱')
  assert.equal(c.state.one.phase, 'inconclusive')
  assert.equal(c.state.one.note, note)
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
  assert.equal(c.state.one.items[0].assetId, 'new')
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

const rows = (start, length) => Array.from({ length }, (_, i) => ({ assetId: start + i }))
test('reset 清空两种结果、缓存、游标和定时器，忽略迟到的翻页', async () => {
  const late = Promise.withResolvers(), reads = [], timer = fakeTimer()
  timer.clearTimeout = () => timer.queue.splice(0)
  const api = {
    create: async id => ({ searchId: id, view: 'one', pendingInScope: 2 }),
    get: async (id, view, cursor) => {
      reads.push([id, view, cursor])
      if (cursor) return late.promise
      return { items: rows(id === 'A' ? 1 : 2, 12), done: view === 'many', hasMore: true }
    }
  }
  const c = createRecallSearchController({ api, timer })
  const blank = createRecallSearchController({ api }).state
  await c.search('A')
  assert.equal(timer.queue.length, 1)
  c.reset()
  assert.equal(timer.queue.length, 0)
  await c.search('A')
  await c.switchView('many')
  assert.equal(c.state.one.items.length, 12)
  assert.equal(c.state.many.items.length, 12)
  const pending = c.loadMore()
  c.reset()
  assert.deepEqual(c.state, blank)
  await c.search('B')
  await c.switchView('many')
  late.resolve({ items: rows(13, 12), done: true })
  await pending
  assert.deepEqual(reads.at(-1), ['B', 'many', 0])
  assert.deepEqual(c.state.many.items, rows(2, 12).map(item => ({ ...item, batch: 1 })))
})

test('reset 后迟到的创建响应不能启动读取', async () => {
  const late = Promise.withResolvers(), reads = []
  const api = {
    create: id => id === 'A' ? late.promise : { searchId: id, view: 'one' },
    get: id => { reads.push(id); return { done: true } }
  }
  const c = createRecallSearchController({ api })
  const old = c.search('A')
  c.reset()
  await c.search('B')
  late.resolve({ searchId: 'A', view: 'one' })
  await old
  assert.deepEqual(reads, ['B'])
  assert.equal(c.state.searchId, 'B')
})

test('默认看同类，暂停后切换使用原会话和已取得的结果', async () => {
  const calls = []
  const timer = fakeTimer()
  const api = {
    create: async q => { calls.push(['create', q]); return { searchId: 'same', view: 'many' } },
    get: async (id, view, cursor) => {
      calls.push([id, view, cursor])
      if (view === 'one') return { done: true, items: [], note: '没有找到' }
      return cursor === 0 ? { items: rows(1,5), shownCount:5, done:false, hasMore:true }
        : { items:rows(6,7), shownCount:12, done:true, totalCount:12, hasMore:false }
    }
  }
  const c = createRecallSearchController({api,timer})
  await c.search('报错')
  assert.equal(c.state.view,'many')
  assert.equal(c.state.many.items.length,5)
  const first = c.state.many.items[0]
  assert.equal(c.state.many.total,null)
  await timer.queue.shift().fn()
  assert.equal(c.state.many.items[0], first, '轮询补足首批时应保留原卡片')
  assert.equal(c.state.many.total,12)
  assert.equal(c.state.many.items.length,12)
  await c.switchView('one')
  assert.equal(c.state.one.phase,'empty')
  await c.switchView('many')
  assert.equal(c.state.query,'报错')
  assert.deepEqual(calls,[['create','报错'],['same','many',0],['same','many',5],['same','one',0]])
})
test('继续看按 12 张翻页，重复项不重复渲染', async () => {
  const calls=[]
  const c=createRecallSearchController({api:{
    create:async()=>({searchId:'s',view:'many'}),
    get:async(_,view,cursor)=>{
      calls.push(cursor)
      const items=cursor===24 ? rows(25,2) : rows(cursor+1,12)
      if(cursor===12) items.splice(0,0,{assetId:12})
      return {items,done:true,totalCount:26,shownCount:Math.min(26,cursor+12),hasMore:cursor<24}
    }
  },timer:fakeTimer()})
  await c.search('截图')
  assert.equal(c.state.many.items.length,12)
  assert.equal(c.state.many.hasMore,true)
  await c.loadMore()
  assert.equal(c.state.many.items.length,24)
  await c.loadMore()
  assert.deepEqual(c.state.many.items.map(item => item.assetId), rows(1,26).map(item => item.assetId))
  assert.equal(c.state.many.hasMore,false)
  assert.deepEqual(calls,[0,12,24])
})
test('两个视图独立显示空结果',async()=>{
  const c=createRecallSearchController({api:{create:async()=>({searchId:'s',view:'many'}),get:async()=>({items:[],done:true,hasMore:false,totalCount:0,note:'没有找到'})},timer:fakeTimer()})
  await c.search('橘猫')
  assert.equal(c.state.many.phase,'empty')
  await c.switchView('one')
  assert.equal(c.state.one.phase,'empty')
})

test('前页素材失效后重新核对已显示卡片，按原始游标继续看',async()=>{
  let replaced=false
  const calls=[]
  const c=createRecallSearchController({api:{
    create:async()=>({searchId:'s',view:'many'}),
    get:async(_,view,cursor)=>{
      calls.push(cursor)
      const ranked=rows(1,26)
      ranked[1].deviceId = replaced ? 'new' : 'old'
      const eligible=ranked.slice(cursor).filter(item=>!replaced || item.assetId!==1)
      const items=eligible.slice(0,12)
      const nextCursor=items.at(-1)?.assetId ?? 26
      return {items,shownCount:nextCursor-(replaced?1:0),nextCursor,totalCount:replaced?25:26,done:true,hasMore:nextCursor<26}
    }
  },timer:fakeTimer()})
  await c.search('截图')
  const previous = c.state.many.items[1]
  replaced=true
  await c.loadMore()
  assert.notEqual(c.state.many.items[0], previous, '前缀失效后同一素材也要读取新来源')
  assert.equal(c.state.many.items[0].deviceId, 'new')
  assert.deepEqual(c.state.many.items.map(item => item.assetId), rows(2,24).map(item => item.assetId))
  assert.deepEqual(c.state.many.items.map(item => item.batch), [...Array(11).fill(1), ...Array(13).fill(2)])
  await c.loadMore()
  assert.deepEqual(c.state.many.items.map(item => item.assetId), rows(2,25).map(item => item.assetId))
  assert.equal(c.state.many.items.at(-1).batch, 3)
  assert.deepEqual(calls,[0,12,0,13,25])
})

test('预先收到但尚未显示的卡片属于点继续看后的新段', async () => {
  const c = createRecallSearchController({ api: {
    create: async () => ({ searchId: 's', view: 'many' }),
    get: async () => ({ items: rows(1, 15), shownCount: 15, done: true, hasMore: false })
  }, timer: fakeTimer() })
  await c.search('截图')
  await c.loadMore()
  assert.deepEqual(c.state.many.items.map(item => item.batch), [...Array(12).fill(1), 2, 2, 2])
})
