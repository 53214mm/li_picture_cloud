import { test, expect } from '@playwright/test'
import { writeFile } from 'node:fs/promises'
import { workspaceTests } from './workspace.js'
import { spaceDetailTests } from './spaceDetail.js'
import { mySpaceTests } from './mySpace.js'

// The deployed HTML references Google Fonts. Keep frontend-only tests offline.
test.beforeEach(async ({ page, baseURL }) => {
  await page.route('**/*', async route => {
    const req = route.request()
    if (new URL(req.url()).origin !== baseURL) return route.abort()
    if (!req.isNavigationRequest()) return route.continue()
    const response = await route.fetch({ maxRedirects: 0 })
    const body = (await response.text()).replace(/<link[^>]+https:\/\/fonts\.[^>]+>/g, '')
    await route.fulfill({ response, body })
  })
})

const member = { id: '42', userAccount: 'shell-test', userName: '测试用户', userRole: 'user' }
const runtimeErrors = new WeakMap()
test.afterEach(async ({ page }) => { expect(runtimeErrors.get(page) || []).toEqual([]) })
async function fixture(page, { user = member, authStatus = 200 } = {}) {
  const requests = []
  const errors = []
  runtimeErrors.set(page, errors)
  page.on('pageerror', error => errors.push(error.message))
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const path = new URL(route.request().url()).pathname
    requests.push(path)
    let data = []
    if (path === '/api/user/current') return route.fulfill({ status: authStatus, json: { code: authStatus === 200 ? 0 : 50000, data: user, message: '连接失败' } })
    if (path === '/api/user/login') data = member
    else if (path === '/api/space/list/page/vo') data = { current: 1, size: 20, records: [], total: 0 }
    else if (path === '/api/workspace/summary') data = { complete: true, recallEnabled: true, spaces: [] }
    else if (path.includes('/list/page')) data = { records: [], total: 0 }
    else if (path.includes('tag_category')) data = { tagList: [], categoryList: [] }
    return route.fulfill({ json: { code: 0, data } })
  })
  return requests
}
async function expectNoHorizontalOverflow(page) {
  expect(await page.evaluate(() => {
    // eslint-disable-next-line no-undef
    return document.documentElement.scrollWidth <= window.innerWidth
  })).toBe(true)
}

test('protected refresh waits for authentication before mounting legacy workspace', async ({ page }) => {
  const requests = await fixture(page)
  let release
  const held = new Promise(resolve => { release = resolve })
  await page.route('**/api/user/current', async route => { await held; await route.fulfill({ json: { code: 0, data: member } }) })
  await page.goto('/space/my')
  await expect(page.getByText('正在确认登录状态')).toBeVisible()
  await expect(page.locator('.my-space-page')).toHaveCount(0)
  expect(requests.some(path => path.startsWith('/api/space'))).toBe(false)
  expect(requests).not.toContain('/api/workspace/summary')
  release()
  await expect(page.locator('.app-layout')).toBeVisible()
  await expect(page.getByRole('navigation', { name: '主导航' }).locator('[aria-current]')).toHaveText('我的空间')
  await expect(page.getByRole('heading', { name: '从第一个空间开始', level: 1, exact: true })).toBeVisible()
  await expect(page.locator('.my-space-page')).toHaveAttribute('data-state', 'no-spaces')
  expect(requests.filter(path => path.startsWith('/api/space') || path === '/api/workspace/summary').sort())
    .toEqual(['/api/space/list/page/vo', '/api/spaceUser/list/my', '/api/workspace/summary'])
  await expect(page).toHaveURL(/\/space\/my$/)
})

test('bootstrap network failure is retryable and cannot mount a protected page', async ({ page }) => {
  const requests = await fixture(page, { authStatus: 503 })
  await page.goto('/space/my')
  await expect(page.getByText('无法确认登录状态')).toBeVisible()
  expect(requests.some(path => path.startsWith('/api/space'))).toBe(false)
  await expect(page).toHaveURL(/\/space\/my$/)
  await page.route('**/api/user/current', route => route.fulfill({ json: { code: 0, data: member } }))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.locator('.my-space-page')).toBeVisible()
})

test('guest deep link returns to its original local URL after login', async ({ page }) => {
  await fixture(page, { user: null })
  await page.goto('/upload?spaceId=123')
  await expect(page).toHaveURL(/\/login\?redirect=/)
  await page.getByLabel('账号', { exact: true }).fill('shell-test')
  await page.getByLabel('密码', { exact: true }).fill('test-only')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/upload\?spaceId=123$/)
  await expect(page.locator('.app-layout')).toBeVisible()
})

