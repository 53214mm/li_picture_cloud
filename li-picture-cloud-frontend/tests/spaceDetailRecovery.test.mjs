import test from 'node:test'
import assert from 'node:assert/strict'
import { Buffer, File } from 'node:buffer'
import { readFile } from 'node:fs/promises'
import { URL } from 'node:url'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createRenderer, h, nextTick } from 'vue'

// Mount the production views and PictureList with their actual templates,
// lifecycle hooks, directives and handlers. Only API/router/store boundaries
// and unrelated modal components are substituted; no production logic is copied.
const moduleUrl = source => `data:text/javascript;base64,${Buffer.from(source).toString('base64')}`
const sourceUrl = path => new URL(`../src/${path}`, import.meta.url).href
const detailPath = 'views/SpaceDetailView.vue'
const spaceId = '9223372036854775806'
const otherSpaceId = '9223372036854775805'
const pictureId = '9223372036854775804'
const otherPictureId = '9223372036854775803'
const apiNames = [
  'getSpaceVOById', 'addSpace', 'listSpaceLevel', 'getMySpacePermissions', 'listMyTeamSpaces',
  'listSpaceUsers', 'editSpaceUser', 'addSpaceUser', 'deleteSpaceUser',
  'listDocuments', 'deleteDocument', 'retryDocumentRecall',
  'listPictureVOByPage', 'getPictureTagCategory', 'editPictureByBatch',
  'editPicture', 'deletePicture', 'uploadPicture', 'post', 'getWorkspaceSummary', 'uploadDocument', 'listCompanionFeedRuns', 'retryPictureRecall'
]
const writeNames = new Set(['addSpace', 'editPictureByBatch', 'editPicture', 'deletePicture', 'uploadPicture', 'post', 'uploadDocument', 'retryPictureRecall',
  'editSpaceUser', 'addSpaceUser', 'deleteSpaceUser', 'deleteDocument', 'retryDocumentRecall'])
const viewPermissions = ['picture:view']
const editPermissions = ['picture:view', 'picture:edit', 'picture:upload', 'picture:delete']
const savedPicture = { id: pictureId, name: '保留的图片名称', url: '/saved-picture.webp' }
const savedSpace = {
  id: spaceId, spaceName: '原有空间名称', spaceType: 0, spaceLevel: 0,
  userId: '42', totalCount: 1, maxCount: 100, totalSize: 1200, maxSize: 100000
}

let sequence = 0

// Vue's real text v-model checks these host classes when it changes a value.
// They are deliberately not a browser/document implementation.
const originalDocument = Object.getOwnPropertyDescriptor(globalThis, 'Document')
const originalShadowRoot = Object.getOwnPropertyDescriptor(globalThis, 'ShadowRoot')
const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window')
test.before(() => {
  if (!globalThis.Document) globalThis.Document = class Document {}
  if (!globalThis.ShadowRoot) globalThis.ShadowRoot = class ShadowRoot {}
  if (!globalThis.window) globalThis.window = { scrollTo() {} }
})
test.after(() => {
  if (originalDocument) Object.defineProperty(globalThis, 'Document', originalDocument)
  else delete globalThis.Document
  if (originalShadowRoot) Object.defineProperty(globalThis, 'ShadowRoot', originalShadowRoot)
  else delete globalThis.ShadowRoot
  if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow)
  else delete globalThis.window
})

async function compileFixture(path, overrides = {}, routeId = spaceId) {
  const fixtureNumber = ++sequence
  const boundaryUrl = moduleUrl(`
    import { reactive } from ${JSON.stringify(import.meta.resolve('vue'))};
    export const fixtureNumber = ${fixtureNumber};
    export const handlers = {};
    export const calls = [];
    export const route = reactive({ name: 'space-detail', query: {}, params: { id: ${JSON.stringify(routeId)} } });
    export const router = { push: (...args) => calls.push({ name: 'push', args }),
      replace: async (...args) => calls.push({ name: 'replace', args }) };
    export const userStore = reactive({ currentUser: { id: '42' }, isLoggedIn: true, isAdmin: true,
      ensureCurrentUser: async () => ({ id: '42' }) });
    export const useRoute = () => route;
    export const useRouter = () => router;
    export const useUserStore = () => userStore;
    export const useCompanionInteractionStore = () => ({ startDrag() {}, cancelDrag() {} });
    ${apiNames.map(name => `export function ${name}(...args) {
      calls.push({ name: '${name}', args });
      if (!handlers['${name}']) throw new Error('Unexpected API call: ${name}');
      return handlers['${name}'](...args);
    }`).join('\n')}
    export default { post };
  `)
  const boundary = await import(boundaryUrl)
  Object.assign(boundary.handlers, {
    getSpaceVOById: async id => ({ ...savedSpace, id }),
    listSpaceLevel: async () => [],
    getMySpacePermissions: async () => viewPermissions,
    listMyTeamSpaces: async () => [],
    listPictureVOByPage: async () => ({ records: [], total: 0 }),
    getWorkspaceSummary: async () => ({ complete: false, spaces: [] }),
    getPictureTagCategory: async () => ({ categoryList: ['风景', '建筑'] }),
    listCompanionFeedRuns: async () => ({ records: [], total: 0 }),
    ...overrides
  })
  const stubUrl = moduleUrl(`export default { name: 'ModalBoundary', inheritAttrs: false, render() { return null; } };`)
  const shareStubUrl = moduleUrl(`
    import { h } from ${JSON.stringify(import.meta.resolve('vue'))};
    export default {
      name: 'ShareModalBoundary', inheritAttrs: false,
      props: ['visible', 'pictureId', 'title', 'imageUrl', 'thumbnailUrl'],
      emits: ['close'],
      setup(props, { emit }) {
        return () => h('share-boundary', { ...props }, props.visible
          ? [h('button', { onClick: () => emit('close') }, '关闭分享')]
          : []);
      }
    };
  `)
  async function compile(path) {
    const filename = new URL(`../src/${path}`, import.meta.url)
    const { descriptor, errors } = parse(await readFile(filename, 'utf8'), { filename: filename.pathname })
    assert.deepEqual(errors, [], `${path} must parse`)
    const aliases = {
      vue: import.meta.resolve('vue'),
      'vue-router': boundaryUrl,
      '@/components/ShareModal.vue': shareStubUrl,
      '@/components/space/SpaceMediaDialog.vue': moduleUrl(`export default {
        inheritAttrs: false, setup(_, { slots }) { return () => slots.default() }
      }`),
      '@/components/space/SpaceIcon.vue': stubUrl,
      '@/components/space/SpaceFolder.vue': stubUrl,
      '@/components/ImageEditModal.vue': stubUrl,
      '@/components/space/SpaceDocumentPanel.vue': stubUrl,
      '@/components/space/SpaceMemberPanel.vue': stubUrl
    }
    if (path === detailPath) {
      aliases['@/components/PictureList.vue'] = await compile('components/PictureList.vue')
      if (overrides.listSpaceUsers) aliases['@/components/space/SpaceMemberPanel.vue'] = await compile('components/space/SpaceMemberPanel.vue')
      if (overrides.listDocuments) aliases['@/components/space/SpaceDocumentPanel.vue'] = await compile('components/space/SpaceDocumentPanel.vue')
    }
    if (descriptor.scriptSetup.content.includes('@/components/space/SpaceUploadPanel.vue')) {
      aliases['@/components/space/SpaceUploadPanel.vue'] = await compile('components/space/SpaceUploadPanel.vue')
    }
    const content = compileScript(descriptor, {
      id: `space-recovery-${fixtureNumber}`, inlineTemplate: true,
      // Keep static markup as ordinary nodes for this non-browser renderer.
      templateOptions: { compilerOptions: { hoistStatic: false } }
    }).content
      .replace(/from (['"])([^'"]+)\1/g, (_, _quote, specifier) => {
        const resolved = aliases[specifier]
          || (/^@\/(api|stores)\//.test(specifier) ? boundaryUrl : null)
          || (/^@\/(utils|constants)\//.test(specifier) ? sourceUrl(`${specifier.slice(2)}.js`) : null)
        assert.ok(resolved, `Unexpected dependency: ${specifier}`)
        return `from ${JSON.stringify(resolved)}`
      })
    return moduleUrl(content)
  }
  return { component: (await import(await compile(path))).default, ...boundary }
}

function hostNode(tag, text = '') {
  const listeners = new Map()
  return {
    tag, tagName: tag.toUpperCase(), text, props: {}, children: [], parent: null,
    showModal() { this.open = true },
    close() { this.open = false },
    value: '', checked: false, selected: false, selectedIndex: -1,
    get textContent() {
      return this.tag === '#comment' ? '' : this.text + this.children.map(child => child.textContent).join('')
    },
    get options() { return descendants(this).filter(node => node.tag === 'option') },
    getRootNode() { return this.parent?.getRootNode() || this },
    addEventListener(name, listener) {
      if (!listeners.has(name)) listeners.set(name, [])
      listeners.get(name).push(listener)
    },
    removeEventListener(name, listener) {
      listeners.set(name, (listeners.get(name) || []).filter(item => item !== listener))
    },
    dispatch(name) { for (const listener of listeners.get(name) || []) listener({ target: this }) }
  }
}
const renderer = createRenderer({
  createElement: tag => hostNode(tag),
  createText: text => hostNode('#text', text),
  createComment: text => hostNode('#comment', text),
  setText(node, text) { node.text = text },
  setElementText(node, text) { node.text = text; node.children = [] },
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
function hasClass(node, name) { return String(node.props.class || '').split(/\s+/).includes(name) }
function findClass(root, name) { return descendants(root).find(node => hasClass(node, name)) }
function findButton(root, label) { return descendants(root).find(node => node.tag === 'button' && text(node) === label) }
function button(root, label) {
  const node = findButton(root, label)
  assert.ok(node, `Button must be rendered: ${label}; got ${text(root)}`)
  return node
}
function input(root, label) {
  const node = descendants(root).find(node => node.tag === 'input' && (node.props['aria-label'] === label || node.props.placeholder === label))
  assert.ok(node, `Input must be rendered: ${label}`)
  return node
}
function calls(fixture, name) { return fixture.calls.filter(call => call.name === name) }
function assertNoWrites(fixture) {
  assert.deepEqual(fixture.calls.filter(call => writeNames.has(call.name)), [], 'reading and retrying must not issue a write')
}
function deferred() {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
async function flush() { for (let index = 0; index < 12; index++) await nextTick() }
function invoke(node, event, extra = {}) {
  assert.notEqual(node.props.disabled, true, 'Do not bypass the disabled UI control')
  return node.props[event]({ preventDefault() {}, stopPropagation() {}, target: node, ...extra })
}
async function click(node) { await invoke(node, 'onClick'); await flush() }
async function fill(node, value) { node.value = value; node.dispatch('input'); await flush() }
async function mount(t, path = detailPath, overrides = {}, routeId = spaceId) {
  const fixture = await compileFixture(path, overrides, routeId)
  const root = hostNode('root')
  const app = renderer.createApp(fixture.component)
  app.component('RouterLink', {
    props: ['to'],
    setup(props, { slots }) { return () => h('a', { href: props.to }, slots.default?.()) }
  })
  app.mount(root)
  let mounted = true
  const unmount = () => { if (mounted) { app.unmount(); mounted = false } }
  t.after(unmount)
  return { ...fixture, root, unmount }
}

async function selectAll(fixture) {
  await click(button(fixture.root, '批量管理'))
  const checkbox = descendants(fixture.root).find(node => node.tag === 'input' && node.props.type === 'checkbox')
  assert.ok(checkbox)
  await invoke(checkbox, 'onChange')
  await flush()
}

test('R14 batch editing preserves exact space and picture IDs above Number.MAX_SAFE_INTEGER', async t => {
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: async () => ({ records: [savedPicture, { ...savedPicture, id: otherPictureId }], total: 2 }),
    editPictureByBatch: async () => true
  })
  await flush()
  assert.equal(calls(fixture, 'getSpaceVOById')[0].args[0], spaceId)
  assert.equal(calls(fixture, 'getMySpacePermissions')[0].args[0], spaceId)
  assert.equal(calls(fixture, 'listPictureVOByPage')[0].args[0].spaceId, spaceId)
  await selectAll(fixture)
  await fill(input(fixture.root, '分类'), '风景')
  await click(button(fixture.root, '应用'))
  assert.equal(calls(fixture, 'editPictureByBatch').length, 1)
  const payload = calls(fixture, 'editPictureByBatch')[0].args[0]
  assert.equal(payload.spaceId, spaceId)
  assert.deepEqual(payload.pictureIdList, [pictureId, otherPictureId])
  assert.equal(payload.category, '风景')
  assert.equal(typeof payload.spaceId, 'string')
  assert.ok(payload.pictureIdList.every(id => typeof id === 'string'))
})

test('R14 batch selection rejects unsafe numeric and malformed picture IDs without writes', async t => {
  for (const invalidId of [Number(pictureId), '3e4', '1.5', '-7', 'bad-id']) {
    await t.test(String(invalidId), async t => {
      const fixture = await mount(t, detailPath, {
        getMySpacePermissions: async () => editPermissions,
        listPictureVOByPage: async () => ({ records: [{ ...savedPicture, id: invalidId }], total: 1 })
      })
      await flush()
      await selectAll(fixture)
      const apply = findButton(fixture.root, '应用')
      if (apply) await click(apply)
      assertNoWrites(fixture)
      assert.match(text(fixture.root), /ID|标识|编号/)
    })
  }
})

test('R14 invalid space routes cannot trigger detail, permission, picture reads or writes', async t => {
  for (const invalidId of [Number(spaceId), '1e4', '1.5', '-7', 'bad-id']) {
    await t.test(String(invalidId), async t => {
      const fixture = await mount(t, detailPath, {}, invalidId)
      await flush()
      assert.equal(calls(fixture, 'getSpaceVOById').length, 0)
      assert.equal(calls(fixture, 'getMySpacePermissions').length, 0)
      assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
      assert.match(text(fixture.root), /ID|标识|编号/)
      assertNoWrites(fixture)
    })
  }
})

test('R14 delayed detail reads show loading, and failures offer a read-only explicit retry rather than absence', async t => {
  const detail = deferred()
  const fixture = await mount(t, detailPath, { getSpaceVOById: () => detail.promise })
  assert.match(text(fixture.root), /正在加载空间/)
  assert.doesNotMatch(text(fixture.root), /未找到空间|不存在|空间暂无图片/)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 0)
  detail.reject(new Error('空间读取暂时失败'))
  await flush()
  assert.match(text(fixture.root), /空间读取暂时失败/)
  assert.ok(descendants(fixture.root).some(node => node.props.role === 'alert'))
  assert.doesNotMatch(text(fixture.root), /正在加载空间|未找到空间|不存在|空间暂无图片/)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 0)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  const retry = deferred()
  fixture.handlers.getSpaceVOById = () => retry.promise
  const retryClick = click(button(fixture.root, '重新加载空间'))
  await flush()
  assert.equal(calls(fixture, 'getSpaceVOById').length, 2)
  assert.match(text(fixture.root), /正在加载空间/)
  assert.doesNotMatch(text(fixture.root), /空间读取暂时失败/)
  retry.resolve({ ...savedSpace })
  await retryClick
  assert.match(text(fixture.root), /原有空间名称/)
  assert.match(text(fixture.root), /空间暂无图片/)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 1)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 1)
  assertNoWrites(fixture)
})

