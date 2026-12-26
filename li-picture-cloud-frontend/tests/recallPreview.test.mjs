import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { URL } from 'node:url'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createPinia } from 'pinia'
import { createRenderer, getCurrentInstance, h, nextTick, onUnmounted, reactive } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'

// Compile both production SFCs. Only replace the HTTP, identity and optional module boundaries.
const boundary = 'data:text/javascript,' + encodeURIComponent(`
  import { shallowRef } from '${import.meta.resolve('vue')}'
  export const mock = {}
  export const recallParts = {}
  export const resultsEpoch = shallowRef(0)
  export let pickRecallApi = null
  export function setPicker(pick) { pickRecallApi = pick }
  export const useUserStore = () => mock.user
  export const capabilities = () => mock.flags
  export const requestPreview = (item, options) => mock.provider(item, options)
  export const createRecallSearch = async query => {
    mock.web.push(['create', query])
    return { searchId: query, view: mock.manyPage ? 'many' : 'one' }
  }
  export const getRecallSearch = async (id, view, cursor) => {
    mock.web.push(['get', id, view, cursor])
    return view === 'many' ? mock.manyPage(cursor) : { done: true, items: mock.items, kept: mock.stray }
  }
`)
const { mock, recallParts, resultsEpoch, setPicker } = await import(boundary)
const hooks = registerHooks({
  resolve(name, context, next) {
    if (['@/stores/user', '@/api/recall', '@/integrations/desktop'].includes(name)) return { shortCircuit: true, url: boundary }
    if (!name.startsWith('@/')) return next(name, context)
    const path = name.slice(2) + (name.endsWith('.vue') ? '' : '.js')
    return { shortCircuit: true, url: new URL('../src/' + path, import.meta.url).href }
  },
  load(url, context, next) {
    if (url.endsWith('.vue')) {
      const filename = new URL(url)
      const { descriptor } = parse(readFileSync(filename, 'utf8'), { filename: filename.pathname })
      const source = compileScript(descriptor, { id: 'preview', inlineTemplate: true }).content
      return { shortCircuit: true, format: 'module', source }
    }
    if (url.endsWith('/usePreview.js')) {
      return { shortCircuit: true, format: 'module', source: `
        import { usePreview as preview } from "${url}?actual"
        import { mock } from "${boundary}"
        export function usePreview(item) {
          const result = preview(item)
          mock.previews.push({ id: item.value.assetId, ...result })
          return result
        }` }
    }
    return next(url, context)
  }
})
const { default: Recall } = await import('@/views/RecallView.vue')
const { useDesktopSession } = await import('@/integrations/desktopSession')
hooks.deregister()

function node(tag, text = '') {
  return {
    tag, text, props: {}, children: [], listeners: {}, tagName: tag.toUpperCase(),
    addEventListener(event, fn) { this.listeners[event] = fn },
    focus() {},
    getRootNode() { return new globalThis.Document() },
    get content() { return this.text + this.children.map(child => child.content).join('') }
  }
}
const renderer = createRenderer({
  createElement: tag => node(tag), createText: value => node('#text', value), createComment: () => node('#comment'),
  setText(n, text) { n.text = text },
  setElementText(n, text) { n.text = text; n.children = [] },
  patchProp(n, key, _, value) { n.props[key] = value },
  insert(n, parent, anchor) {
    n.parent = parent
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, n)
  },
  remove(n) { n.parent.children = n.parent.children.filter(child => child !== n) },
  parentNode: n => n.parent,
  nextSibling: n => n.parent?.children[n.parent.children.indexOf(n) + 1]
})
const walk = n => [n, ...n.children.flatMap(walk)]
const flush = async () => { for (let i = 0; i < 6; i++) await nextTick() }
const device = { kind: 'IMAGE', origin: 'DEVICE', assetId: 2, deviceName: '书房电脑', reason: '蓝色窗口',
  pictureId: 999, thumbnailUrl: '/forbidden.png' }

