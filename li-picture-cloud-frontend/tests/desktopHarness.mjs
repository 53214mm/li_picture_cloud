// Run production Vue components with a memory renderer. Replace only the WebView, the
// signed-in user and HTTP boundary. The browser suite also exercises the real router.
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { URL } from 'node:url'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createPinia, disposePinia, setActivePinia } from 'pinia'
import { createRenderer, h, nextTick } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import http from '../src/api/request.js'

const boundary = 'data:text/javascript,' + encodeURIComponent(`
  import { reactive } from '${import.meta.resolve('vue')}'
  export const user = reactive({})
  export const useUserStore = () => user
`)
const { user } = await import(boundary)
const hooks = registerHooks({
  resolve(name, context, next) {
    if (name === '@/stores/user') return { shortCircuit: true, url: boundary }
    if (name === '@/integrations/desktop') name = '@/desktop/entry'
    if (!name.startsWith('@/')) return next(name, context)
    return { shortCircuit: true, url: new URL('../src/' + name.slice(2) + (name.endsWith('.vue') ? '' : '.js'), import.meta.url).href }
  },
  load(url, context, next) {
    if (url.endsWith('.vue')) {
      const filename = new URL(url)
      const { descriptor } = parse(readFileSync(filename, 'utf8'), { filename: filename.pathname })
      const source = compileScript(descriptor, { id: 'desktop', inlineTemplate: true,
        templateOptions: { compilerOptions: { hoistStatic: false } } }).content
      return { shortCircuit: true, format: 'module', source }
    }
    if (url.endsWith('/desktop/entry.js')) {
      const source = readFileSync(new URL(url), 'utf8').replaceAll('import.meta.env.VITE_DEVICE_UI_ENABLED', "'true'")
      return { shortCircuit: true, format: 'module', source }
    }
    if (url.endsWith('.css')) return { shortCircuit: true, format: 'module', source: '' }
    return next(url, context)
  }
})

const entry = await import('../src/desktop/entry.js')
const pages = new Map()
for (const route of entry.desktopRoutes) pages.set(route.key, (await route.load()).default)
hooks.deregister()

function node(tag, text = '') {
  return {
    tag, text, props: {}, children: [], tagName: tag.toUpperCase(),
    addEventListener() {}, removeEventListener() {}, focus() {}, close() {}, showModal() {},
    querySelector() {}, getRootNode() { return new globalThis.Document() },
    get content() { return this.text + this.children.map(child => child.content).join('') }
  }
}
const renderer = createRenderer({
  createElement: tag => node(tag), createText: text => node('text', text), createComment: () => node('comment'),
  setText(n, text) { n.text = text }, setElementText(n, text) { n.text = text; n.children = [] },
  patchProp(n, key, _, value) { n.props[key] = value },
  insert(n, parent, anchor) {
    n.parent = parent
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, n)
  },
  remove(n) { n.parent.children = n.parent.children.filter(child => child !== n) },
  parentNode: n => n.parent,
  nextSibling: n => n.parent?.children[n.parent.children.indexOf(n) + 1]
})
const nodes = n => [n, ...n.children.flatMap(nodes)]
export const flush = async () => { for (let i = 0; i < 16; i++) await nextTick() }

export async function mountPage(t, { key = 'folders', source = null, paired = true, verified = true,
  browser = false, handle, respond } = {}) {
  if (!pages.has(key)) throw Error('缺少桌面页面 ' + key)
  const messages = []
  const requests = []
  let receive
  const push = (type, payload) => receive({ data: JSON.stringify({ type, payload }) })
  const hello = { session: { verified, userId: '1' }, deviceId: paired ? '2' : null,
    deviceName: paired ? '测试机' : null, boundUserId: paired ? '1' : null, source }
  const webview = {
    addEventListener(_, fn) { receive = fn }, removeEventListener() {},
    async postMessage({ id, type, payload }) {
      if (!id && ['recallSubscribe', 'recallReady', 'recallUnsubscribe'].includes(type)) return
      messages.push(type)
      const reply = type === 'hello' ? { data: hello } : await handle?.(type, payload)
      receive({ data: JSON.stringify({ id, ok: !reply?.error, data: {}, ...reply }) })
    }
  }
  globalThis.Document = class {}
  globalThis.window = browser ? {} : { chrome: { webview } }
  globalThis.window.top = globalThis.window
  http.defaults.adapter = async config => {
    requests.push(config.method)
    if (respond) return respond(config)
    return { status: 200, data: { code: 0, data: [{ id: '2', name: '测试机', status: 'ACTIVE', source: null }] } }
  }
  const store = createPinia()
  setActivePinia(store)
  user.currentUser = { id: '1', userName: '示例用户' }
  user.authReady = true
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/:any(.*)', component: { render: () => null } }
  ] })
  await router.push('/desktop/' + key)
  const root = node('root')
  const app = renderer.createApp({ render: () => h(pages.get(key)) })
  app.use(store)
  app.use(router)
  await entry.startDesktop({ router })
  app.mount(root)
  await flush()
  let mounted = true
  function leave() {
    if (mounted) app.unmount()
    mounted = false
  }
  t.after(() => {
    leave()
    entry.pairing.dispose()
    entry.link.dispose()
    delete globalThis.Document
    delete globalThis.window
    disposePinia(store)
  })
  function find(text) {
    return nodes(root).find(n => n.tag === 'button' && (n.content.trim() === text || n.props['aria-label'] === text))
  }
  async function click(text) {
    const target = find(text)
    if (!target || target.props.disabled) throw Error('未找到可操作按钮 ' + text)
    target.props.onClick({ currentTarget: target })
    await flush()
  }
  return { root, messages, requests, link: entry.link, user, hello, push, find, click, leave }
}