test('R14 a successful absent detail is distinct from failed or loading detail', async t => {
  const detail = deferred()
  const fixture = await mount(t, detailPath, { getSpaceVOById: () => detail.promise })
  detail.resolve(null)
  await flush()
  assert.match(text(fixture.root), /未找到空间信息/)
  assert.doesNotMatch(text(fixture.root), /正在加载空间|重新加载空间|空间暂无图片/)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 0)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  assertNoWrites(fixture)
})

test('C1 pending or failed permission hides detail, denies picture reads and writes, and retries independently of empty state', async t => {
  const permission = deferred()
  const fixture = await mount(t, detailPath, { getMySpacePermissions: () => permission.promise })
  await flush()
  assert.doesNotMatch(text(fixture.root), /原有空间名称|素材数量|100000|1\.2 KB/)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  assert.equal(findButton(fixture.root, '批量管理'), undefined)
  assert.equal(findButton(fixture.root, '上传图片'), undefined)
  permission.reject(new Error('无法读取空间权限'))
  await flush()
  assert.doesNotMatch(text(fixture.root), /原有空间名称|素材数量|1\.2 KB/)
  assert.match(text(fixture.root), /无法读取空间权限/)
  assert.doesNotMatch(text(fixture.root), /未找到空间|不存在|空间暂无图片/)
  assert.equal(findButton(fixture.root, '重新加载空间'), undefined)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  const retry = deferred()
  fixture.handlers.getMySpacePermissions = () => retry.promise
  fixture.handlers.listPictureVOByPage = async () => ({ records: [savedPicture], total: 1 })
  const retryClick = click(button(fixture.root, '重新加载空间权限'))
  await flush()
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 2)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  assert.equal(findButton(fixture.root, '批量管理'), undefined)
  retry.resolve(editPermissions)
  await retryClick
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 1)
  assert.match(text(fixture.root), /保留的图片名称/)
  assert.ok(button(fixture.root, '批量管理'))
  assert.doesNotMatch(text(fixture.root), /无法读取空间权限|空间暂无图片/)
  assertNoWrites(fixture)
})

test('R14 granted permissions without picture:view do not fabricate an empty gallery or expose mutations', async t => {
  const fixture = await mount(t, detailPath, { getMySpacePermissions: async () => [] })
  await flush()
  assert.doesNotMatch(text(fixture.root), /原有空间名称|素材数量|1\.2 KB/)
  assert.match(text(fixture.root), /权限|无权/)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  assert.equal(findClass(fixture.root, 'picture-list'), undefined)
  assert.equal(findButton(fixture.root, '批量管理'), undefined)
  assert.equal(findButton(fixture.root, '上传图片'), undefined)
  assert.doesNotMatch(text(fixture.root), /空间暂无图片/)
  assertNoWrites(fixture)
})

test('R14 first picture read separates loading and failure from genuine empty and its retry stays read-only', async t => {
  const pictures = deferred()
  const fixture = await mount(t, detailPath, { listPictureVOByPage: () => pictures.promise })
  await flush()
  const list = findClass(fixture.root, 'picture-list')
  assert.ok(list)
  assert.match(text(fixture.root), /正在加载图片/)
  assert.doesNotMatch(text(fixture.root), /空间暂无图片/)
  pictures.reject(new Error('图片服务暂时不可用'))
  await flush()
  assert.match(text(fixture.root), /图片服务暂时不可用/)
  assert.doesNotMatch(text(fixture.root), /正在加载图片|空间暂无图片/)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 1, 'failure must not automatically retry')
  const retry = deferred()
  fixture.handlers.listPictureVOByPage = () => retry.promise
  const retryClick = click(button(fixture.root, '重新加载图片'))
  await flush()
  assert.equal(findClass(fixture.root, 'picture-list') === list, true)
  assert.match(text(fixture.root), /正在加载图片/)
  assert.doesNotMatch(text(fixture.root), /图片服务暂时不可用|空间暂无图片/)
  retry.resolve({ records: [], total: 0 })
  await retryClick
  await flush()
  assert.match(text(fixture.root), /空间暂无图片/)
  assert.doesNotMatch(text(fixture.root), /正在加载图片|图片服务暂时不可用/)
  assert.equal(calls(fixture, 'getSpaceVOById').length, 1)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 1)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 2)
  assertNoWrites(fixture)
})