async function mount(t, items = [device], manyPage, autoSearch = true) {
  // v-model checks the active element when the input is cleared programmatically.
  globalThis.Document = class {}
  t.after(() => { delete globalThis.Document })
  const user = reactive({ currentUser: { id: 'A' }, authReady: true, isLoggedIn: true })
  const flags = reactive({ devicesEnabled: true, desktopReady: false, readySession: null })
  const requests = []
  Object.assign(mock, { items: reactive(items.map(item => ({ ...item }))), manyPage, user, flags,
    previews: [], web: [], stray: undefined,
    provider(item, options) {
      const task = Promise.withResolvers()
      requests.push({ ...task, ...options, item })
      return task.promise
    } })
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:all(.*)*', component: Recall }] })
  await router.push('/recall')
  const app = renderer.createApp(Recall), root = node('root')
  app.use(createPinia()).use(router)
  app.mount(root)
  t.after(() => { if (root.children.length) app.unmount() })
  const store = useDesktopSession()
  const approve = () => Object.assign(flags, { readySession: store.sessionKey, desktopReady: true })
  const all = tag => walk(root).filter(n => n.tag === tag)
  const input = all('input')[0]
  async function search(value = '蓝色') {
    input.value = value
    input.listeners.input({ target: input })
    all('form')[0].props.onSubmit({ preventDefault() {} })
    await flush()
  }
  if (autoSearch) await search()
  return { app, root, user, store, flags, requests, approve, all, input, search,
    images: () => all('img').map(n => n.props.src) }
}

test('混排仅为两张图片建立预览，设备的伪地址和详情编号不生效', async t => {
  const f = await mount(t, [
    { ...device, origin: 'CLOUD', assetId: 1, pictureId: 501, thumbnailUrl: '/cloud.png' }, device,
    { ...device, kind: 'PDF', assetId: 3, pages: [] }, { ...device, kind: 'TEXT', assetId: 4, sections: [] },
    { ...device, kind: 'UNKNOWN', assetId: 5 }
  ])
  assert.deepEqual(f.images(), ['/cloud.png'])
  assert.deepEqual(f.all('a').map(a => a.props.href), ['/picture/501'])
  assert.match(f.all('article')[1].content, /回来源电脑查看.*书房电脑.*蓝色窗口/)
  mock.items[0].reason = '更新文字'
  await flush()
  assert.deepEqual(mock.previews.map(p => p.id), [1, 2])
  assert.equal(f.requests.length, 0)
  f.all('img')[0].props.onError()
  await flush()
  assert.deepEqual(f.images(), [])
  mock.items[0].thumbnailUrl = '/other.png'
  await flush()
  assert.deepEqual(f.images(), ['/other.png'])
  mock.items[0].origin = null
  await flush()
  assert.deepEqual(f.images(), [])
  assert.equal(f.all('a').length, 0)
})

for (const prefetched of [false, true]) {
  test(`继续看${prefetched ? '展开预取项' : '等待下一页'}时保留已显示和未完成的预览`, async t => {
    const next = Promise.withResolvers()
    const reads = []
    const items = Array.from({ length: 13 }, (_, i) => ({ ...device, assetId: i + 1 }))
    const f = await mount(t, items, cursor => {
      reads.push(cursor)
      if (cursor) return next.promise
      return { items: mock.items.slice(0, prefetched ? 13 : 12), done: true, hasMore: !prefetched }
    })
    f.approve()
    assert.equal(f.requests.length, 12)
    const urls = items.map(item => '/img-' + item.assetId + '.png')
    // 第 12 张故意晚于第 13 张返回。
    f.requests.slice(0, 11).forEach((request, i) => request.resolve(urls[i]))
    await flush()
    assert.deepEqual(f.images(), urls.slice(0, 11))
    const more = f.all('button').find(n => n.props.class?.includes('more'))
    const pending = more.props.onClick()
    await flush()
    assert.equal(f.requests.length, prefetched ? 13 : 12)
    assert.deepEqual(f.images(), urls.slice(0, 11))
    if (!prefetched) next.resolve({ items: [items[12]], done: true, shownCount: 13 })
    await pending
    await flush()
    assert.deepEqual(reads, prefetched ? [0] : [0, 12])
    assert.deepEqual(f.requests.map(r => r.item.assetId), items.map(item => item.assetId))
    assert.ok(f.requests.every(r => !r.signal.aborted))
    f.requests[12].resolve(urls[12])
    f.requests[11].resolve(urls[11])
    await flush()
    assert.deepEqual(f.images(), urls)
  })
}

