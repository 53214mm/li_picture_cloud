import assert from 'node:assert/strict'
import { Buffer } from 'node:buffer'
import { readFile } from 'node:fs/promises'
import { URL } from 'node:url'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, nextTick, reactive } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { after, before } from 'node:test'

const hostTypes = ['Document', 'ShadowRoot'].filter(key => !globalThis[key])
before(() => { for (const key of hostTypes) globalThis[key] = class {} })
after(() => { for (const key of hostTypes) delete globalThis[key] })

// Mount the compiled production views, SpaceCard, and AiAgentPanel, with real
// Vue directives, router links and grouping/format helpers. Only API, store and
// browser-storage/network boundaries are replaced; this is not browser QA.
const moduleUrl = source => `data:text/javascript;base64,${Buffer.from(source).toString('base64')}`
const sourceUrl = path => new URL(`../../src/${path}`, import.meta.url).href
const apiNames = ['listSpaceVOByPage', 'listMyTeamSpaces', 'getWorkspaceSummary', 'getSpaceVOById',
  'getMySpacePermissions', 'editSpace', 'updateSpace', 'deleteSpace', 'uploadPicture', 'uploadDocument',
  'post', 'useUserStore', 'useDesktopSession']
const writeNames = new Set(['editSpace', 'updateSpace', 'deleteSpace', 'uploadPicture', 'uploadDocument', 'post', 'fetch', 'EventSource'])
let fixtureSequence = 0

async function compileComponent(path, overrides) {
  const boundaryUrl = moduleUrl(`
    export const fixture = ${++fixtureSequence};
    export const handlers = {};
    export const calls = [];
    ${apiNames.map(name => `export function ${name}(...args) {
      calls.push({ name: '${name}', args });
      if (!handlers['${name}']) throw new Error('Unexpected API call: ${name}');
      return handlers['${name}'](...args);
    }`).join('\n')}
    const saved = new Map();
    export const storage = {
      getItem: key => saved.get(key) || null,
      setItem: (key, value) => saved.set(key, value),
      removeItem: key => saved.delete(key)
    };
    export function fetch(...args) { calls.push({ name: 'fetch', args }); return handlers.fetch(...args); }
    export function EventSource(...args) { calls.push({ name: 'EventSource', args }); return handlers.stream(...args); }
    export function confirm(...args) { calls.push({ name: 'confirm', args }); return true; }
    export function alert(...args) { calls.push({ name: 'alert', args }); }
    export default { post }
  `)
  const boundary = await import(boundaryUrl)
  Object.assign(boundary.handlers, overrides)
  const aliases = {
    vue: import.meta.resolve('vue'),
    'vue-router': import.meta.resolve('vue-router'),
    marked: import.meta.resolve('marked'),
    dompurify: import.meta.resolve('dompurify'),
    '@/constants/space': sourceUrl('constants/space.js'),
    '@/utils/spaceAccess': sourceUrl('utils/spaceAccess.js')
  }
  for (const alias of ['space', 'spaceUser', 'workspace', 'picture', 'document', 'request']) aliases['@/api/' + alias] = boundaryUrl
  aliases['@/stores/user'] = boundaryUrl
  async function compile(relativePath) {
    const filename = new URL(`../../src/${relativePath}`, import.meta.url)
    const { descriptor, errors } = parse(await readFile(filename, 'utf8'), { filename: filename.pathname })
    assert.deepEqual(errors, [], `${relativePath} must parse`)
    let compiled = compileScript(descriptor, { id: `space-reads-${fixtureSequence}`, inlineTemplate: true,
      templateOptions: { compilerOptions: { hoistStatic: false } } }).content
      .replace(/from (['"])([^'"]+)\1/g, (_, _quote, specifier) => {
        if (specifier.startsWith('@/utils/')) aliases[specifier] = sourceUrl(specifier.slice(2) + '.js')
        assert.ok(aliases[specifier], `Unexpected dependency: ${specifier}`)
        return `from ${JSON.stringify(aliases[specifier])}`
      })
    if (relativePath === 'components/AiAgentPanel.vue') {
      compiled = `import { storage as localStorage, fetch, EventSource } from ${JSON.stringify(boundaryUrl)};\n${compiled}`
    }
    if (relativePath === 'views/SpaceManageView.vue') {
      compiled = `import { confirm, alert } from ${JSON.stringify(boundaryUrl)};\n${compiled}`
    }
    return moduleUrl(compiled)
  }
  if (path === 'views/MySpaceView.vue') {
    const desktop = new URL('../../src/router/desktopRoutes.js', import.meta.url)
    const source = await readFile(desktop, 'utf8')
    aliases['@/router/desktopRoutes'] = moduleUrl(source
      .replace("from 'vue'", `from '${aliases.vue}'`)
      .replace("from '@/integrations/desktopSession'", `from '${boundaryUrl}'`))
    aliases['@/integrations/desktopSession'] = boundaryUrl
    const workspace = await readFile(new URL('../../src/composables/useMyWorkspace.js', import.meta.url), 'utf8')
    aliases['@/composables/useMyWorkspace'] = moduleUrl(workspace.replace(/from '([^']+)'/g, (_, name) =>
      `from '${aliases[name] || sourceUrl(name.slice(2) + '.js')}'`))
    for (const image of ['home', 'neutral']) {
      aliases[`@/assets/companion/lingye/adult-${image}-v1.webp`] = moduleUrl(`export default '${image}'`)
    }
    aliases['./SpaceIcon.vue'] = aliases['@/components/space/SpaceIcon.vue'] = await compile('components/space/SpaceIcon.vue')
    aliases['@/components/ImageEditModal.vue'] = aliases['@/components/space/SpaceMediaDialog.vue'] =
      moduleUrl('export default { inheritAttrs: false, render() { return null } }')
    for (const name of ['SpaceFolder', 'SpaceCard', 'WorkspaceGuide', 'SpaceUploadPanel', 'WorkspaceFirstUpload']) {
      const file = 'components/space/' + name + '.vue'
      aliases['@/' + file] = await compile(file)
    }
    aliases['@/components/AiAgentPanel.vue'] = await compile('components/AiAgentPanel.vue')
  }
  return { component: (await import(await compile(path))).default, ...boundary }
}