test('R14 picture refresh and retry preserve the actual list, controls and known picture nodes', async t => {
  const fixture = await mount(t, detailPath, {
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 })
  })
  await flush()
  const list = findClass(fixture.root, 'picture-list')
  const card = findClass(fixture.root, 'gallery-card')
  const search = input(fixture.root, '搜索图片名称或简介…')
  const refresh = deferred()
  fixture.handlers.listPictureVOByPage = () => refresh.promise
  await fill(search, '保留的搜索词')
  await click(button(fixture.root, '搜索'))
  assert.match(text(fixture.root), /正在加载图片/)
  assert.match(text(fixture.root), /保留的图片名称/)
  assert.equal(findClass(fixture.root, 'picture-list') === list, true)
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  assert.equal(input(fixture.root, '搜索图片名称或简介…') === search, true)
  refresh.reject(new Error('刷新图片暂时失败'))
  await flush()
  assert.match(text(fixture.root), /刷新图片暂时失败.*正在显示上次成功加载的图片/)
  assert.match(text(fixture.root), /保留的图片名称/)
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  const retry = deferred()
  fixture.handlers.listPictureVOByPage = () => retry.promise
  const retryClick = click(button(fixture.root, '重新加载图片'))
  await flush()
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  assert.equal(input(fixture.root, '搜索图片名称或简介…') === search, true)
  assert.equal(search.value, '保留的搜索词')
  assert.equal(calls(fixture, 'listPictureVOByPage').at(-1).args[0].searchText, '保留的搜索词')
  retry.resolve({ records: [{ ...savedPicture, name: '更新后的图片名称' }], total: 1 })
  await retryClick
  await flush()
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  assert.match(text(fixture.root), /更新后的图片名称/)
  assert.doesNotMatch(text(fixture.root), /刷新图片暂时失败|正在加载图片/)
  assertNoWrites(fixture)
})

test('R14 changing routes while detail is pending gives the latest route sole ownership', async t => {
  const oldDetail = deferred()
  const fixture = await mount(t, detailPath, {
    getSpaceVOById: id => id === spaceId ? oldDetail.promise : Promise.resolve({ ...savedSpace, id, spaceName: '新路由空间' }),
    listPictureVOByPage: async () => ({ records: [{ ...savedPicture, name: '新路由图片' }], total: 1 })
  })
  fixture.route.params.id = otherSpaceId
  await flush()
  assert.match(text(fixture.root), /新路由空间.*新路由图片/)
  oldDetail.resolve({ ...savedSpace, spaceName: '过期的空间详情' })
  await flush()
  assert.match(text(fixture.root), /新路由空间.*新路由图片/)
  assert.doesNotMatch(text(fixture.root), /过期的空间详情/)
  assert.deepEqual(calls(fixture, 'getMySpacePermissions').map(call => call.args[0]), [otherSpaceId])
  assert.deepEqual(calls(fixture, 'listPictureVOByPage').map(call => call.args[0].spaceId), [otherSpaceId])
  assertNoWrites(fixture)
})

test('R14 a stale permission grant cannot authorize picture reads after route navigation', async t => {
  const oldPermission = deferred()
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: id => id === spaceId ? oldPermission.promise : Promise.resolve([])
  })
  await flush()
  fixture.route.params.id = otherSpaceId
  await flush()
  oldPermission.resolve(editPermissions)
  await flush()
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  assert.equal(findClass(fixture.root, 'picture-list'), undefined)
  assert.equal(findButton(fixture.root, '批量管理'), undefined)
  assert.equal(findButton(fixture.root, '上传图片'), undefined)
  assertNoWrites(fixture)
})

test('R14 out-of-order picture searches ignore both stale successes and stale failures', async t => {
  for (const lateOutcome of ['resolve', 'reject']) {
    await t.test(lateOutcome, async t => {
      const oldSearch = deferred(), newSearch = deferred()
      const fixture = await mount(t, detailPath, {
        listPictureVOByPage: query => query.searchText === '旧搜索' ? oldSearch.promise
          : query.searchText === '新搜索' ? newSearch.promise
            : Promise.resolve({ records: [savedPicture], total: 1 })
      })
      await flush()
      const search = input(fixture.root, '搜索图片名称或简介…')
      await fill(search, '旧搜索')
      await click(button(fixture.root, '搜索'))
      await fill(search, '新搜索')
      await click(button(fixture.root, '搜索'))
      newSearch.resolve({ records: [{ ...savedPicture, id: otherPictureId, name: '最新搜索结果' }], total: 1 })
      await flush()
      if (lateOutcome === 'resolve') oldSearch.resolve({ records: [{ ...savedPicture, name: '过期搜索结果' }], total: 1 })
      else oldSearch.reject(new Error('过期搜索错误'))
      await flush()
      assert.match(text(fixture.root), /最新搜索结果/)
      assert.doesNotMatch(text(fixture.root), /过期搜索|正在加载图片/)
      assertNoWrites(fixture)
    })
  }
})

test('R14 an old route picture response cannot repopulate a new route', async t => {
  const oldPictures = deferred()
  const fixture = await mount(t, detailPath, {
    getSpaceVOById: async id => ({ ...savedSpace, id, spaceName: id === spaceId ? '旧空间' : '新空间' }),
    listPictureVOByPage: query => query.spaceId === spaceId ? oldPictures.promise
      : Promise.resolve({ records: [{ ...savedPicture, name: '新空间图片' }], total: 1 })
  })
  await flush()
  fixture.route.params.id = otherSpaceId
  await flush()
  oldPictures.resolve({ records: [{ ...savedPicture, name: '旧空间图片' }], total: 1 })
  await flush()
  assert.match(text(fixture.root), /新空间.*新空间图片/)
  assert.doesNotMatch(text(fixture.root), /旧空间图片/)
  assertNoWrites(fixture)
})

test('R14 an account change clears old authorization and prevents pending reads from repopulating the view', async t => {
  const oldPictures = deferred()
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: () => oldPictures.promise
  })
  await flush()
  assert.ok(button(fixture.root, '批量管理'))
  fixture.userStore.currentUser = null
  await flush()
  oldPictures.resolve({ records: [savedPicture], total: 1 })
  await flush()
  assert.equal(findClass(fixture.root, 'picture-list'), undefined)
  assert.equal(findButton(fixture.root, '批量管理'), undefined)
  assert.doesNotMatch(text(fixture.root), /保留的图片名称/)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 1)
  assertNoWrites(fixture)
})

test('R14 unmount ignores deferred detail, permission and picture callbacks without follow-up requests', async t => {
  for (const phase of ['detail', 'permission', 'picture']) {
    await t.test(phase, async t => {
      const pending = deferred()
      const name = { detail: 'getSpaceVOById', permission: 'getMySpacePermissions', picture: 'listPictureVOByPage' }[phase]
      const fixture = await mount(t, detailPath, { [name]: () => pending.promise })
      await flush()
      const before = fixture.calls.length
      fixture.unmount()
      pending.resolve({ detail: savedSpace, permission: editPermissions, picture: { records: [savedPicture], total: 1 } }[phase])
      await flush()
      assert.equal(fixture.root.children.length, 0)
      assert.equal(fixture.calls.length, before, 'late response must not start a follow-up read')
      assertNoWrites(fixture)
    })
  }
})

test('R14 batch submit is disabled in flight and an old-route success cannot refresh the new route', async t => {
  const batch = deferred()
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 }),
    editPictureByBatch: () => batch.promise
  })
  await flush()
  await selectAll(fixture)
  const submission = click(button(fixture.root, '应用'))
  await flush()
  assert.equal(button(fixture.root, '正在应用…').props.disabled, true)
  assert.equal(calls(fixture, 'editPictureByBatch').length, 1)
  fixture.route.params.id = otherSpaceId
  await flush()
  const before = calls(fixture, 'listPictureVOByPage').length
  batch.resolve(true)
  await submission
  assert.equal(calls(fixture, 'listPictureVOByPage').length, before)
  assert.equal(findButton(fixture.root, '应用'), undefined)
  assert.ok(button(fixture.root, '批量管理'))
})

test('R14 safe integer IDs remain backward-compatible but batch transport uses canonical strings', async t => {
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: async () => ({ records: [{ ...savedPicture, id: 17 }, savedPicture], total: 2 }),
    editPictureByBatch: async () => true
  }, 41)
  await flush()
  await selectAll(fixture)
  await click(button(fixture.root, '应用'))
  assert.equal(calls(fixture, 'getSpaceVOById')[0].args[0], '41')
  const payload = calls(fixture, 'editPictureByBatch')[0].args[0]
  assert.equal(payload.spaceId, '41')
  assert.deepEqual(payload.pictureIdList, ['17', pictureId])
})

test('R14 individual picture toggles preserve exact distinct neighboring long IDs', async t => {
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: async () => ({ records: [savedPicture, { ...savedPicture, id: otherPictureId }], total: 2 }),
    editPictureByBatch: async () => true
  })
  await flush()
  await click(button(fixture.root, '批量管理'))
  const cardChecks = descendants(fixture.root).filter(node => hasClass(node, 'card-check'))
  const first = descendants(cardChecks[0]).find(node => node.tag === 'input')
  const second = descendants(cardChecks[1]).find(node => node.tag === 'input')
  await invoke(first, 'onChange')
  await flush()
  assert.equal(first.props.checked, true)
  assert.equal(second.props.checked, false)
  await invoke(second, 'onChange')
  await invoke(first, 'onChange')
  await flush()
  assert.equal(first.props.checked, false)
  assert.equal(second.props.checked, true)
  await click(button(fixture.root, '应用'))
  assert.deepEqual(calls(fixture, 'editPictureByBatch')[0].args[0].pictureIdList, [otherPictureId])
})