test('同页换号同步清空预览、结果和输入，同一 assetId 必须重新核准', async t => {
  const f = await mount(t)
  f.approve()
  f.requests[0].resolve('/A.png')
  await flush()
  assert.deepEqual(f.images(), ['/A.png'])
  const old = f.store.sessionKey
  f.user.currentUser = { id: 'B' }
  assert.equal(mock.previews[0].src.value, '')
  assert.notEqual(f.store.sessionKey, old)
  await flush()
  assert.equal(f.input.value, '')
  assert.equal(f.all('article').length, 0)
  await f.search()
  assert.equal(f.requests.length, 1)
  f.approve()
  assert.equal(f.requests[1].userId, 'B')
  f.requests[1].resolve('/B.png')
  await flush()
  assert.deepEqual(f.images(), ['/B.png'])
  f.user.currentUser = { id: 'A' }
  f.user.currentUser = { id: 'B' }
  assert.equal(mock.previews[1].src.value, '')
  await flush()
  assert.equal(f.all('article').length, 0)
  await f.search()
  assert.equal(f.requests.length, 2)
  f.approve()
  f.user.currentUser = null
  f.user.currentUser = { id: 'B' }
  assert.equal(f.requests[2].signal.aborted, true)
  await flush()
  await f.search()
  assert.equal(f.requests.length, 3)
})

test('忽略取消的旧请求、旧错误、来源更改、撤权和卸载均不能回填', async t => {
  const f = await mount(t)
  f.approve()
  f.user.currentUser = { id: 'B' }
  assert.equal(f.requests[0].signal.aborted, true)
  await flush()
  mock.items[0] = { ...device, deviceId: 22 }
  await f.search()
  f.approve()
  assert.equal(f.requests[1].item.deviceId, 22)
  mock.items[0].sourceStatus = 'AVAILABLE'
  mock.items[0].deviceId = 23
  mock.items[0] = { ...device, deviceId: 24 }
  await flush()
  assert.equal(f.requests.length, 5)
  f.requests[4].resolve('/new.png')
  await flush()
  f.requests[0].resolve('/old.png')
  f.requests[1].reject(new Error('old'))
  f.requests[2].resolve('/old2.png')
  f.requests[3].resolve('/old3.png')
  await flush()
  assert.deepEqual(f.images(), ['/new.png'])
  f.flags.devicesEnabled = false
  assert.equal(mock.previews.at(-1).src.value, '')
  f.flags.devicesEnabled = true
  f.requests.at(-1).reject(new Error('offline'))
  await flush()
  assert.match(f.root.content, /回来源电脑查看/)
  f.flags.desktopReady = false
  f.flags.desktopReady = true
  const last = f.requests.at(-1)
  f.app.unmount()
  assert.equal(last.signal.aborted, true)
  last.resolve('/late.png')
  await flush()
  assert.equal(mock.previews.at(-1).src.value, '')
})

const cloud = { ...device, origin: 'CLOUD', assetId: '9223372036854775806', pictureId: '501', thumbnailUrl: '/cloud.png' }
const adjacent = { ...cloud, assetId: '9223372036854775807', pictureId: '502' }
const kept = { ...cloud, rev: '9223372036854775807', note: '合成备注' }
const partNames = ['Hint', 'Kept', 'Image', 'Actions']

