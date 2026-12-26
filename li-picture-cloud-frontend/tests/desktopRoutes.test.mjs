import console from 'node:console'
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { URL } from 'node:url'
import { Buffer } from 'node:buffer'
import { loginDestination, routeAccess } from '../src/utils/shellAccess.js'

const moduleUrl = source => 'data:text/javascript;base64,' + Buffer.from(source).toString('base64')
const read = path => readFile(new URL('../src/' + path, import.meta.url), 'utf8')
const extension = await read('router/desktopRoutes.js')
const extraUrl = moduleUrl(extension
  .replace("from 'vue'", `from '${import.meta.resolve('vue')}'`)
  .replace("from '@/integrations/desktopSession'", `from '${moduleUrl('export const useDesktopSession = () => ({})')}'`))
const { buildDesktopRoutes, desktopLinks } = await import(extraUrl)
const keys = ['devices', 'folders', 'download']
const descriptions = keys.map(key => ({ key, load: async () => ({ render: () => null }),
  meta: { requiresAuth: false }, alias: '/unsafe', redirect: '/login' }))

// Keep the real route table, registration order and both navigation guards.
async function install(companion, enabled) {
  const context = moduleUrl(`
    export const COMPANION_UI_ENABLED = ${companion}
    export const desktopRoutes = []
    export const user = { ensureCurrentUser: async () => {} }
    export const useUserStore = () => user
    export const siteNavigationIntent = () => {}
    export default { render: () => null }
  `)
  const { desktopRoutes, user } = await import(context)
  desktopRoutes.splice(0, desktopRoutes.length, ...(enabled ? descriptions : []))
  user.isLoggedIn = false
  const aliases = {
    'vue-router': import.meta.resolve('vue-router'),
    '@/constants/shell': new URL('../src/constants/shell.js', import.meta.url).href,
    '@/router/desktopRoutes': extraUrl
  }
  const source = (await read('router/index.js'))
    .replaceAll('createWebHistory', 'createMemoryHistory')
    .replace(/from '([^']+)'/g, (_, name) => "from '" + (aliases[name] || context) + "'")
    .replace(/import\('[^']+\.vue'\)/g, "import('" + context + "')")
  const { default: router } = await import(moduleUrl(source + '\n// enabled=' + enabled))
  return { router, user }
}

for (const companion of [false, true]) {
  test('最终路由与完整登录返跳，伙伴开关 ' + companion, async () => {
    const { router: web } = await install(companion, false)
    const { router, user } = await install(companion, true)
    assert.equal(router.hasRoute('companion'), companion)
    for (const key of keys) {
      const path = '/desktop/' + key
      assert.equal(web.resolve(path).name, 'unavailable')
      const route = router.resolve(path)
      assert.equal(route.name, 'desktop-' + key)
      assert.equal(router.resolve({ name: route.name }).path, path)
      assert.equal(route.meta.requiresAuth, true)
      assert.equal(route.meta.layout, 'app')
      assert.equal(routeAccess(route.meta, { authBootstrapError: true }), 'auth-error')
    }
    const records = router.getRoutes()
    assert.equal(records.length, web.getRoutes().length + 3)
    assert.equal(router.resolve('/desktop/download').meta.title, 'Windows 桌面端')
    assert.deepEqual(desktopLinks(router, { canManageDevices: true, canUseLocal: true }).map(p => p.key),
      ['devices', 'folders'])
    assert.deepEqual(desktopLinks(router, { canManageDevices: true }).map(p => p.key), ['devices'])
    assert.deepEqual(desktopLinks(web, { canManageDevices: true, canUseLocal: true }), [])
    assert.equal(new Set(records.map(r => r.name)).size, records.length)
    assert.equal(new Set(records.map(r => r.path.toLowerCase())).size, records.length)
    for (const r of web.getRoutes()) assert.deepEqual(router.resolve({ name: r.name, params:
      r.path.includes(':id') ? { id: 5 } : {} }).meta, r.meta)
    assert.equal(router.resolve('/unsafe').name, 'unavailable')
    assert.equal(router.resolve('/picture/501').meta.layout, 'adaptive')
    assert.equal(router.resolve('/admin/users').meta.requiresAdmin, true)
    for (const path of ['/desktop/devices?mode=1&n=2#tab', '/desktop/folders', '/desktop/download?from=devices&v=2#win', '/space/my', '/recall',
      '/document/901?page=4', '/document/901/read?block=7&at=0&len=2',
      '/document/901/read?block=8&at=-3&len=6', '/document/901/read?block=9']) {
      user.isLoggedIn = false
      await router.push(path)
      const login = router.resolve(router.currentRoute.value.fullPath)
      assert.equal(login.name, 'login')
      assert.equal(login.query.redirect, path)
      user.isLoggedIn = true
      await router.push(loginDestination(login.query.redirect, router.resolve))
      assert.equal(router.currentRoute.value.fullPath, path)
    }
    for (const invalid of ['https://example.com', '//example.com', '/%2fexample', '/%5cexample', '/login', '/missing']) {
      assert.equal(loginDestination(invalid, router.resolve), '/space/my')
    }
  })
}

test('无效描述或路由冲突整批拒绝，不改已有路由', t => {
  const log = t.mock.method(console, 'error', () => {})
  for (const [existing, batch] of [
    [[], {}], [[], [...descriptions, descriptions[0]]], [[], [...descriptions, null]],
    [[], [{ key: 'folders', load: 1 }]], [[], [{ ...descriptions[0], key: 'unknown' }]],
    [[{ name: 'desktop-devices', path: '/' }], descriptions],
    [[{ name: 'other', path: '/DESKTOP/Folders/' }], descriptions],
    [[{ name: 'other', path: '/desktop/DOWNLOAD/' }], descriptions]
  ]) {
    const before = globalThis.structuredClone(existing)
    assert.deepEqual(buildDesktopRoutes(existing, batch), [])
    assert.deepEqual(existing, before)
  }
  assert.equal(log.mock.calls.length, 8)
})