test('R14 a pending or failed page change retains the last successful page and retries the requested page', async t => {
  const fixture = await mount(t, detailPath, {
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 25 })
  })
  await flush()
  const card = findClass(fixture.root, 'gallery-card')
  assert.match(text(findClass(fixture.root, 'pagination')), /第 1 \/ 3 页/)
  const pageTwo = deferred()
  fixture.handlers.listPictureVOByPage = () => pageTwo.promise
  await click(button(fixture.root, '下一页'))
  assert.equal(calls(fixture, 'listPictureVOByPage').at(-1).args[0].current, 2)
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  assert.match(text(findClass(fixture.root, 'pagination')), /第 1 \/ 3 页/)
  assert.match(text(fixture.root), /第 2 页尚未加载，当前显示第 1 页/)
  pageTwo.reject(new Error('第二页读取失败'))
  await flush()
  assert.match(text(fixture.root), /第二页读取失败/)
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  assert.match(text(findClass(fixture.root, 'pagination')), /第 1 \/ 3 页/)
  assert.match(text(fixture.root), /第 2 页尚未加载，当前显示第 1 页/)
  const retry = deferred()
  fixture.handlers.listPictureVOByPage = () => retry.promise
  await click(button(fixture.root, '重新加载图片'))
  assert.equal(calls(fixture, 'listPictureVOByPage').at(-1).args[0].current, 2)
  assert.equal(findClass(fixture.root, 'gallery-card') === card, true)
  assert.match(text(findClass(fixture.root, 'pagination')), /第 1 \/ 3 页/)
  retry.resolve({ records: [{ ...savedPicture, id: otherPictureId, name: '第二页图片' }], total: 25 })
  await flush()
  assert.match(text(findClass(fixture.root, 'pagination')), /第 2 \/ 3 页/)
  assert.match(text(fixture.root), /第二页图片/)
  assert.doesNotMatch(text(fixture.root), /第二页读取失败|尚未加载|保留的图片名称/)
  assertNoWrites(fixture)
})

test('R14 searches and filters request page one without relabeling retained page-two records', async t => {
  for (const control of ['search', 'filter']) {
    await t.test(control, async t => {
      const fixture = await mount(t, detailPath, {
        listPictureVOByPage: async query => ({
          records: [{ ...savedPicture, name: query.current === 2 ? '第二页原有图片' : '第一页原有图片' }], total: 25
        })
      })
      await flush()
      await click(button(fixture.root, '下一页'))
      assert.match(text(findClass(fixture.root, 'pagination')), /第 2 \/ 3 页/)
      const retained = findClass(fixture.root, 'gallery-card')
      const firstPage = deferred()
      fixture.handlers.listPictureVOByPage = () => firstPage.promise
      if (control === 'search') {
        await fill(input(fixture.root, '搜索图片名称或简介…'), '新的搜索条件')
        await click(button(fixture.root, '搜索'))
      } else {
        const category = descendants(fixture.root).find(node => node.tag === 'select' && node.options.some(option => option.value === '风景'))
        assert.ok(category)
        category.value = '风景'
        for (const option of category.options) option.selected = option.value === '风景'
        category.dispatch('change')
        await invoke(category, 'onChange')
        await flush()
      }
      const requested = calls(fixture, 'listPictureVOByPage').at(-1).args[0]
      assert.equal(requested.current, 1)
      if (control === 'search') assert.equal(requested.searchText, '新的搜索条件')
      else assert.equal(requested.category, '风景')
      assert.equal(findClass(fixture.root, 'gallery-card') === retained, true)
      assert.match(text(fixture.root), /第二页原有图片/)
      assert.match(text(findClass(fixture.root, 'pagination')), /第 2 \/ 3 页/)
      assert.match(text(fixture.root), /第 1 页尚未加载，当前显示第 2 页/)
      firstPage.reject(new Error('第一页条件读取失败'))
      await flush()
      assert.match(text(findClass(fixture.root, 'pagination')), /第 2 \/ 3 页/)
      assert.equal(findClass(fixture.root, 'gallery-card') === retained, true)
      const retry = deferred()
      fixture.handlers.listPictureVOByPage = () => retry.promise
      await click(button(fixture.root, '重新加载图片'))
      assert.deepEqual(calls(fixture, 'listPictureVOByPage').at(-1).args[0], requested)
      assert.match(text(findClass(fixture.root, 'pagination')), /第 2 \/ 3 页/)
      retry.resolve({ records: [{ ...savedPicture, id: otherPictureId, name: '第一页新条件结果' }], total: 25 })
      await flush()
      assert.match(text(findClass(fixture.root, 'pagination')), /第 1 \/ 3 页/)
      assert.match(text(fixture.root), /第一页新条件结果/)
      assert.doesNotMatch(text(fixture.root), /第二页原有图片|第一页条件读取失败|尚未加载/)
      assertNoWrites(fixture)
    })
  }
})

test('R14 route and account changes clear upload, batch, edit and share drafts before reopening', async t => {
  for (const ownership of ['route', 'account']) {
    await t.test(ownership, async t => {
      const fixture = await mount(t, detailPath, {
        getMySpacePermissions: async () => editPermissions,
        listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 }),
        post: async () => { throw Object.assign(new Error('旧上传错误'), { code: 40000 }) },
        editPicture: async () => { throw new Error('旧编辑错误') },
        editPictureByBatch: async () => true
      })
      await flush()
      await click(button(fixture.root, '上传图片'))
      await click(button(fixture.root, 'URL 上传'))
      await fill(input(fixture.root, 'https://example.com/image.jpg'), 'https://example.com/old-private-draft.jpg')
      await fill(input(fixture.root, '图片名称（可选）'), '旧上传名称草稿')
      await click(button(fixture.root, '上传到空间'))
      assert.match(text(fixture.root), /旧上传错误/)
      await selectAll(fixture)
      await fill(input(fixture.root, '分类'), '旧批量分类')
      await fill(input(fixture.root, '标签（逗号分隔）'), '旧批量标签一, 旧批量标签二')
      await fill(input(fixture.root, '命名规则（图片{序号}）'), '旧批量名称{序号}')
      await click(button(fixture.root, '退出批量'))
      const shareButton = descendants(fixture.root).find(node => node.tag === 'button' && node.props.title === '分享')
      assert.equal(descendants(fixture.root).some(node => node.tag === 'share-boundary'), false, 'no share without a selected picture')
      await click(shareButton)
      let share = descendants(fixture.root).find(node => node.tag === 'share-boundary')
      assert.equal(share.props.pictureId, pictureId)
      assert.equal(share.props.visible, true)
      await click(button(fixture.root, '关闭分享'))
      assert.equal(share.props.visible, false)
      assert.equal(share.props.pictureId, pictureId, 'closing the old modal keeps a draft that ownership change must clear')
      const editButton = descendants(fixture.root).find(node => node.tag === 'button' && node.props.title === '编辑')
      await click(editButton)
      const oldDialog = findClass(fixture.root, 'modal-card')
      const oldFields = descendants(oldDialog).filter(node => node.tag === 'input')
      await fill(oldFields[0], '旧编辑名称草稿')
      await fill(descendants(oldDialog).find(node => node.tag === 'textarea'), '旧编辑简介草稿')
      await fill(oldFields[1], '旧编辑标签草稿')
      await click(button(oldDialog, '保存'))
      assert.match(text(fixture.root), /旧编辑错误/)
      fixture.handlers.listPictureVOByPage = async () => ({
        records: [{ id: otherPictureId, name: '新归属图片', url: '/new-owner.webp' }], total: 1
      })
      fixture.handlers.editPicture = async () => true
      if (ownership === 'route') fixture.route.params.id = otherSpaceId
      // 同一个私有空间，只有平台管理员可作为另一个账号重新打开编辑入口。
      else fixture.userStore.currentUser = { id: '43', userRole: 'admin' }
      await flush()
      assert.equal(findClass(fixture.root, 'upload-panel'), undefined)
      assert.equal(findClass(fixture.root, 'batch-toolbar'), undefined)
      assert.equal(findClass(fixture.root, 'modal-card'), undefined)
      assert.doesNotMatch(text(fixture.root), /旧上传错误|旧编辑错误|旧编辑名称草稿|旧批量/)
      assert.equal(descendants(fixture.root).some(node => node.tag === 'share-boundary'), false, 'the previous draft is unmounted after ownership changes')
      await click(descendants(fixture.root).find(node => node.tag === 'button' && node.props.title === '分享'))
      share = descendants(fixture.root).find(node => node.tag === 'share-boundary')
      assert.equal(share.props.visible, true)
      assert.equal(share.props.pictureId, otherPictureId)
      assert.equal(share.props.title, '新归属图片')
      assert.equal(share.props.imageUrl, '/new-owner.webp')
      assert.equal(share.props.thumbnailUrl, undefined)
      await click(button(fixture.root, '关闭分享'))
      await click(button(fixture.root, '上传图片'))
      assert.ok(findClass(fixture.root, 'upload-drop-zone'), 'new ownership resets upload mode to file')
      assert.equal(findClass(fixture.root, 'url-row'), undefined)
      assert.equal(input(fixture.root, '图片名称（可选）').value, '')
      await click(button(fixture.root, 'URL 上传'))
      assert.equal(input(fixture.root, 'https://example.com/image.jpg').value, '')
      assert.equal(button(fixture.root, '上传到空间').props.disabled, true)
      assert.equal(calls(fixture, 'post').length, 1, 'no old URL draft may upload under the new ownership')
      await selectAll(fixture)
      for (const placeholder of ['分类', '标签（逗号分隔）', '命名规则（图片{序号}）']) {
        assert.equal(input(fixture.root, placeholder).value, '')
      }
      await click(button(fixture.root, '应用'))
      const batch = calls(fixture, 'editPictureByBatch').at(-1).args[0]
      assert.equal(batch.spaceId, ownership === 'route' ? otherSpaceId : spaceId)
      assert.deepEqual(batch.pictureIdList, [otherPictureId])
      assert.equal(batch.category, undefined)
      assert.equal(batch.tags, undefined)
      assert.equal(batch.nameRule, undefined)
      await click(button(fixture.root, '退出批量'))
      await click(descendants(fixture.root).find(node => node.tag === 'button' && node.props.title === '编辑'))
      const newDialog = findClass(fixture.root, 'modal-card')
      const newFields = descendants(newDialog).filter(node => node.tag === 'input')
      assert.equal(newFields[0].value, '新归属图片')
      assert.equal(newFields[1].value, '')
      assert.equal(descendants(newDialog).find(node => node.tag === 'textarea').value, '')
      assert.equal(descendants(newDialog).find(node => node.tag === 'select').value, '')
      assert.doesNotMatch(text(newDialog), /旧编辑错误/)
      await click(button(newDialog, '保存'))
      assert.deepEqual(calls(fixture, 'editPicture').at(-1).args[0], {
        id: otherPictureId, name: '新归属图片', introduction: undefined, category: undefined, tags: []
      })
    })
  }
})