function hostNode(tag, content = '') {
  const listeners = new Map()
  return {
    tag, tagName: tag.toUpperCase(), text: content, props: {}, children: [], parent: null,
    value: '', checked: false, selected: false, selectedIndex: -1,
    get textContent() { return this.tag === '#comment' ? '' : this.text + this.children.map(child => child.textContent).join('') },
    get options() { return descendants(this).filter(node => node.tag === 'option') },
    getRootNode() { return this.parent?.getRootNode() || this },
    addEventListener(name, listener) {
      if (!listeners.has(name)) listeners.set(name, [])
      listeners.get(name).push(listener)
    },
    removeEventListener(name, listener) { listeners.set(name, (listeners.get(name) || []).filter(item => item !== listener)) },
    click() { this.clicks = (this.clicks || 0) + 1 },
    dispatch(name) { for (const listener of listeners.get(name) || []) listener({ target: this }) },
    focus() { this.focused = true }
  }
}
const renderer = createRenderer({
  createElement: tag => hostNode(tag),
  createText: content => hostNode('#text', content),
  createComment: content => hostNode('#comment', content),
  setText(node, content) { node.text = content },
  setElementText(node, content) { node.text = content; node.children = [] },
  patchProp(node, key, _previous, value) {
    node.props[key] = value
    if (key === 'value') { node.value = value; node._value = value }
    else if (['checked', 'selected', 'type', 'multiple'].includes(key)) node[key] = value
  },
  insert(node, parent, anchor) {
    if (node.parent) node.parent.children = node.parent.children.filter(child => child !== node)
    node.parent = parent
    const index = parent.children.indexOf(anchor)
    if (index < 0) parent.children.push(node)
    else parent.children.splice(index, 0, node)
  },
  remove(node) {
    if (node.parent) node.parent.children = node.parent.children.filter(child => child !== node)
    node.parent = null
  },
  parentNode: node => node.parent,
  nextSibling(node) { return node.parent?.children[node.parent.children.indexOf(node) + 1] || null }
})
function descendants(node) { return [node, ...node.children.flatMap(descendants)] }
function text(node) { return node.textContent.replace(/\s+/g, ' ').trim() }
function byId(root, id) { return descendants(root).find(node => node.props['data-testid'] === id) }
function byClass(root, name) { return descendants(root).find(node => String(node.props.class || '').split(' ').includes(name)) }
function button(root, label) {
  const found = descendants(root).find(node => node.tag === 'button' && text(node) === label)
  assert.ok(found, `Button must be rendered: ${label}`)
  return found
}
function card(root, name) {
  const found = descendants(root).find(node => String(node.props.class || '').split(' ').includes('space-card') && text(node).includes(name))
  assert.ok(found, `Space card must be rendered: ${name}`)
  return found
}
function alerts(root) { return descendants(root).filter(node => node.props.role === 'alert').map(text) }
function calls(fixture, name) { return fixture.calls.filter(call => call.name === name) }
function assertNoWrites(fixture) {
  assert.deepEqual(fixture.calls.filter(call => writeNames.has(call.name)), [], 'Loading/retry/refresh must not mutate data or start AI requests')
}
function assertSameNode(actual, expected) { assert.equal(actual === expected, true, 'Refresh must retain the rendered node, not remount it') }
async function flush() { for (let i = 0; i < 8; i++) await nextTick() }
async function click(node) {
  assert.notEqual(node.props.disabled, true, 'Do not bypass an actual disabled control')
  const result = node.props.onClick({ preventDefault() {}, stopPropagation() {}, button: 0 })
  await flush()
  await result
  await flush()
}
async function openCard(fixture, node) {
  const navigation = new Promise(resolve => {
    const remove = fixture.router.afterEach(() => { remove(); resolve() })
  })
  await click(descendants(node).find(n => n.tag === 'a'))
  await navigation
  await flush()
}