for (const url of ['/login', '/login?redirect=https://example.com']) {
  test(`login defaults safely to my space from ${url}`, async ({ page }) => {
    await fixture(page, { user: null })
    await page.goto(url)
    await page.getByLabel('账号', { exact: true }).fill('shell-test')
    await page.getByLabel('密码', { exact: true }).fill('test-only')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(/\/space\/my$/)
  })
}

test('regular user cannot mount admin page and has no management links', async ({ page }) => {
  const requests = await fixture(page)
  await page.goto('/admin/users')
  await expect(page.getByText('无权访问此页面')).toBeVisible()
  expect(requests.some(path => path === '/api/user/list/page')).toBe(false)
  await expect(page.getByRole('link', { name: '用户管理', exact: true })).toHaveCount(0)
  await expect(page).toHaveURL(/\/admin\/users$/)
})

test('public landing stays public; gallery is adaptive; account logout clears shell', async ({ page }) => {
  await fixture(page)
  await page.goto('/')
  await expect(page.locator('.public-layout')).toBeVisible()
  await page.getByLabel('首页主要操作').getByRole('link', { name: '进入空间', exact: true }).click()
  await expect(page.locator('.app-layout')).toBeVisible()
  await page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name: '公共图库' }).click()
  await expect(page.locator('.app-main.workspace--fluid.frame--legacy')).toBeVisible()
  await page.getByRole('button', { name: '打开账户菜单' }).click()
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await expect(page).toHaveURL(/\/login$/)
  await expect(page.locator('.app-layout')).toHaveCount(0)
  await page.goto('/gallery')
  // Reload fixture represents the authenticated session; guest behavior below uses a fresh current-user response.
  await page.route('**/api/user/current', route => route.fulfill({ json: { code: 0, data: null } }))
  await page.reload()
  await expect(page.locator('.public-layout .gallery-page')).toBeVisible()
})

test('scheme A widths and mobile drawer keyboard isolation, route close and scroll restoration', async ({ page }, testInfo) => {
  await fixture(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/spaces')
  await expect(page.locator('.sidebar')).toHaveCSS('width', '224px')
  await expect(page.locator('.app-main')).toHaveCSS('padding-left', '0px')
  await expectNoHorizontalOverflow(page)
  await page.screenshot({ path: testInfo.outputPath('desktop.png'), fullPage: true })
  await page.setViewportSize({ width: 768, height: 900 })
  await expect(page.locator('.sidebar')).toHaveCSS('width', '88px')
  await expectNoHorizontalOverflow(page)
  await page.screenshot({ path: testInfo.outputPath('tablet.png'), fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.locator('.sidebar')).not.toBeVisible()
  await expect(page.getByRole('navigation', { name: '快捷导航' })).toBeVisible()
  await expectNoHorizontalOverflow(page)
  await page.screenshot({ path: testInfo.outputPath('mobile.png'), fullPage: true })
  const opener = page.getByRole('button', { name: '打开导航菜单' })
  await opener.click()
  const dialog = page.getByRole('dialog', { name: '导航' })
  await expect(dialog).toBeVisible()
  await expect(dialog.getByRole('button', { name: '关闭菜单' })).toBeFocused()
  await expect(page.locator('body')).toHaveCSS('overflow', 'hidden')
  await page.keyboard.press('Shift+Tab')
  await expect(dialog.getByRole('link', { name: '图库搜索' })).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(dialog.getByRole('button', { name: '关闭菜单' })).toBeFocused()
  // Native top-layer modal makes otherwise focusable background controls inert.
  await page.locator('.upload-link').evaluate(el => el.focus())
  await expect(dialog.getByRole('button', { name: '关闭菜单' })).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(dialog).not.toBeVisible()
  await expect(opener).toBeFocused()
  await expect(page.locator('body')).not.toHaveCSS('overflow', 'hidden')
  await opener.click()
  await dialog.getByRole('link', { name: '图库', exact: true }).click()
  await expect(dialog).not.toBeVisible()
  await expect(page.locator('body')).not.toHaveCSS('overflow', 'hidden')
  await expect(page).toHaveURL(/\/gallery$/)
  await opener.click()
  await dialog.getByRole('link', { name: '图库', exact: true }).click()
  await expect(dialog).not.toBeVisible()
  await page.getByRole('navigation', { name: '快捷导航' }).getByRole('button', { name: '更多' }).click()
  await page.setViewportSize({ width: 800, height: 900 })
  await expect(dialog).not.toBeVisible()
  await expect(opener).toBeFocused()
  await opener.click()
  await page.setViewportSize({ width: 1024, height: 900 })
  await expect(dialog).not.toBeVisible()
  await expect(page.locator('.sidebar .brand')).toBeFocused()
  for (const width of [480, 320]) {
    await page.setViewportSize({ width, height: 844 })
    await expectNoHorizontalOverflow(page)
  }
})

test('existing page modal isolates shell chrome without making its own controls inert', async ({ page }) => {
  await fixture(page)
  await page.route('**/api/space/list/page/vo', route => route.fulfill({ json: { code: 0, data: {
    records: [{ id: '1', userId: '42', spaceName: '测试空间', spaceLevel: 0, spaceType: 0, totalCount: 0, maxCount: 100, totalSize: 0, maxSize: 1024 }], total: 1
  } } }))
  await page.goto('/spaces')
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  const input = page.locator('.modal-overlay input')
  await input.focus()
  for (const selector of ['.sidebar', '.app-toolbar', '.bottom-navigation']) {
    await expect(page.locator(selector)).toHaveAttribute('inert', '')
  }
  await page.locator('.upload-link').evaluate(el => el.focus())
  await expect(input).toBeFocused()
  await page.locator('.modal-overlay').getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.locator('.app-toolbar')).not.toHaveAttribute('inert')
  await page.locator('.upload-link').focus()
  await expect(page.locator('.upload-link')).toBeFocused()
})

test('a retry that establishes a guest session goes to login with the deep link', async ({ page }) => {
  await fixture(page, { authStatus: 503 })
  await page.goto('/space/my')
  await expect(page.getByText('无法确认登录状态')).toBeVisible()
  await page.route('**/api/user/current', route => route.fulfill({ status: 401, json: { code: 40100 } }))
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page).toHaveURL(url => url.pathname === '/login' && url.searchParams.get('redirect') === '/space/my')
})