test('C1 rejects a mismatched target and never uses another ID to read materials', async t => {
  const fixture = await mount(t, detailPath, {
    getSpaceVOById: async () => ({ ...savedSpace, id: otherSpaceId }),
    getMySpacePermissions: async () => editPermissions
  })
  await flush()
  assert.doesNotMatch(text(fixture.root), /原有空间名称|批量管理|上传图片/)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 0)
  assertNoWrites(fixture)
})

test('C1 failed originals remain readable for a viewer but expose no retry, edit, upload or delete', async t => {
  const fixture = await mount(t, detailPath, {
    listPictureVOByPage: async () => ({ records: [{ ...savedPicture, recallStatus: 'FAILED' }], total: 1 })
  })
  await flush()
  assert.match(text(fixture.root), /保留的图片名称.*整理失败/)
  assert.doesNotMatch(text(fixture.root), /上传图片|重试|批量管理|删除/)
  assertNoWrites(fixture)
})

test('C1 same-id replacement, foreground denial and stale reads clear every previous owner', async t => {
  const pending = deferred()
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 })
  })
  await flush()
  await click(button(fixture.root, '批量管理'))
  fixture.handlers.getMySpacePermissions = () => pending.promise
  fixture.userStore.currentUser = { id: '42' }
  await flush()
  assert.doesNotMatch(text(fixture.root), /原有空间名称|保留的图片名称|退出批量|上传图片/)
  pending.resolve(editPermissions)
  await flush()
  assert.ok(button(fixture.root, '批量管理'))
  fixture.handlers.listPictureVOByPage = async () => { throw Object.assign(new Error('已撤权'), { code: 40101 }) }
  await click(button(fixture.root, '搜索'))
  assert.doesNotMatch(text(fixture.root), /原有空间名称|保留的图片名称|批量管理|上传图片/)
  assert.match(text(fixture.root), /权限|无权/)
  assertNoWrites(fixture)
})

test('C1 only active search and category or format filters change the empty state', async t => {
  const fixture = await mount(t)
  await flush()
  assert.match(text(fixture.root), /空间暂无图片/)
  await fill(input(fixture.root, '搜索图片名称或简介…'), '林间')
  await click(button(fixture.root, '搜索'))
  assert.match(text(fixture.root), /没有符合/)
  assert.doesNotMatch(text(fixture.root), /空间暂无图片/)
  await click(button(fixture.root, '清除筛选'))
  assert.match(text(fixture.root), /空间暂无图片/)
  assert.equal(calls(fixture, 'listPictureVOByPage').at(-1).args[0].searchText, undefined)
  assertNoWrites(fixture)
})

test('C2 URL drafts recheck exact target and discard a delayed grant after tab or session changes', async t => {
  for (const change of ['tab', 'session', 'name', 'denied']) {
    await t.test(change, async t => {
      const fixture = await mount(t, detailPath, {
        getMySpacePermissions: async () => editPermissions,
        post: async () => ({ id: pictureId, spaceId })
      })
      await flush()
      await click(button(fixture.root, '上传图片'))
      await click(button(fixture.root, 'URL 上传'))
      await fill(input(fixture.root, 'https://example.com/image.jpg'), 'https://example.com/private.jpg')
      const pending = deferred()
      fixture.handlers.getMySpacePermissions = () => pending.promise
      if (change === 'name') fixture.handlers.getSpaceVOById = async () => ({ ...savedSpace, spaceName: '已更名' })
      const submission = click(button(fixture.root, '上传到空间'))
      await flush()
      if (change === 'session') fixture.userStore.currentUser = { id: '42' }
      if (change === 'tab') fixture.route.query.tab = 'documents'
      pending.resolve(change === 'denied' ? viewPermissions : editPermissions)
      await submission
      assertNoWrites(fixture)
      assert.equal(findClass(fixture.root, 'upload-panel'), undefined)
    })
  }
})

async function choose(fixture, file) {
  const picker = descendants(fixture.root).find(node => node.tag === 'input' && node.props.type === 'file')
  assert.ok(picker, 'native file picker must be available')
  picker.files = [file]
  await invoke(picker, 'onChange')
  await flush()
  return picker
}