function deferred() {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
async function mount(t, path, overrides = {}, store = reactive({ currentUser: { id: '42' }, isLoggedIn: true, isAdmin: false }), extra = []) {
  if (!('authReady' in store)) store.authReady = true
  const session = reactive({ sessionKey: Symbol() })
  const fixture = await compileComponent(path, {
    listSpaceVOByPage: async () => page(),
    listMyTeamSpaces: async () => [],
    useUserStore: () => store,
    useDesktopSession: () => session,
    getWorkspaceSummary: async () => ({ complete: false, spaces: [] }),
    ...overrides
  })
  const root = hostNode('root')
  const router = createRouter({ history: createMemoryHistory(), routes: [...extra, { path: '/:pathMatch(.*)*', component: { render: () => null } }] })
  await router.push(path.includes('MySpace') ? '/space/my' : '/space')
  const app = renderer.createApp(fixture.component)
  app.use(router)
  app.mount(root)
  let mounted = true
  const unmount = () => { if (mounted) { app.unmount(); mounted = false } }
  t.after(unmount)
  return { ...fixture, root, store, session, router, unmount }
}

function page(...records) {
  return { current: 1, size: 20, total: records.length, records }
}

function row(space, group = 'owned', canUpload = true, counts = {}) {
  return { spaceId: space.id, group, canUpload, originals: 0, ready: 0, preparing: 0, failed: 0, unclassified: 0, ...counts }
}

function summary(...spaces) {
  return { complete: true, recallEnabled: true, spaces }
}

export {
  alerts, assertNoWrites, assertSameNode, button, byClass, byId, calls, card, click, deferred,
  descendants, flush, mount, openCard, page, row, summary, text, writeNames
}