test('navigation disclosures align with primary entries, animate and remain keyboard-safe', async ({ page }, testInfo) => {
  await fixture(page, { user: { ...member, userRole: 'admin' } })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/spaces')
  const nav = page.locator('.desktop-navigation')
  const spacesToggle = nav.getByRole('button', { name: '空间', exact: true })
  const toolsToggle = nav.getByRole('button', { name: '工具', exact: true })
  const toggle = nav.getByRole('button', { name: '管理', exact: true })
  await expect(spacesToggle).toHaveAttribute('aria-expanded', 'true')
  if (testInfo.project.name === 'production-default') await expect(toolsToggle).toHaveCount(0)
  else await expect(toolsToggle).toHaveAttribute('aria-expanded', 'false')
  const controlled = await toggle.getAttribute('aria-controls')
  const panel = page.locator(`[id="${controlled}"]`)
  await expect(toggle).toHaveAttribute('aria-expanded', 'false')
  await expect(panel).toHaveAttribute('inert', '')
  const primaryIcon = await nav.getByRole('link', { name: '图库', exact: true }).locator('svg').boundingBox()
  const groupIcon = await toggle.locator('svg').first().boundingBox()
  expect(groupIcon.x).toBe(primaryIcon.x)
  await toggle.focus()
  await page.keyboard.press('Enter')
  await expect(toggle).toHaveAttribute('aria-expanded', 'true')
  await expect(panel).toHaveCSS('opacity', '1')
  await expect(panel).not.toHaveAttribute('inert')
  await expect(panel).toHaveCSS('transition-duration', '0.24s, 0.16s, 0s')
  await panel.getByRole('link', { name: '用户管理' }).click()
  await expect(page).toHaveURL(/\/admin\/users$/)
  await expect(toggle).toHaveAttribute('aria-expanded', 'true')
  await toggle.click()
  await expect(panel).toHaveAttribute('inert', '')
  await expect(panel).toHaveCSS('visibility', 'hidden')
  await panel.locator('a').first().evaluate(el => el.focus())
  await expect(toggle).toBeFocused()
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await toggle.click()
  // R01's global reduced-motion fallback may retain a tiny duration; no property animates.
  await expect(panel).toHaveCSS('transition-property', 'none')
  await expect(panel).toHaveCSS('opacity', '1')
  await page.screenshot({ path: testInfo.outputPath('navigation-polish.png'), fullPage: true })
})