async function withPicker(t, page, { view = 'one', ready = true, items = [device] } = {}) {
  const f = await mount(t, items, undefined, false)
  const calls = []
  const api = {
    create(query) { calls.push(['create', query]); return { searchId: 's', view, pendingInScope: 7 } },
    get(...args) { calls.push(['get', ...args]); return page(...args) }
  }
  const choice = { api }
  setPicker(() => { calls.push(['pick']); return choice.api })
  for (const name of partNames) {
    recallParts[name] = {
      props: ['items', 'item', 'searchId', 'query', 'platformHint'], emits: ['removed'],
      setup(props, { emit }) {
        const initialRemove = getCurrentInstance().vnode.props.onRemoved
        return () => h('i', { name, props, initialRemove, remove: id => emit('removed', id) }, name)
      }
    }
  }
  t.after(() => {
    setPicker(null)
    for (const name of partNames) delete recallParts[name]
  })
  if (ready) f.approve()
  const parts = name => f.all('i').filter(n => n.props.name === name).map(n => n.props)
  async function click(label) {
    const button = f.all('button').find(n => n.content === label)
    assert.ok(button, label)
    button.props.onClick()
    await flush()
  }
  return { ...f, parts, calls, choice, click }
}

test('W0 已绑定仅选一次，四处传入本次提交，长编号精确去重，图片操作在链接外', async t => {
  const items = [cloud, adjacent, device, { kind: 'PDF', assetId: '6', pages: [] },
    { kind: 'TEXT', assetId: '7', sections: [] }]
  const f = await withPicker(t, () => ({ done: true, items, kept: [kept] }))
  assert.equal(f.calls.length, 0)
  await f.search(' 蓝色 ')
  f.input.value = '未提交的草稿'
  f.input.listeners.input({ target: f.input })
  await flush()
  assert.equal(f.all('article').length, 4)
  assert.deepEqual(f.all('a').map(a => a.props.href), ['/picture/502'])
  assert.ok(f.all('a').every(a => !walk(a).some(n => n.props.name === 'Actions')))
  assert.equal(f.parts('Hint')[0].props.platformHint, '还有 7 张图在整理，这次只查了已经整理好的部分')
  assert.deepEqual(f.parts('Image').map(n => n.props.item.assetId), [2])
  assert.deepEqual(f.parts('Actions').map(n => n.props.item.assetId), [adjacent.assetId, 2])
  assert.deepEqual(f.parts('Kept')[0].props.items, [kept])
  for (const { props } of [...f.parts('Kept'), ...f.parts('Actions')]) {
    assert.equal(props.searchId, 's')
    assert.equal(props.query, '蓝色')
  }
  f.parts('Kept')[0].remove(cloud.assetId)
  await flush()
  assert.deepEqual(f.all('a').map(a => a.props.href), ['/picture/501', '/picture/502'])
  assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ['get', 's', 'one', 0]])
  assert.deepEqual(mock.web, [])
})

test('W0 15 项首批 9+3，继续看仍用游标 12，取消后 13+2，查询接口不随选择器变化', async t => {
  const cards = Array.from({ length: 15 }, (_, i) => ({ ...cloud, assetId: String(i + 1), pictureId: i + 1 }))
  const f = await withPicker(t, (_, view, cursor) => {
    if (view === 'one') return { done: true, items: [cards[6]], kept: [] }
    return { done: true, items: cards.slice(cursor, cursor + 12), totalCount: 15,
      shownCount: cursor ? 15 : 12, hasMore: !cursor, ...(!cursor && { kept: cards.slice(0, 3) }) }
  }, { view: 'many' })
  await f.search()
  const check = (normal, keptCount) => {
    assert.equal(f.all('article').length, normal)
    assert.equal(f.parts('Kept')[0].props.items.length, keptCount)
  }
  check(9, 3)
  assert.match(f.root.content, /共 15 张，已显示 12 张/)
  f.choice.api = null
  await f.click('继续看')
  check(12, 3)
  f.parts('Kept')[0].remove(2)
  await flush()
  check(13, 2)
  assert.equal(f.all('a')[0].props.href, '/picture/2')
  await f.click('找一张')
  check(1, 0)
  await f.click('看同类')
  check(15, 0)
  assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ['get', 's', 'many', 0],
    ['get', 's', 'many', 12], ['get', 's', 'one', 0]])
  assert.deepEqual(mock.web, [])
})