for (const kind of ['picture', 'document']) {
  const image = kind === 'picture'
  const api = image ? 'uploadPicture' : 'uploadDocument'
  const file = new File(['fixture'], image ? '云图.png' : '笔记.pdf', { type: image ? 'image/png' : 'application/pdf' })
  async function ready(t, upload, overrides = {}) {
    const fixture = await mount(t, detailPath, {
      getMySpacePermissions: async () => editPermissions, [api]: upload, ...overrides
    })
    await flush()
    if (!image) {
      fixture.route.query.tab = 'documents'
      await flush()
    }
    await click(button(fixture.root, image ? '上传图片' : '上传文档'))
    assert.match(text(findClass(fixture.root, 'upload-panel')), /原有空间名称.*私有/)
    await choose(fixture, file)
    assert.equal(calls(fixture, api).length, 0)
    return fixture
  }

  test('C-R1-02 deletion refresh during a sent upload settles once: ' + kind, async t => {
    for (const result of ['unchanged', 'renamed', 'unknown', 'refused']) {
      await t.test(result, async t => {
        confirmAction(t)
        const response = deferred()
        let space = { ...savedSpace }
        const list = image ? 'listPictureVOByPage' : 'listDocuments'
        const remove = image ? 'deletePicture' : 'deleteDocument'
        const row = image ? savedPicture : { id: '701', name: '旧文档.pdf', format: 'PDF', pageCount: 2 }
        let records = [row]
        const fixture = await ready(t, () => response.promise, {
          getSpaceVOById: async () => space,
          [list]: async () => ({ records, total: records.length }),
          [remove]: async () => {
            records = []
            space = { ...space, totalCount: 0, spaceName: result === 'unchanged' ? savedSpace.spaceName : '改名后的空间' }
            return true
          }
        })
        const root = fixture.root
        const submission = invoke(button(root, '上传到空间'), 'onClick')
        await flush()
        assert.equal(calls(fixture, api).length, 1)
        const otherTab = () => descendants(root).find(node => node.props['aria-label'] === (image ? '文档' : '图片'))
        assert.equal(otherTab().props.disabled, true)
        await click(descendants(root).find(node => node.props['aria-label'] === '删除 ' + row.name))
        assert.equal(calls(fixture, remove).length, 1)
        assert.equal(calls(fixture, 'getSpaceVOById').length, 3)
        assert.ok(text(root).includes(space.spaceName))
        assert.equal(otherTab().props.disabled, true)
        const before = calls(fixture, 'getWorkspaceSummary').length
        const reads = calls(fixture, list).length
        if (result === 'unknown') response.reject(new Error('网络中断'))
        else if (result === 'refused') response.reject(Object.assign(new Error('空间额度不足'), { code: 50001 }))
        else response.resolve({ id: '905', spaceId })
        await submission
        await flush()
        assert.equal(calls(fixture, api).length, 1)
        assert.equal(otherTab().props.disabled, false)
        if (result === 'refused') {
          assert.match(text(root), /空间额度不足/)
          assert.equal(button(root, '上传到空间').props.disabled, true, 'a renamed target needs a new selection after rejection')
          assert.equal(calls(fixture, 'getWorkspaceSummary').length, before)
          return
        }
        assert.match(text(root), result === 'unknown' ? /上传结果尚未确认/ : /已存入/)
        assert.ok(text(root).includes(space.spaceName))
        assert.equal(calls(fixture, 'getWorkspaceSummary').length, before + 1)
        assert.equal(calls(fixture, list).length, reads + 1)
        assert.deepEqual(calls(fixture, 'getSpaceVOById').map(c => c.args[0]), Array(4).fill(spaceId))
        await click(button(root, image ? '上传图片' : '上传文档'))
        assert.ok(findClass(root, 'upload-panel'))
        assert.equal(button(root, '上传到空间').props.disabled, true)
        assert.equal(calls(fixture, api).length, 1)
      })
    }
  })

  const source = image ? 'pictures' : 'documents'
  const other = image ? 'documents' : 'pictures'
  const sourceList = image ? 'listPictureVOByPage' : 'listDocuments'
  const otherList = image ? 'listDocuments' : 'listPictureVOByPage'
  const label = image ? '图片' : '文档'
  const populated = {
    listPictureVOByPage: async () => ({ records: [{ ...savedPicture, spaceId }], total: 1 }),
    listDocuments: async () => ({ records: [{ id: '701', spaceId, name: '旧文档.pdf', format: 'PDF', pageCount: 2 }], total: 1 })
  }

  function listsFor(fixture, before) {
    const reads = fixture.calls.slice(before).filter(c => [sourceList, otherList].includes(c.name))
    for (const { name, args } of reads) {
      const [key, page] = name === 'listDocuments' ? args : [args[0].spaceId, args[0].current]
      assert.equal(key, spaceId)
      assert.equal(page, 1)
    }
    return [sourceList, otherList].map(name => reads.filter(c => c.name === name).length)
  }

  test('C-R2-01 reconcile the original list across same-space history: ' + kind, async t => {
    for (const move of ['stay', 'switch', 'back']) {
      for (const result of ['saved', 'unknown', 'refused']) {
        await t.test(move + '/' + result, async t => {
          const response = deferred()
          const fixture = await ready(t, () => response.promise, populated)
          const { root, route } = fixture
          const start = invoke(button(root, '上传到空间'), 'onClick')
          await flush()
          const write = calls(fixture, api)[0]
          assert.equal(image ? write.args[0].get('spaceId') : write.args[1], spaceId)
          const before = fixture.calls.length
          const selected = tab => descendants(root).some(el => el.props['aria-label'] ===
            (tab === 'pictures' ? '图片' : '文档') && el.props['aria-pressed'])
          if (move !== 'stay') { route.query.tab = other; await flush() }
          if (move === 'back') { route.query.tab = source; await flush() }
          assert.deepEqual(listsFor(fixture, before), [0, 0])
          if (result === 'refused') response.reject(Object.assign(new Error('空间大小不足'), { code: 50001, status: 200 }))
          else if (result === 'unknown') response.reject(new Error('断线'))
          else response.resolve({ id: '809', spaceId })
          await start
          await flush()
          const switched = move === 'switch'
          assert.ok(selected(switched ? other : source))
          assert.equal(calls(fixture, api).length, 1)
          const reads = fixture.calls.slice(before)
          if (result === 'refused') {
            assert.match(text(root), /空间大小不足/)
            assert.deepEqual(listsFor(fixture, before), [0, switched ? 1 : 0])
            assert.ok(!findButton(root, '重新核对'))
            if (switched) {
              assert.match(text(root), new RegExp(label + '.*重新选择'))
              assert.doesNotMatch(text(root), /云图.png|笔记.pdf/)
              assert.ok(!findClass(root, 'upload-panel'))
              route.query.tab = source
              await flush()
              await click(button(root, '上传' + label))
              assert.equal(button(root, '上传到空间').props.disabled, true)
              assert.doesNotMatch(text(root), /空间大小不足|云图.png|笔记.pdf/)
            } else {
              assert.equal(button(root, '上传到空间').props.disabled, false)
            }
          } else {
            assert.deepEqual(listsFor(fixture, before), [1, switched ? 1 : 0])
            assert.deepEqual(reads.filter(c => c.name === 'getMySpacePermissions').map(c => c.args[0]), [spaceId])
            assert.ok(reads.findIndex(c => c.name === 'getMySpacePermissions') < reads.findIndex(c => c.name === sourceList))
            assert.equal(reads.filter(c => c.name === 'getWorkspaceSummary').length, 1)
            assert.match(text(root), result === 'unknown' ? /上传结果尚未确认/ : /已存入/)
            if (result === 'unknown' || switched) {
              assert.match(text(root), new RegExp(label + '列表'))
              const check = fixture.calls.length
              await click(button(root, '重新核对'))
              assert.ok(selected(source))
              assert.deepEqual(listsFor(fixture, check), [1, 0])
              assert.deepEqual(fixture.calls.slice(check).filter(c => c.name === 'getMySpacePermissions').map(c => c.args[0]), [spaceId])
              assert.equal(fixture.calls.slice(check).filter(c => c.name === 'getWorkspaceSummary').length, 1)
              if (switched) assert.equal(calls(fixture, 'replace').at(-1).args[0].query.tab, source)
            }
          }
          assert.equal(calls(fixture, api).length, 1)
        })
      }
    }
  })

  test('C-R2-01 original-list verification belongs to this login, space and upload only: ' + kind, async t => {
    for (const change of ['denied', 'mismatch', 'offline', 'relogin', 'space', 'next']) {
      await t.test(change, async t => {
        const upload = deferred(), permissions = deferred(), original = deferred()
        const fixture = await ready(t, () => upload.promise, populated)
        const { root, route, handlers } = fixture
        const sent = invoke(button(root, '上传到空间'), 'onClick')
        await flush()
        const before = fixture.calls.length
        route.query.tab = other
        handlers.getMySpacePermissions = () => permissions.promise
        handlers[sourceList] = () => original.promise
        upload.reject(new Error('断线'))
        await sent
        await flush()
        assert.deepEqual(listsFor(fixture, before), [0, 0])
        assert.doesNotMatch(text(root), /原有空间名称|云图.png|笔记.pdf/)
        permissions.resolve(editPermissions)
        await flush()
        assert.deepEqual(listsFor(fixture, before), [1, 1])
        assert.match(text(root), /上传结果尚未确认/)
        handlers[sourceList] = populated[sourceList]
        if (change === 'relogin') fixture.userStore.currentUser = { id: '42' }
        if (change === 'space') {
          handlers[otherList] = async () => ({ records: [], total: 0 })
          route.params.id = otherSpaceId
        }
        if (change === 'next') await click(button(root, image ? '上传文档' : '上传图片'))
        await flush()
        if (change === 'offline') original.reject(new Error('列表中断'))
        else if (change === 'mismatch') original.resolve({ records: [{ spaceId: otherSpaceId, name: '越界条目' }], total: 1 })
        else original.reject(Object.assign(new Error('权限已撤销'), { status: 403 }))
        await flush()
        assert.doesNotMatch(text(root), /越界条目|云图.png|笔记.pdf/)
        if (change === 'denied' || change === 'mismatch') {
          assert.match(text(root), /上传结果尚未确认.*空间或权限已变化/)
          assert.doesNotMatch(text(root), /原有空间名称|图片列表|文档列表|922337/)
          assert.ok(!findButton(root, '重新核对'))
        } else if (change === 'offline') {
          assert.match(text(root), new RegExp(label + '列表暂时无法核实'))
          await click(button(root, '重新核对'))
          assert.deepEqual(listsFor(fixture, before), [2, 1])
          assert.doesNotMatch(text(root), /列表暂时无法核实/)
        } else {
          assert.match(text(root), /原有空间名称/)
          assert.doesNotMatch(text(root), /上传结果尚未确认|空间或权限已变化|重新核对/)
          if (change === 'next') assert.equal(button(root, '上传到空间').props.disabled, true)
        }
        assert.equal(calls(fixture, api).length, 1)
      })
    }
  })

  test('C-R2-01 a late summary for the previous receipt cannot cancel a new verified upload: ' + kind, async t => {
    const first = deferred(), oldSummary = deferred(), second = deferred()
    const fixture = await ready(t, () => first.promise, { ...populated, getWorkspaceSummary: () => oldSummary.promise })
    const { root, route, handlers } = fixture
    const submit = () => invoke(button(root, '上传到空间'), 'onClick')
    const sent = submit()
    await flush()
    route.query.tab = other
    first.reject(new Error('断线'))
    await sent
    await flush()
    assert.equal(calls(fixture, 'getWorkspaceSummary').length, 1)
    assert.match(text(root), /上传结果尚未确认/)
    const nextApi = image ? 'uploadDocument' : 'uploadPicture'
    handlers[nextApi] = () => second.promise
    handlers.getWorkspaceSummary = async () => ({ complete: true, spaces: [{ spaceId, group: 'owned', canUpload: true, originals: 3 }] })
    await click(button(root, image ? '上传文档' : '上传图片'))
    await choose(fixture, new File(['next'], image ? '新文档.pdf' : '新图.png', { type: image ? 'application/pdf' : 'image/png' }))
    const next = submit()
    await flush()
    assert.equal(calls(fixture, api).length, 1)
    assert.equal(calls(fixture, nextApi).length, 1)
    oldSummary.reject(Object.assign(new Error('旧请求'), { status: 403 }))
    await flush()
    assert.equal(button(root, '正在上传…').props.disabled, true)
    second.resolve({ id: '903', spaceId })
    await next
    await flush()
    assert.match(text(root), /已存入.*本空间有 3 项原件/)
    assert.doesNotMatch(text(root), /尚未确认|权限已变化/)
  })

  test('C-R2-01 switching after an explicit rejection clears the file but keeps the reason: ' + kind, async t => {
    const fixture = await ready(t, async () => { throw Object.assign(new Error('空间额度不足'), { code: 50001 }) }, populated)
    const { root, route } = fixture
    await click(button(root, '上传到空间'))
    assert.match(text(root), /空间额度不足/)
    route.query.tab = other
    await flush()
    assert.match(text(root), /空间额度不足.*重新选择/)
    assert.doesNotMatch(text(root), /云图.png|笔记.pdf/)
    fixture.userStore.currentUser = { id: '42' }
    await flush()
    assert.doesNotMatch(text(root), /空间额度不足|重新选择/)
    assert.equal(calls(fixture, api).length, 1)
  })

  test('C-R1-02 same-space history during a sent upload settles before changing tabs: ' + kind, async t => {
    const pending = deferred()
    const fixture = await ready(t, () => pending.promise)
    const submit = invoke(button(fixture.root, '上传到空间'), 'onClick')
    await flush()
    const summaries = calls(fixture, 'getWorkspaceSummary').length
    fixture.route.query.tab = image ? 'documents' : 'pictures'
    await flush()
    assert.ok(findClass(fixture.root, 'upload-panel'))
    assert.equal(calls(fixture, api).length, 1)
    if (image) pending.resolve({ id: '805', spaceId })
    else pending.reject(new Error('断线'))
    await submit
    await flush()
    assert.equal(calls(fixture, api).length, 1)
    assert.equal(calls(fixture, 'getWorkspaceSummary').length, summaries + 1)
    assert.match(text(fixture.root), image ? /已存入/ : /上传结果尚未确认/)
    const tab = descendants(fixture.root).find(node => node.props['aria-label'] === (image ? '文档' : '图片'))
    assert.equal(tab.props['aria-pressed'], true)
    assert.equal(tab.props.disabled, false)
  })

  test('C-R1-02 name changes before writing still refuse the selection: ' + kind, async t => {
    const fixture = await ready(t, async () => ({ id: '801', spaceId }))
    fixture.handlers.getSpaceVOById = async () => ({ ...savedSpace, spaceName: '新名字' })
    await click(button(fixture.root, '上传到空间'))
    assertNoWrites(fixture)
    assert.doesNotMatch(text(fixture.root), /云图.png|笔记.pdf/)
    assert.match(text(fixture.root), /重新核对/)
  })

  test('C-R1-02 a sent response cannot settle or unlock the next upload: ' + kind, async t => {
    for (const change of ['space', 'newLogin']) {
      await t.test(change, async t => {
        const first = deferred(), second = deferred()
        const fixture = await ready(t, () => first.promise)
        const submit = () => invoke(button(fixture.root, '上传到空间'), 'onClick')
        const old = submit()
        await flush()
        assert.equal(calls(fixture, api).length, 1)
        if (change === 'space') fixture.route.params.id = otherSpaceId
        else fixture.userStore.currentUser = { id: '42' }
        await flush()
        fixture.handlers[api] = () => second.promise
        await click(button(fixture.root, image ? '上传图片' : '上传文档'))
        await choose(fixture, file)
        const current = submit()
        await flush()
        assert.equal(calls(fixture, api).length, 2)
        const before = fixture.calls.length
        if (change === 'space') first.resolve({ id: '805', spaceId })
        else first.reject(new Error('迟到的断线'))
        await old
        await flush()
        assert.equal(fixture.calls.length, before)
        assert.equal(button(fixture.root, '正在上传…').props.disabled, true)
        assert.doesNotMatch(text(fixture.root), /已存入|上传结果尚未确认/)
        second.resolve({ id: '806', spaceId: fixture.route.params.id })
        await current
        await flush()
        assert.match(text(fixture.root), /已存入/)
        assert.equal(calls(fixture, api).length, 2)
      })
    }
  })

  test('C-R1-02 losing access while reconciling only retains an anonymous receipt: ' + kind, async t => {
    for (const status of ['saved', 'unknown']) {
      await t.test(status, async t => {
        const fixture = await ready(t, async () => {
          fixture.handlers.getMySpacePermissions = async () => []
          if (status === 'unknown') throw new Error('网络中断')
          return { id: '807', spaceId }
        })
        await click(button(fixture.root, '上传到空间'))
        assert.match(text(fixture.root), status === 'saved' ? /文件已存入/ : /上传结果尚未确认/)
        assert.match(text(fixture.root), /空间或权限已变化/)
        assert.doesNotMatch(text(fixture.root), /原有空间名称|云图.png|笔记.pdf|922337/)
        fixture.userStore.currentUser = { id: '42' }
        await flush()
        assert.doesNotMatch(text(fixture.root), /已存入|上传结果尚未确认/)
        assert.equal(calls(fixture, api).length, 1)
      })
    }
  })

  test('C2 exact target, single confirmation and separate reads after upload: ' + kind, async t => {
    const grant = deferred(), upload = deferred()
    const fixture = await ready(t, () => upload.promise)
    fixture.handlers.getMySpacePermissions = () => grant.promise
    const submit = button(fixture.root, '上传到空间')
    const first = invoke(submit, 'onClick')
    const second = invoke(submit, 'onClick')
    await flush()
    assert.equal(calls(fixture, 'getMySpacePermissions').length, 2)
    assertNoWrites(fixture)
    grant.resolve(editPermissions)
    await flush()
    assert.equal(calls(fixture, api).length, 1)
    const args = calls(fixture, api)[0].args
    if (image) {
      assert.equal(args[0].get('spaceId'), spaceId)
      assert.equal(args[0].get('file').name, file.name)
    } else {
      assert.equal(args[0], file)
      assert.equal(args[1], spaceId)
      assert.equal(typeof args[2], 'function')
    }
    const before = calls(fixture, 'getWorkspaceSummary').length
    upload.resolve({ id: pictureId, spaceId, recallStatus: 'PROCESSING' })
    await Promise.all([first, second])
    await flush()
    assert.match(text(fixture.root), /已存入/)
    assert.doesNotMatch(text(fixture.root), /已可找回/)
    assert.equal(calls(fixture, api).length, 1)
    assert.equal(calls(fixture, 'getSpaceVOById').length, 3)
    assert.equal(calls(fixture, 'getWorkspaceSummary').length, before + 1)
  })

  test('C2 explicit refusal can retry, but a transport failure discards the selection and reconciles once: ' + kind, async t => {
    const fixture = await ready(t, async () => { throw Object.assign(new Error('容量不足'), { code: 40000 }) })
    await click(button(fixture.root, '上传到空间'))
    assert.match(text(fixture.root), /容量不足/)
    assert.equal(calls(fixture, api).length, 1)
    const before = calls(fixture, 'getWorkspaceSummary').length
    fixture.handlers[api] = async () => { throw new Error('Network Error') }
    await click(button(fixture.root, '上传到空间'))
    assert.match(text(fixture.root), /结果.*确认.*核对/)
    assert.equal(findButton(fixture.root, '上传到空间'), undefined)
    assert.equal(calls(fixture, 'getWorkspaceSummary').length, before + 1)
    assert.equal(calls(fixture, api).length, 2)
  })

  test('C2 prior file cannot follow a changed route, login, permission or a cancelled draft: ' + kind, async t => {
    for (const phase of ['route', 'sameUser', 'otherUser', 'permission', 'cancel']) {
      await t.test(phase, async t => {
        const fixture = await ready(t, async () => ({ id: pictureId, spaceId }))
        const pending = deferred()
        fixture.handlers.getMySpacePermissions = () => pending.promise
        const submission = invoke(button(fixture.root, '上传到空间'), 'onClick')
        await flush()
        if (phase === 'route') fixture.route.params.id = otherSpaceId
        if (phase === 'sameUser' || phase === 'otherUser') fixture.userStore.currentUser = { id: phase === 'sameUser' ? '42' : '43' }
        if (phase === 'cancel') await click(button(fixture.root, '取消上传'))
        await flush()
        pending.resolve(phase === 'permission' ? viewPermissions : editPermissions)
        await submission
        await flush()
        assertNoWrites(fixture)
        assert.equal(findClass(fixture.root, 'upload-panel'), undefined)
        assert.equal(text(fixture.root).includes(file.name), false)
      })
    }
  })
}


