import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { URL } from 'node:url'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createPinia } from 'pinia'
import { createRenderer, nextTick, reactive } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'

// Compile both production SFCs. Only replace the HTTP, identity and optional module boundaries.
const boundary = 'data:text/javascript,' + encodeURIComponent(`
  export const mock = {}
  export const useUserStore = () => mock.user
  export const capabilities = () => mock.flags
  export const requestPreview = (item, options) => mock.provider(item, options)
  export const createRecallSearch = async query => ({ searchId: query, view: mock.manyPage ? 'many' : 'one' })
  export const getRecallSearch = async (_, view, cursor) => view === 'many'
    ? mock.manyPage(cursor) : { done: true, items: mock.items }
`)
const { mock } = await import(boundary)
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

async function mount(t, items = [device], manyPage) {
  // v-model checks the active element when the input is cleared programmatically.
  globalThis.Document = class {}
  t.after(() => { delete globalThis.Document })
  const user = reactive({ currentUser: { id: 'A' }, authReady: true, isLoggedIn: true })
  const flags = reactive({ devicesEnabled: true, desktopReady: false, readySession: null })
  const requests = []
  Object.assign(mock, { items: reactive(items.map(item => ({ ...item }))), manyPage, user, flags, previews: [],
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
  async function search() {
    input.value = '蓝色'
    input.listeners.input({ target: input })
    all('form')[0].props.onSubmit({ preventDefault() {} })
    await flush()
  }
  await search()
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