test('W0 首批普通项全重叠仍可继续，收藏独有项不改变总数，去重只看能挂载的收藏区', async t => {
  const f = await withPicker(t, (_, view, cursor) => cursor
    ? { done: true, items: [device], totalCount: 2, shownCount: 2 }
    : { done: true, items: [cloud], totalCount: 2, shownCount: 1, nextCursor: 4,
      hasMore: true, kept: [kept, adjacent] }, { view: 'many' })
  await f.search()
  assert.equal(f.all('article').length, 0)
  assert.doesNotMatch(f.root.content, /没有找到/)
  await f.click('继续看')
  assert.equal(f.all('article').length, 1)
  assert.match(f.root.content, /共 2 张，已显示 2 张/)
  assert.deepEqual(f.calls.at(-1), ['get', 's', 'many', 4])
  delete recallParts.Kept
  await f.search()
  assert.equal(f.parts('Kept').length, 0)
  assert.deepEqual(f.all('a').map(a => a.props.href), ['/picture/501'])
})

for (const note of ['没有找到', '绫页有一部分没看完，先给你看已经找到的', '无法判断，请稍后再试']) {
  test('W0 仅有相关收藏时只屏蔽明确的空态 · ' + note, async t => {
    const f = await withPicker(t, () => ({ done: true, items: [], kept: [kept], note,
      pickUnavailable: note.startsWith('无法') }), { view: note.includes('一部分') ? 'many' : 'one' })
    await f.search()
    assert.equal(f.parts('Kept')[0].props.items.length, 1)
    assert.doesNotMatch(f.root.content, /没有找到/)
    if (note !== '没有找到') assert.ok(f.root.content.includes(note))
    f.parts('Kept')[0].remove(cloud.assetId)
    await flush()
    if (note === '没有找到') assert.match(f.root.content, /没有找到/)
  })
}

test('W0 未核实、未绑定或缺一半接口时只查网页，就绪不升级已有网页查询', async t => {
  const f = await withPicker(t, () => ({ done: true, items: [cloud] }), { ready: false, items: [cloud, device] })
  mock.stray = [kept]
  await f.search()
  mock.manyPage = () => ({ done: true, items: [device], kept: [kept] })
  assert.deepEqual(f.calls, [])
  f.approve()
  await flush()
  const webOnly = () => {
    assert.equal(f.parts('Kept').length + f.parts('Actions').length + f.parts('Image').length, 0)
    assert.equal(f.requests.length, 0)
    assert.match(f.root.content, /回来源电脑查看/)
    assert.doesNotMatch(f.images().join(), /forbidden/)
  }
  webOnly()
  await f.click('看同类')
  webOnly()
  assert.deepEqual(f.calls, [])
  assert.deepEqual(mock.web, [['create', '蓝色'], ['get', '蓝色', 'one', 0], ['get', '蓝色', 'many', 0]])
  const pair = f.choice.api
  for (const choice of [null, { create: pair.create }, { get: pair.get }]) {
    f.choice.api = choice
    await f.search()
    webOnly()
  }
  assert.deepEqual(f.calls, [['pick'], ['pick'], ['pick']])
  assert.equal(mock.web.filter(c => c[0] === 'create').length, 4)
})

for (const reason of ['ready', 'epoch', 'devices']) {
  test('W0 ' + reason + ' 失效同轮恢复不复活旧结果或迟到 GET，提示手动重新查找', async t => {
    const late = Promise.withResolvers()
    const f = await withPicker(t, (_, view) => view === 'many' ? late.promise
      : { done: true, items: [device], kept: [kept] })
    await f.search()
    assert.equal(f.parts('Kept').length, 1)
    await f.click('看同类')
    if (reason === 'epoch') resultsEpoch.value++
    else {
      const flag = reason === 'ready' ? 'desktopReady' : 'devicesEnabled'
      f.flags[flag] = false
      f.flags[flag] = true
    }
    late.resolve({ done: true, items: [cloud], kept: [adjacent] })
    await flush()
    assert.equal(f.all('article').length + f.all('button').filter(b => b.props.role === 'tab').length, 0)
    assert.equal(f.parts('Kept').length + f.parts('Actions').length, 0)
    assert.equal(f.input.value, '蓝色')
    assert.match(f.root.content, /授权有变化，请重新查找。/)
    assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ['get', 's', 'one', 0], ['get', 's', 'many', 0]])
    await f.search()
    assert.doesNotMatch(f.root.content, /授权有变化/)
    assert.equal(f.parts('Kept').length, 1)
  })
}