test('C2 an already-queued permission reply cannot write or change a new route in the same tick', async t => {
  const grant = deferred()
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    uploadPicture: async () => ({ id: pictureId, spaceId })
  })
  await flush()
  await click(button(fixture.root, '上传图片'))
  await choose(fixture, new File(['picture'], 'file.jpg', { type: 'image/jpeg' }))
  fixture.handlers.getMySpacePermissions = () => grant.promise
  const submission = invoke(button(fixture.root, '上传到空间'), 'onClick')
  await flush()
  grant.resolve(editPermissions)
  fixture.route.params.id = otherSpaceId
  await submission
  await flush()
  assertNoWrites(fixture)
  assert.doesNotMatch(text(fixture.root), /已存入|上传结果尚未确认/)
})

test('C2 a read error after a successful upload keeps the receipt and retries reads only', async t => {
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    uploadPicture: async () => ({ id: pictureId, spaceId })
  })
  await flush()
  await click(button(fixture.root, '上传图片'))
  await choose(fixture, new File(['picture'], 'file.jpg', { type: 'image/jpeg' }))
  const original = fixture.handlers.getSpaceVOById
  fixture.handlers.uploadPicture = async () => {
    fixture.handlers.getSpaceVOById = async () => { throw new Error('容量刷新失败') }
    return { id: pictureId, spaceId }
  }
  await click(button(fixture.root, '上传到空间'))
  assert.match(text(fixture.root), /已存入.*容量刷新失败/)
  assert.doesNotMatch(text(fixture.root), /原有空间名称|file.jpg/)
  fixture.handlers.getSpaceVOById = original
  await click(button(fixture.root, '重新加载空间'))
  assert.match(text(fixture.root), /已存入「原有空间名称」/)
  assert.equal(calls(fixture, 'uploadPicture').length, 1)
})

test('C1 a later complete summary cannot grant first upload over a fresh refusal or revoked space', async t => {
  for (const spaces of [[], [{ spaceId, group: 'owned', originals: 0, canUpload: false }]]) {
    const fixture = await mount(t, detailPath, {
      getMySpacePermissions: async () => editPermissions,
      getWorkspaceSummary: async () => ({ complete: true, spaces })
    })
    await flush()
    assert.doesNotMatch(text(fixture.root), /上传第一份素材|上传图片|上传 PDF/)
    assertNoWrites(fixture)
  }
})

test('C1 a stale private space grant cannot show the previous owner’s materials to another account', async t => {
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 })
  })
  await flush()
  assert.match(text(fixture.root), /保留的图片名称/)
  assert.ok(findButton(fixture.root, '上传图片'))
  fixture.userStore.currentUser = { id: '43', userRole: 'user' }
  await flush()
  assert.doesNotMatch(text(fixture.root), /原有空间名称|保留的图片名称|上传图片|批量管理/)
  assert.match(text(fixture.root), /权限已变化/)
  assert.equal(calls(fixture, 'listPictureVOByPage').length, 1)
  assertNoWrites(fixture)
})

test('C1 newer joined roles cap stale grants and summary, with the current platform admin exception', async t => {
  const space = { ...savedSpace, userId: '73', spaceType: 1 }
  const viewer = { userId: '42', spaceId, spaceRole: 'viewer', space }
  const editor = { ...viewer, spaceRole: 'editor' }
  const elevated = [...editPermissions, 'spaceUser:manage']
  for (const [name, rows] of [['viewer', [viewer]], ['absent', []], ['unknown', [{ ...viewer, spaceRole: null }]],
    ['foreign', [{ ...editor, userId: '72' }]], ['conflicting', [editor, viewer]]]) {
    await t.test(name, async t => {
      const fixture = await mount(t, detailPath, {
        getSpaceVOById: async () => space,
        getMySpacePermissions: async () => elevated,
        listMyTeamSpaces: async () => rows,
        getWorkspaceSummary: async () => ({ complete: true, spaces: [{ spaceId, group: 'joined', canUpload: true, originals: 0 }] })
      })
      await flush()
      assert.doesNotMatch(text(fixture.root), /上传第一份素材|上传图片|上传 PDF|批量管理|成员管理/)
      assert.ok(findButton(fixture.root, '重新加载空间权限'))
      fixture.userStore.currentUser = { id: '42', userRole: 'admin' }
      await flush()
      assert.match(text(fixture.root), /平台管理员/)
      assert.ok(findButton(fixture.root, '上传 PDF'))
      fixture.userStore.currentUser = { id: '42', userRole: 'user' }
      await flush()
      assert.doesNotMatch(text(fixture.root), /上传第一份素材|上传图片|上传 PDF|批量管理|成员管理/)
      fixture.handlers.listMyTeamSpaces = async () => [editor]
      fixture.handlers.getMySpacePermissions = async () => editPermissions
      await click(button(fixture.root, '重新加载空间权限'))
      assert.ok(findButton(fixture.root, '上传 PDF'))
      assert.equal(findButton(fixture.root, '成员管理'), undefined)
      assertNoWrites(fixture)
    })
  }
})