test('space disclosure, semantic breadcrumbs and compact toolbar actions remain consistent', async ({ page }, testInfo) => {
  await fixture(page, { user: { ...member, userRole: 'admin' } })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/spaces')
  const nav = page.locator('.desktop-navigation')
  const spacesToggle = nav.getByRole('button', { name: '空间', exact: true })
  const controlled = await spacesToggle.getAttribute('aria-controls')
  const spaceItems = page.locator(`[id="${controlled}"]`)
  await expect(spacesToggle).toHaveAttribute('aria-expanded', 'true')
  await spacesToggle.click()
  await expect(spaceItems).toHaveAttribute('inert', '')
  await spaceItems.locator('a').filter({ hasText: '我的空间' }).evaluate(el => el.focus())
  await expect(spacesToggle).toBeFocused()
  await page.goto('/space/analyze')
  await expect(nav.getByRole('button', { name: '空间', exact: true })).toHaveAttribute('aria-expanded', 'true')
  await expect(page.locator('.location')).toHaveText(/空间\s*\/\s*空间分析/)

  const actions = page.locator('.toolbar-actions')
  const search = actions.getByRole('link', { name: '图库搜索' })
  const upload = actions.getByRole('link', { name: '上传' })
  const account = actions.getByRole('button', { name: '打开账户菜单' })
  for (const control of [search, upload, account]) {
    await expect(control).toBeVisible()
    expect((await control.boundingBox()).height).toBe(44)
  }
  const positions = await Promise.all([search, upload, account].map(async control => (await control.boundingBox()).y))
  expect(new Set(positions).size).toBe(1)
  await expect(search).toHaveAttribute('href', '/gallery')
  await expect(upload).toHaveAttribute('href', '/upload')
  await account.click()
  const accountDialog = page.getByRole('dialog', { name: '账户' })
  await expect(accountDialog.getByText('测试用户', { exact: true })).toBeVisible()
  await expect(accountDialog.getByText('账号：shell-test')).toBeVisible()
  await expect(accountDialog.getByText('返回官网')).toHaveCount(0)
  await page.screenshot({ path: testInfo.outputPath('account-and-toolbar.png'), fullPage: true })
  await page.keyboard.press('Escape')
  await search.click()
  await expect(page).toHaveURL(/\/gallery$/)
  await page.goto('/space/analyze')
  await page.locator('.toolbar-actions').getByRole('link', { name: '上传' }).click()
  await expect(page).toHaveURL(/\/upload$/)
})

test('breadcrumbs reflect gallery, tools, admin and companion sections', async ({ page }, testInfo) => {
  await fixture(page, { user: { ...member, userRole: 'admin' } })
  await page.setViewportSize({ width: 1440, height: 900 })
  const cases = [
    ['/gallery', /^图库$/],
    ['/admin/users', /管理\s*\/\s*用户管理/],
    ['/model-gateway', testInfo.project.name === 'production-default' ? /^页面不可用$/ : /工具\s*\/\s*模型连接/],
    ['/companion', testInfo.project.name === 'production-default' ? /^页面不可用$/ : /^伙伴$/]
  ]
  for (const [path, expected] of cases) {
    await page.goto(path)
    await expect(page.locator('.location')).toHaveText(expected)
  }
})