test('W0 同号重登或换号使旧确认和迟到回复无效，未重新核实不能选桌面', async t => {
  const late = Promise.withResolvers()
  const f = await withPicker(t, () => late.promise)
  await f.search()
  f.user.currentUser = { id: 'A' }
  late.resolve({ done: true, kept: [kept], items: [device] })
  await flush()
  assert.equal(f.input.value, '')
  assert.equal(f.all('i').length + f.all('article').length, 0)
  assert.doesNotMatch(f.root.content, /授权有变化/)
  await f.search()
  f.user.currentUser = { id: 'B' }
  await flush()
  assert.equal(f.all('article').length, 0)
  await f.search()
  assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ['get', 's', 'one', 0]])
  assert.equal(mock.web.length, 4)
  assert.equal(f.requests.length, 0)
})

test('W0 新查询同一素材、同一模拟 searchId，旧组件的取消回调也不能删新结果', async t => {
  const f = await withPicker(t, () => ({ done: true, kept: [kept], items: [cloud] }))
  await f.search()
  const oldRemove = f.parts('Kept')[0].initialRemove
  await f.search('另一笔')
  oldRemove(cloud.assetId)
  await flush()
  assert.equal(f.parts('Kept')[0].props.query, '另一笔')
  assert.deepEqual(f.parts('Kept')[0].props.items, [kept])
  assert.equal(f.all('article').length, 0)
})

for (const [op, error] of [['create', 'NOT_READY'], ['get', '断线'], ['get', '查询超时']]) {
  test('W0 桌面 ' + op + ' ' + error + ' 不重试或改走网页', async t => {
    const f = await withPicker(t, () => ({}))
    f.choice.api[op] = async () => { f.calls.push(['failed']); throw new Error(error) }
    await f.search()
    assert.match(f.root.content, new RegExp(error))
    assert.deepEqual(f.calls, op === 'create' ? [['pick'], ['failed']] : [['pick'], ['create', '蓝色'], ['failed']])
    assert.deepEqual(mock.web, [])
  })
}

const pictures = n => Array.from({ length: n }, (_, i) => ({
  ...cloud, assetId: String(i + 1), pictureId: String(i + 1), thumbnailUrl: '/' + (i + 1) + '.png'
}))