function confirmAction(t) {
  const previous = globalThis.window.confirm
  const original = Object.getOwnPropertyDescriptor(globalThis, 'confirm')
  globalThis.window.confirm = globalThis.confirm = () => true
  t.after(() => {
    globalThis.window.confirm = previous
    if (original) Object.defineProperty(globalThis, 'confirm', original)
    else delete globalThis.confirm
  })
}

async function pendingRole(t, memberId = '42') {
  confirmAction(t)
  const team = { ...savedSpace, spaceType: 1, userId: '200' }
  const member = { id: '701', userId: memberId, spaceId, spaceRole: 'admin', space: team }
  const pending = deferred()
  const fixture = await mount(t, detailPath, {
    getSpaceVOById: async id => ({ ...team, id }),
    listMyTeamSpaces: async () => [{ ...member, userId: '42' }],
    listSpaceUsers: async () => [member],
    getMySpacePermissions: async () => [...editPermissions, 'spaceUser:manage'],
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 }),
    editSpaceUser: () => pending.promise
  })
  await flush()
  await click(button(fixture.root, '成员管理'))
  const panel = findClass(fixture.root, 'panel-overlay')
  const select = findClass(panel, 'role-select')
  assert.ok(panel.open)
  const changed = invoke(select, 'onChange', { target: { value: 'viewer' } })
  await flush()
  assert.deepEqual(calls(fixture, 'editSpaceUser').map(x => x.args), [[{ id: '701', spaceRole: 'viewer' }]])
  return { fixture, panel, pending, changed }
}

test('C-R1-01 own demotion always rechecks access before returning to the space', async t => {
  for (const dismissal of ['wait', 'close', 'escape', 'backdrop', 'unknown']) {
    await t.test(dismissal, async t => {
      const { fixture, panel, pending, changed } = await pendingRole(t)
      const close = findClass(panel, 'close-btn')
      if (dismissal === 'close' && !close.props.disabled) await click(close)
      if (dismissal === 'escape' || dismissal === 'unknown') invoke(panel, 'onCancel')
      if (dismissal === 'backdrop') invoke(panel, 'onClick', { currentTarget: panel })
      await flush()
      const recheck = deferred()
      fixture.handlers.getMySpacePermissions = () => recheck.promise
      if (dismissal === 'unknown') pending.reject(new Error('断线'))
      else pending.resolve(true)
      await changed
      await flush()
      assert.equal(calls(fixture, 'getMySpacePermissions').length, 2)
      assert.doesNotMatch(text(fixture.root), /成员管理|上传图片|批量管理|保留的图片名称/)
      recheck.resolve(viewPermissions)
      await flush()
      assert.match(text(fixture.root), /保留的图片名称/)
      assert.doesNotMatch(text(fixture.root), /成员管理|上传图片|批量管理/)
      assert.equal(calls(fixture, 'editSpaceUser').length, 1)
      assert.equal(calls(fixture, 'getMySpacePermissions').length, 2)
    })
  }
})

test('C-R1-01 same-space history cannot dismiss a pending demotion or skip rechecking permissions', async t => {
  const { fixture, panel, pending, changed } = await pendingRole(t)
  fixture.route.query.tab = 'documents'
  await flush()
  assert.ok(findClass(fixture.root, 'panel-overlay') === panel)
  fixture.handlers.getMySpacePermissions = async () => viewPermissions
  pending.resolve(true)
  await changed
  await flush()
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 2)
  assert.doesNotMatch(text(fixture.root), /成员管理|上传图片|上传文档|批量管理/)
  const tab = descendants(fixture.root).find(node => node.props['aria-label'] === '文档')
  assert.equal(tab.props['aria-pressed'], true)
})

test('C-R1-01 member changes cannot race the permission check or completion of an upload', async t => {
  const team = { ...savedSpace, spaceType: 1, userId: '200' }
  const member = { id: '701', userId: '42', spaceId, spaceRole: 'admin', space: team }
  const verify = deferred(), upload = deferred()
  const fixture = await mount(t, detailPath, {
    getSpaceVOById: async () => team,
    listMyTeamSpaces: async () => [member],
    listSpaceUsers: async () => [member],
    getMySpacePermissions: async () => [...editPermissions, 'spaceUser:manage'],
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 }),
    uploadPicture: () => upload.promise
  })
  await flush()
  const manage = () => button(fixture.root, '成员管理')
  await click(button(fixture.root, '上传图片'))
  await choose(fixture, new File(['a'], 'test.png', { type: 'image/png' }))
  assert.ok(!manage().props.disabled)
  fixture.handlers.getSpaceVOById = () => verify.promise
  const submit = invoke(button(fixture.root, '上传到空间'), 'onClick')
  await flush()
  assert.equal(manage().props.disabled, true)
  verify.resolve(team)
  await flush()
  assert.equal(calls(fixture, 'uploadPicture').length, 1)
  assert.equal(manage().props.disabled, true)
  upload.resolve({ id: '805', spaceId })
  await submit
  await flush()
  assert.match(text(fixture.root), /已存入/)
  assert.ok(!manage().props.disabled)
  await click(manage())
  assert.ok(findClass(fixture.root, 'panel-overlay'))
  assert.equal(calls(fixture, 'listSpaceUsers').length, 1)
})

test('C-R1-01 old self-role responses cannot refresh a different view or login', async t => {
  for (const change of ['space', 'account', 'relogin', 'leave']) {
    await t.test(change, async t => {
      const { fixture, panel, pending, changed } = await pendingRole(t)
      invoke(panel, 'onCancel')
      await flush()
      if (change === 'space') fixture.route.params.id = otherSpaceId
      else if (change === 'leave') fixture.unmount()
      else fixture.userStore.currentUser = { id: change === 'relogin' ? '42' : '84' }
      await flush()
      const reads = fixture.calls.length
      if (change === 'account') pending.reject(new Error('迟到的结果'))
      else pending.resolve(true)
      await changed
      await flush()
      assert.equal(fixture.calls.length, reads)
      assert.equal(calls(fixture, 'editSpaceUser').length, 1)
      assert.doesNotMatch(text(fixture.root), /迟到的结果/)
    })
  }
})

test('C-R1-01 changing someone else reloads members, not the entire space', async t => {
  const { fixture, pending, changed } = await pendingRole(t, '87')
  pending.resolve(true)
  await changed
  await flush()
  assert.equal(calls(fixture, 'listSpaceUsers').length, 2)
  assert.equal(calls(fixture, 'getMySpacePermissions').length, 1)
  assert.ok(findClass(fixture.root, 'panel-overlay'))
})

test('C2 a saved response for another space is never presented as success', async t => {
  const fixture = await mount(t, detailPath, {
    getMySpacePermissions: async () => editPermissions,
    uploadPicture: async () => ({ id: pictureId, spaceId: otherSpaceId })
  })
  await flush()
  await click(button(fixture.root, '上传图片'))
  await choose(fixture, new File(['picture'], 'file.jpg', { type: 'image/jpeg' }))
  await click(button(fixture.root, '上传到空间'))
  assert.match(text(fixture.root), /上传结果尚未确认/)
  assert.doesNotMatch(text(fixture.root), /已存入/)
  assert.equal(calls(fixture, 'uploadPicture').length, 1)
})

test('C1 the outgoing space is hidden immediately even if the shell keeps its DOM for a transition', async t => {
  const fixture = await mount(t)
  await flush()
  const page = findClass(fixture.root, 'space-detail-page')
  assert.ok(findClass(page, 'search-box-inline'))
  assert.ok(!page.hidden)
  fixture.unmount()
  assert.equal(page.hidden, true)
  assertNoWrites(fixture)
})

test('C1 leaving for an original must not treat its ID as a new space', async t => {
  const fixture = await mount(t)
  await flush()
  fixture.route.name = 'picture-detail'
  fixture.route.params.id = pictureId
  await flush()
  assert.deepEqual(calls(fixture, 'getSpaceVOById').map(call => call.args[0]), [spaceId])
  assert.doesNotMatch(text(fixture.root), /原有空间名称/)
  assertNoWrites(fixture)
})

test('C1 missing space during list refresh revokes the former content', async t => {
  const fixture = await mount(t, detailPath, {
    listPictureVOByPage: async () => ({ records: [savedPicture], total: 1 })
  })
  await flush()
  fixture.handlers.listPictureVOByPage = async () => { throw Object.assign(new Error('空间不存在'), { code: 40400 }) }
  await click(button(fixture.root, '搜索'))
  assert.doesNotMatch(text(fixture.root), /原有空间名称|保留的图片名称/)
  assertNoWrites(fixture)
})

test('C3 create once, and never navigate using a late, unsafe or old-session ID', async t => {
  const { createdSpaceFor } = await import('../src/utils/spaceMaterial.js')
  for (const ending of ['success', 'unmount', 'same-account', 'unsafe']) {
    await t.test(ending, async t => {
      const pending = deferred()
      const fixture = await mount(t, 'views/SpaceCreateView.vue', { addSpace: () => pending.promise })
      await flush()
      const submit = button(fixture.root, '创建空间')
      const first = invoke(submit, 'onClick')
      await invoke(submit, 'onClick')
      await flush()
      assert.equal(calls(fixture, 'addSpace').length, 1)
      if (ending === 'unmount') fixture.unmount()
      if (ending === 'same-account') fixture.userStore.currentUser = { id: '42' }
      pending.resolve(ending === 'unsafe' ? Number(spaceId) : spaceId)
      await first
      await flush()
      assert.equal(createdSpaceFor(fixture.userStore.currentUser), ending === 'success' ? spaceId : null)
      assert.deepEqual(calls(fixture, 'push').map(c => c.args[0]), ending === 'success' ? ['/space/' + spaceId] : [])
    })
  }
})