test('required smoke screenshots preserve shell hierarchy and landing accent', async ({ page }, testInfo) => {
  await fixture(page, { user: { ...member, userRole: 'admin' } })
  await page.setViewportSize({ width: 1440, height: 900 })
  const pages = [
    ['/space/my', 'space-my'],
    ['/space/analyze', 'space-analyze'],
    ['/admin/users', 'admin-users'],
    ['/', 'landing']
  ]
  pages.splice(2, 0, ['/model-gateway', 'model-gateway'])
  for (const [path, name] of pages) {
    await page.goto(path)
    await expect(page.locator('body')).toBeVisible()
    await page.screenshot({ path: testInfo.outputPath(`${name}-1440.png`), fullPage: true })
  }
  await page.goto('/')
  await expect(page.locator('.landing-hero .landing-kicker')).toHaveCSS('color', 'rgb(56, 80, 122)')
  await page.setViewportSize({ width: 768, height: 900 })
  await page.goto('/spaces')
  await expectNoHorizontalOverflow(page)
  await expect(page.locator('.location > a')).toBeHidden()
  await expect(page.locator('.location > .separator')).toBeHidden()
  await expect(page.locator('.location > [aria-current="page"]').last()).toHaveText('空间管理')
  await page.screenshot({ path: testInfo.outputPath('spaces-768.png'), fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await expectNoHorizontalOverflow(page)
  await expect(page.locator('.location > a')).toBeHidden()
  await expect(page.locator('.location > .separator')).toBeHidden()
  await expect(page.locator('.location > [aria-current="page"]').last()).toHaveText('空间管理')
  await page.screenshot({ path: testInfo.outputPath('spaces-390.png'), fullPage: true })
})

test('feature links expose tools and companion only in enabled builds', async ({ page }, testInfo) => {
  await fixture(page, { user: { ...member, userRole: 'admin' } })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/spaces')
  const nav = page.locator('.desktop-navigation')
  await expect(nav.getByText('管理', { exact: true })).toBeVisible()
  if (testInfo.project.name === 'production-default') {
    await expect(page.locator('.sidebar .presence')).toHaveCount(0)
    await expect(nav.getByText('工具', { exact: true })).toHaveCount(0)
    await page.goto('/model-gateway')
    await expect(page.getByRole('heading', { name: '页面不可用' })).toBeVisible()
    return
  }
  await expect(page.locator('.sidebar .presence')).toBeVisible()
  await nav.getByText('工具', { exact: true }).click()
  await nav.getByRole('link', { name: '模型连接', exact: true }).click()
  await expect(page.locator('.gateway-hero h1')).toBeVisible()
  const colors = await page.locator('.gateway-hero h1').evaluate(el => ({
    // eslint-disable-next-line no-undef
    heading: getComputedStyle(el).color,
    // eslint-disable-next-line no-undef
    container: getComputedStyle(el.closest('.gateway-hero')).color
  }))
  expect(colors.heading).toBe(colors.container)
  await page.screenshot({ path: testInfo.outputPath('gateway.png'), fullPage: true })
})

const query = '蓝色的窗口'
const cloud = { assetId: 1, kind: 'IMAGE', origin: 'CLOUD', fileName: '流量趋势.png',
  pictureId: 501, thumbnailUrl: '/fixture/cloud.png', width: 800, height: 400, reason: '蓝色趋势图' }
const device = { assetId: 2, kind: 'IMAGE', origin: 'DEVICE', deviceName: '书房电脑', fileName: '运行记录.png',
  pictureId: 999, thumbnailUrl: 'https://device.lipicturecloud.local/forbidden.png', reason: '窗口中显示运行记录' }
const pdf = { assetId: 3, kind: 'PDF', origin: 'CLOUD', fileName: '月报.pdf', documentId: 901,
  pages: [{ pageNo: 4, evidence: '本月流量统计' }], thumbnailUrl: '/forbidden.png' }
const text = { assetId: 4, kind: 'TEXT', origin: 'CLOUD', fileName: '说明.txt', format: 'TXT', documentId: 901,
  sections: [{ blockNo: 7, exact: true, offset: 0, length: 2, evidence: 'abcdef' }], thumbnailUrl: '/forbidden.png' }
const mixed = [cloud, device, pdf, text].map(item => ({ ...item, capturedAt: '2026-12-01T08:00:00Z' }))

async function chart(page) {
  const png = await page.evaluate(() => {
    const canvas = globalThis.document.createElement('canvas')
    canvas.width = 800
    canvas.height = 400
    const ctx = canvas.getContext('2d')
    ctx.fillStyle = '#e9f2fe'
    ctx.fillRect(0, 0, 800, 400)
    ctx.fillStyle = '#386db7'
    ;[90, 140, 110, 230, 200, 265, 310].forEach((h, i) => ctx.fillRect(60 + 100 * i, 355 - h, 75, h))
    return canvas.toDataURL().split(',')[1]
  })
  return Buffer.from(png, 'base64')
}

async function capture(page, info, name) {
  for (const [width, height] of [[1440, 900], [824, 742]]) {
    await page.setViewportSize({ width, height })
    await expectNoHorizontalOverflow(page)
    if (name === 'mixed') {
      const image = page.locator('.result img')
      const box = await image.boundingBox()
      expect(box.width / box.height).toBeCloseTo(2, 1)
      await expect(image).toHaveCSS('object-fit', 'contain')
    }
    await page.screenshot({ path: info.outputPath(name + '-' + width + 'x' + height + '.png'), animations: 'disabled' })
  }
}

const records = new WeakMap()
async function monitor(page, baseURL, response) {
  const report = { requests: [], blocked: [], errors: [], bridge: [], images: [] }
  records.set(page, report)
  page.on('pageerror', error => report.errors.push(error.message))
  page.on('console', message => {
    const warning = message.text()
    if (!warning.includes('[Vue warn]')) return
    report.errors.push(warning)
  })
  await page.exposeFunction('recordBridge', method => report.bridge.push(method))
  await page.addInitScript(() => {
    const chrome = globalThis.chrome ??= {}
    chrome.webview = {
      postMessage: () => globalThis.recordBridge('postMessage'),
      addEventListener: () => globalThis.recordBridge('addEventListener')
    }
  })
  await page.route('**/*', async route => {
    const req = route.request()
    const url = new URL(req.url())
    const { origin, pathname: path, search } = url
    const method = req.method()
    const entry = { method, origin, path, search, type: req.resourceType() }
    if (path !== '/api/user/login' && !req.headers()['content-type']?.startsWith('multipart/') && req.postData()) entry.body = req.postData()
    report.requests.push(entry)
    if (origin === baseURL) {
      if (method === 'GET' && req.isNavigationRequest() && !path.startsWith('/api/')) return route.fallback()
      if (method === 'GET' && search === '?import' && /^\/images\/mosaic\/(travel|architecture|nature|city)\.jpg$/.test(path)) return route.continue()
      if (method === 'GET' && /^\/(assets|src|@vite|@id|@fs|node_modules|\.vite|pdf-assets)\//.test(path)) return route.continue()
      if (await response(route, method + ' ' + path, url, report)) return
    }
    report.blocked.push(entry)
    await route.abort()
  })
  return report
}

test.afterEach(async ({ page }, info) => {
  const report = records.get(page)
  if (!report) return
  report.images = await page.locator('.result img').evaluateAll(images => images.map(img => img.getAttribute('src')))
  const redacted = report.requests.map(r => {
    if (r.path === '/api/recall/searches') return { ...r, body: undefined }
    if (r.path === '/api/ai/chat/clear') return { ...r, search: undefined }
    return r
  })
  await writeFile(info.outputPath('network.json'), JSON.stringify({ ...report, requests: redacted }, null, 2))
  expect(report.blocked).toEqual([])
  expect(report.bridge).toEqual([])
  expect(report.errors).toEqual([])
})

// Minimal four-page vector PDF, independent of any backend or sample file.
function fourPages() {
  const stream = '0 0 1 rg 10 10 40 40 re f'
  const objects = ['<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R 6 0 R] /Count 4 >>',
    ...Array(4).fill('<< /Type /Page /Parent 2 0 R /MediaBox [0 0 320 240] /Contents 7 0 R >>'),
    '<< /Length ' + stream.length + ' >>\nstream\n' + stream + '\nendstream']
  let body = '%PDF-1.4\n', table = 'xref\n0 8\n0000000000 65535 f \n'
  objects.forEach((obj, i) => {
    table += String(body.length).padStart(10, '0') + ' 00000 n \n'
    body += (i + 1) + ' 0 obj\n' + obj + '\nendobj\n'
  })
  return Buffer.from(body + table + 'trailer\n<< /Size 8 /Root 1 0 R >>\nstartxref\n' + body.length + '\n%%EOF\n')
}

const related = { blockNo: 9, exact: false, offset: 0, length: 0, evidence: '可能有关的内容' }
const split = { blockNo: 8, exact: true, offset: -3, length: 6, evidence: 'defabc' }
const batch = [...mixed, { ...device, assetId: 5, thumbnailUrl: '/forbidden.png' },
  { ...cloud, assetId: 6, pictureId: 502, thumbnailUrl: null },
  { ...text, assetId: 7, format: 'MD', fileName: '索引.md', sections: [related], morePages: 2 },
  { ...text, assetId: 8, format: 'DOCX', fileName: '清单.docx', sections: [split], morePages: 3 },
  { ...text, assetId: 9, sections: [] }, { ...pdf, assetId: 10, pages: [] },
  { ...cloud, assetId: 11, thumbnailUrl: '/fixture/broken.png' }, { ...text, assetId: 12 }]

async function webFixture(page, baseURL, options = {}) {
  const png = await chart(page)
  let posts = 0, reads = 0, status = options.status || 200
  return monitor(page, baseURL, async (route, key, url) => {
    const ok = async data => { await route.fulfill({ json: { code: 0, data } }); return true }
    const file = async (body, contentType) => { await route.fulfill({ body, contentType }); return true }
    switch (key) {
      case 'GET /api/user/current':
        if (status === 200) return ok(options.user === undefined ? member : options.user)
        await route.fulfill({ status, json: { code: 50000, message: '未就绪' } })
        return true
      case 'POST /api/user/login': status = 200; return ok(member)
      case 'POST /api/user/logout': status = 401; return ok(true)
      case 'POST /api/space/list/page/vo': return ok({ current: 1, size: 20, records: options.spaces || [], total: options.spaces?.length || 0 })
      case 'GET /api/workspace/summary':
        if (options.respond) return options.respond(route, key, ok)
        return ok({ complete: true, recallEnabled: true, spaces: [] })
      case 'GET /api/space/list/level': return ok([])
      case 'POST /api/spaceUser/list/my': return ok(options.memberships || [])
      case 'GET /fixture/cloud.png': return file(png, 'image/png')
      case 'GET /fixture/broken.png': return file('broken', 'image/png')
      case 'GET /api/picture/get/vo': return ok(options.picture || { id: 501, name: cloud.fileName, url: cloud.thumbnailUrl, spaceId: null, reviewStatus: 1 })
      case 'GET /api/picture/tag_category': return ok({ tagList: [], categoryList: options.categories || [] })
      case 'POST /api/recall/searches': return ok({ searchId: 's' + (++posts), view: 'one' })
      case 'GET /api/recall/searches/s1':
      case 'GET /api/recall/searches/s2':
        if (url.searchParams.get('view') === 'one') {
          if (++reads === 1) return ok({ done: false, items: [] })
          return ok({ done: true, items: mixed })
        }
        if (url.searchParams.get('cursor') === '12') return ok({ items: [{ ...cloud, assetId: 13 }], done: true, shownCount: 13, totalCount: 13 })
        return ok({ items: batch, done: true, shownCount: 12, nextCursor: 12, hasMore: true, totalCount: 13 })
      case 'GET /api/document/get/vo': return ok(options.pdf ? { format: 'PDF', name: pdf.fileName } : { format: 'TXT', name: text.fileName })
      case 'GET /api/document/901/file': return file(fourPages(), 'application/pdf')
      case 'GET /api/document/901/content': return ok({ name: text.fileName, format: 'TXT',
        blocks: Array.from({ length: 30 }, (_, i) => ({ no: i + 1, type: 'p', text: 'abcdef', joined: i === 7 })) })
      default: return options.respond?.(route, key, ok) || false
    }
  })
}

const pdfUrl = '/document/901?page=4'
test.describe('P2-B', () => workspaceTests(webFixture))
test.describe('P2-C', () => spaceDetailTests(webFixture, fourPages, signIn))
test.describe('P2-D', () => mySpaceTests(monitor, fourPages, signIn))
const startUrl = '/document/901/read?block=7&at=0&len=2'
const splitUrl = '/document/901/read?block=8&at=-3&len=6'
const relatedUrl = '/document/901/read?block=9'

async function signIn(page) {
  await page.getByLabel('账号', { exact: true }).fill('shell-test')
  await page.getByLabel('密码', { exact: true }).fill('test-only')
  await page.getByRole('button', { name: '登录', exact: true }).click()
}

test('P0 网页无桌面模块，混排、键盘、缓存与翻页复用查询', async ({ page, baseURL }, info) => {
  const report = await webFixture(page, baseURL)
  const searches = () => report.requests.filter(r => r.path.startsWith('/api/recall/'))
  await page.goto('/space/my')
  const actions = page.locator('.space-actions a')
  await expect(actions).toHaveText(['进入绫页找回', '+ 创建空间'])
  await expect(page.locator('.my-space-page')).toHaveAttribute('data-state', 'no-spaces')
  await expect(page.getByRole('heading', { name: '从第一个空间开始' })).toBeVisible()
  await expect(page.locator('.space-card, .first-upload, .ai-section')).toHaveCount(0)
  await capture(page, info, 'space')
  await actions.first().focus()
  await page.keyboard.press('Tab')
  await expect(actions.last()).toBeFocused()
  await page.keyboard.press('Shift+Tab')
  await page.keyboard.press('Enter')
  const input = page.locator('#recall-query')
  await expect(input).toBeFocused()
  await input.fill(query)
  expect(searches()).toHaveLength(0)
  await input.press('Enter')
  const cards = page.locator('.result')
  await expect(cards).toHaveCount(4)
  const image = cards.first().locator('img')
  await expect(image).toBeVisible()
  await expect(cards.first().locator('a')).toHaveAttribute('href', '/picture/501')
  await expect(cards.nth(1)).toContainText('书房电脑')
  await expect(cards.nth(1)).toContainText(device.reason)
  await expect(cards.nth(1)).toContainText('回来源电脑查看')
  await expect(cards.nth(1).locator('a,img')).toHaveCount(0)
  await expect(page.locator('.result img')).toHaveCount(1)
  await expect(page.locator('#recall-results')).not.toContainText(/留下|私人/)
  await expect(cards.nth(2).locator('a')).toHaveCount(2)
  for (const link of await cards.nth(2).locator('a').all()) await expect(link).toHaveAttribute('href', pdfUrl)
  for (const link of await cards.nth(3).locator('a').all()) await expect(link).toHaveAttribute('href', startUrl)
  await expect(cards.nth(3).locator('.text-more')).toHaveCount(0)
  await expect.poll(() => image.evaluate(el => el.naturalWidth)).toBe(800)
  await capture(page, info, 'mixed')
  report.mixedSources = await page.locator('.result img').evaluateAll(images => images.map(el => el.getAttribute('src')))
  expect(report.mixedSources).toEqual(['/fixture/cloud.png'])
  const many = page.getByRole('tab', { name: '看同类' })
  const one = page.getByRole('tab', { name: '找一张' })
  await many.click()
  await expect(cards).toHaveCount(12)
  await expect(page.locator('.result img')).toHaveCount(1)
  await expect(page.locator('a[href="/picture/999"]')).toHaveCount(0)
  await expect(page.locator('a[href="/picture/502"]')).toHaveCount(1)
  await expect(page.getByLabel('查看《索引.md》的相关段落')).toHaveAttribute('href', relatedUrl)
  await expect(page.getByLabel('查看《清单.docx》的命中段落')).toHaveAttribute('href', splitUrl)
  for (const word of ['文本文件', 'Markdown 文档', 'Word 文档', 'defabc', related.evidence, '相关段落', '另已定位 3 处', '另有 2 段可能相关']) {
    await expect(page.locator('#recall-results')).toContainText(word)
  }
  await expect(page.locator('.text-more')).toHaveCount(2)
  for (const extra of await page.locator('.text-more').all()) await expect(extra).toHaveCSS('display', 'block')
  for (const i of [8, 9]) await expect(cards.nth(i).locator('a')).toHaveCount(0)
  const brokenRequests = () => report.requests.filter(r => r.path === '/fixture/broken.png').length
  expect(brokenRequests()).toBe(1)
  await page.getByRole('button', { name: '继续看' }).click()
  await expect(cards).toHaveCount(13)
  await expect(page.locator('.result img')).toHaveCount(2)
  expect(brokenRequests()).toBe(1)
  await one.click()
  await expect(cards).toHaveCount(4)
  await many.click()
  await expect(cards).toHaveCount(13)
  expect(searches().map(r => [r.method, r.path, Object.fromEntries(new URLSearchParams(r.search))])).toEqual([
    ['POST', '/api/recall/searches', {}],
    ...['one', 'one', 'many', 'many'].map((view, i) => ['GET', '/api/recall/searches/s1', { view, cursor: i === 3 ? '12' : '0' }])
  ])
  await page.getByRole('button', { name: '找图', exact: true }).click()
  await expect(cards).toHaveCount(4)
  expect(searches().filter(r => r.method === 'POST').map(r => JSON.parse(r.body))).toEqual([{ query }, { query }])
  expect(searches().at(-1).path).toBe('/api/recall/searches/s2')
  await cards.first().locator('a').click()
  await expect(page).toHaveURL(baseURL + '/picture/501')
  await expect(page.locator('.pic-name')).toHaveText(cloud.fileName)
})

test('P0 无模块时直达不可用，原创建、上传与退出重登可用', async ({ page, baseURL }) => {
  await webFixture(page, baseURL)
  for (const path of ['/desktop/devices', '/desktop/folders']) {
    await page.goto(path)
    await expect(page.locator('.unavailable')).toBeVisible()
  }
  await page.goto('/space/my')
  await page.locator('.space-actions a[href="/space/create"]').click()
  await expect(page.locator('.create-page')).toBeVisible()
  await page.goto('/upload')
  await expect(page.locator('.upload-page')).toBeVisible()
  await page.goto('/recall')
  await page.locator('#recall-query').fill(query)
  await page.getByRole('button', { name: '打开账户菜单' }).click()
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await expect(page).toHaveURL(baseURL + '/login')
  await signIn(page)
  await page.locator('.space-actions a[href="/recall"]').click()
  await expect(page.locator('#recall-query')).toHaveValue('')
  await expect(page.locator('.result')).toHaveCount(0)
})

for (const target of ['/space/my', '/recall', pdfUrl, startUrl, splitUrl, relatedUrl]) {
  test('P0 登录与刷新保留定位 ' + target, async ({ page, baseURL }) => {
    const report = await webFixture(page, baseURL, { status: 401, pdf: target === pdfUrl })
    await page.goto(target)
    await expect(page.locator('.auth-form')).toBeVisible()
    report.redirect = new URL(page.url()).searchParams.get('redirect')
    expect(report.redirect).toBe(target)
    expect(report.requests.filter(r => r.path.startsWith('/api/')).map(r => r.path)).toEqual(['/api/user/current'])
    await expect(page.locator('.my-space-page,.reader,.recall-page')).toHaveCount(0)
    await signIn(page)
    for (const refresh of [false, true]) {
      if (refresh) await page.reload()
      await expect(page).toHaveURL(baseURL + target)
      report.destination = page.url().slice(baseURL.length)
      if (target === '/space/my') await expect(page.locator('.my-space-page')).toBeVisible()
      else if (target === '/recall') await expect(page.locator('#recall-query')).toBeFocused()
      else if (target === pdfUrl) {
        await expect(page.getByTestId('pdf-page')).toHaveAttribute('data-page', '4', { timeout: 12000 })
        await expect(page.getByTestId('pdf-page')).toBeVisible()
      } else {
        const first = page.locator(target === relatedUrl ? '#b9' : '#b7')
        await expect(first).toBeFocused()
        await expect(first).toBeInViewport()
        await expect(page.locator('.text-document mark')).toHaveText(target === relatedUrl ? [] : target === startUrl ? ['ab'] : ['def', 'abc'])
        if (target === splitUrl) await expect(page.locator('#b8 mark')).toHaveText('abc')
      }
    }
  })
}