for (const mode of ['成功后切回', '超时', '重建中切换', '重建中失效', '正常续页']) {
  test('W0-R1 可见范围变化 · ' + mode, async t => {
    const cards = pictures(13)
    const old = [{ ...cards[0], rev: '1', note: '旧备注' }]
    const rebuild = Promise.withResolvers()
    let revoked = false, heads = 0
    const fresh = { done: true, items: cards.slice(1), shownCount: 12, nextCursor: 13, totalCount: 12, kept: [] }
    const f = await withPicker(t, (_, view, cursor) => {
      if (view === 'one') return revoked ? { done: true, items: [cards[1]], kept: [] }
        : { done: true, items: [cards[0]], kept: old }
      if (cursor === 12) {
        revoked = mode !== '正常续页'
        return { done: true, items: [cards[12]], shownCount: revoked ? 12 : 13, nextCursor: 13, totalCount: revoked ? 12 : 13 }
      }
      if (heads++ === 0) return { done: true, items: cards.slice(0, 12), shownCount: 12, nextCursor: 12,
        totalCount: 13, hasMore: true, kept: old }
      return heads === 2 ? rebuild.promise : fresh
    })
    await f.search()
    await f.click('看同类')
    assert.equal(f.all('article').length, 11)
    assert.deepEqual(f.parts('Kept')[0].props.items, old)
    await f.click('继续看')
    if (!revoked) {
      assert.equal(mode, '正常续页')
      assert.equal(f.all('article').length, 12)
      assert.deepEqual(f.parts('Kept')[0].props.items, old)
      assert.equal(heads, 1)
      return
    }
    assert.equal(heads, 2)
    assert.equal(f.all('article').length, 0)
    assert.equal(f.parts('Kept').length, 0, '必须卸载仍持有备注的组件')
    assert.equal(f.parts('Actions').length, 0)
    if (mode === '重建中切换') await f.click('找一张')
    if (mode === '重建中失效') resultsEpoch.value++
    if (mode === '超时') rebuild.reject(new Error('重建超时'))
    else rebuild.resolve(mode === '成功后切回' ? fresh : { ...fresh, kept: old })
    await flush()
    if (mode === '重建中失效') {
      assert.equal(f.parts('Kept').length + f.all('article').length, 0)
      assert.match(f.root.content, /授权有变化/)
    } else {
      if (mode === '超时') {
        assert.match(f.root.content, /重建超时/)
        assert.equal(f.parts('Kept').length + f.all('article').length, 0)
      }
      if (mode === '成功后切回') {
        assert.equal(f.all('article').length, 12)
        assert.equal(f.calls.filter(c => c[2] === 'one').length, 1, '不预取另一个视图')
      }
      if (mode !== '重建中切换') await f.click('找一张')
      assert.deepEqual(f.images(), ['/2.png'])
      assert.deepEqual(f.parts('Kept')[0].props.items, [])
      assert.equal(f.calls.filter(c => c[2] === 'one').length, 2)
      await f.click('看同类')
      assert.equal(heads, mode === '成功后切回' ? 2 : 3)
      assert.equal(f.all('article').length, 12)
      assert.equal(f.all('a').some(a => a.props.href === '/picture/1'), false)
    }
    assert.equal(f.calls.filter(c => c[0] === 'create').length, 1)
    assert.deepEqual(mock.web, [])
  })
}

for (const twice of [true, false]) {
  test('W0-R1 重建第二页' + (twice ? '再次失权时停止并提示' : '稳定时沿用新核对的收藏'), async t => {
    const cards = pictures(25)
    const fresh = [{ ...cards[1], note: '再次核对', rev: '9' }]
    const pages = [
      [0, 12, 12, 25, fresh], [12, 24, 23, 24], [1, 13, 12, 24, fresh],
      [13, 25, twice ? 23 : 24, twice ? 23 : 24]
    ]
    const f = await withPicker(t, () => {
      const [start, nextCursor, shownCount, totalCount, kept] = pages.shift()
      return { done: true, items: cards.slice(start, nextCursor), kept, shownCount, nextCursor,
        totalCount, hasMore: nextCursor < 25 }
    }, { view: 'many' })
    await f.search()
    const oldCancel = f.parts('Kept')[0].initialRemove
    await f.click('继续看')
    await flush()
    assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ...[0, 12, 0, 13].map(c => ['get', 's', 'many', c])])
    assert.deepEqual(mock.web, [])
    oldCancel('2')
    await flush()
    if (twice) {
      assert.equal(f.parts('Kept').length + f.all('article').length, 0)
      assert.match(f.root.content, /重新查找/)
      assert.doesNotMatch(f.root.content, /已显示|继续看/)
    } else {
      assert.equal(f.all('article').length, 23)
      assert.deepEqual(f.parts('Kept')[0].props.items, fresh)
      f.parts('Kept')[0].remove('2')
      await flush()
      assert.equal(f.all('article').length, 24)
      assert.equal(f.all('a')[0].props.href, '/picture/2')
    }
  })
}

for (const scenario of ['零游标继续看', '零游标原地等待', '已有普通项继续看']) {
  test('W0-R2 正常轮询期间取消收藏 · ' + scenario, async t => {
    t.mock.timers.enable({ apis: ['setTimeout'] })
    const more = scenario !== '零游标原地等待'
    const seen = scenario === '已有普通项继续看' ? 1 : 0
    const pending = Promise.withResolvers(), cancel = Promise.withResolvers()
    let reads = 0, revision = 0, unmounts = 0
    const f = await withPicker(t, async () => {
      if (++reads <= (more ? 2 : 1)) return {
        items: seen && reads === 1 ? [adjacent] : [], nextCursor: seen, shownCount: seen,
        done: false, hasMore: true, totalCount: null, ...(seen && reads > 1 ? {} : { kept: [kept] })
      }
      const before = revision
      await pending.promise
      // 提供者只在本次读取期间没有写入时返回收藏。
      return { items: [cloud], nextCursor: seen + 1, shownCount: seen + 1, totalCount: seen + 1,
        done: true, hasMore: false, ...(before === revision ? { kept: [kept] } : {}) }
    }, { view: 'many' })
    recallParts.Kept = {
      props: ['items', 'query', 'searchId'], emits: ['removed'],
      setup(props, { emit }) {
        onUnmounted(() => unmounts++)
        async function remove() {
          await cancel.promise
          revision++
          emit('removed', cloud.assetId)
        }
        return () => props.items.map(item => h('button', { onClick: remove }, '取消' + item.note))
      }
    }
    await f.search()
    if (more) await f.click('继续看')
    await f.click('取消合成备注')
    t.mock.timers.tick(1499)
    assert.equal(reads, more ? 2 : 1)
    t.mock.timers.tick(1)
    await flush()
    const during = { unmounts, visible: f.root.content.includes(kept.note) }
    cancel.resolve()
    await flush()
    pending.resolve()
    await flush()
    const cursors = more ? [0, seen, seen] : [0, 0]
    assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ...cursors.map(c => ['get', 's', 'many', c])])
    assert.deepEqual(mock.web, [])
    assert.equal(revision, 1)
    assert.deepEqual({ during, unmounts, note: f.root.content.includes(kept.note),
      ordinary: f.all('a').map(a => a.props.href), actions: f.parts('Actions').length },
    { during: { unmounts: 0, visible: true }, unmounts: 0, note: false,
      ordinary: seen ? ['/picture/502', '/picture/501'] : ['/picture/501'], actions: seen + 1 })
  })
}

test('W0-R2 真实失权打断后，切回重建要读满目标，保留另一视图新核准的取消事件', async t => {
  const cards = pictures(25)
  const old = [{ ...cards[0], rev: '1', note: '失效' }]
  const fresh = [{ ...cards[1], rev: '2', note: '已核准' }]
  const interrupted = Promise.withResolvers(), resumed = Promise.withResolvers()
  let heads = 0
  const f = await withPicker(t, (_, view, cursor) => {
    if (view === 'one') return { done: true, items: [cards[1]], kept: fresh }
    if (cursor === 12) return { done: true, items: cards.slice(12, 24), nextCursor: 24, shownCount: 23 }
    if (cursor === 13) return { done: true, items: cards.slice(13), nextCursor: 25, shownCount: 24 }
    if (++heads === 1) return { done: true, items: cards.slice(0, 12), nextCursor: 12,
      shownCount: 12, hasMore: true, kept: old }
    return heads === 2 ? interrupted.promise : resumed.promise
  }, { view: 'many' })
  await f.search()
  await f.click('继续看')
  assert.equal(f.parts('Kept').length, 0)
  await f.click('找一张')
  interrupted.resolve({ done: true, items: cards.slice(0, 12), kept: old })
  await flush()
  const current = f.parts('Kept')[0]
  assert.deepEqual(current.props.items, fresh)
  await f.click('看同类')
  current.remove('2')
  resumed.resolve({ done: true, items: cards.slice(1, 13), nextCursor: 13, shownCount: 12, hasMore: true })
  await flush()
  assert.deepEqual(f.calls, [['pick'], ['create', '蓝色'], ['get', 's', 'many', 0], ['get', 's', 'many', 12],
    ['get', 's', 'many', 0], ['get', 's', 'one', 0], ['get', 's', 'many', 0], ['get', 's', 'many', 13]])
  assert.deepEqual(f.parts('Kept')[0].props.items, [])
  assert.equal(f.all('article').length, 24)
  assert.equal(f.all('a')[0].props.href, '/picture/2')
  assert.deepEqual(mock.web, [])
})
