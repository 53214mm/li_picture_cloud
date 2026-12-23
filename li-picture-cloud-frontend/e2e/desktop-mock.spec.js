import { expect, test } from '@playwright/test'
import { writeFile } from 'node:fs/promises'

test.beforeEach(async ({ page, baseURL }, info) => {
  test.skip(info.project.name !== 'desktop-mock', '仅在独立模拟构建中运行')
  await page.route('**/*', async route => {
    const req = route.request()
    if (new URL(req.url()).origin !== baseURL || !req.isNavigationRequest()) return route.abort()
    const response = await route.fetch({ maxRedirects: 0 })
    const body = (await response.text()).replace(/<link[^>]+https:\/\/fonts\.[^>]+>/g, '')
    await route.fulfill({ response, body })
  })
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
    await page.screenshot({ path: info.outputPath(name + '-' + width + 'x' + height + '.png'), animations: 'disabled' })
  }
}
async function expectNoHorizontalOverflow(page) {
  expect(await page.evaluate(() => globalThis.document.documentElement.scrollWidth <= globalThis.innerWidth)).toBe(true)
}

const records = new WeakMap()
async function monitor(page, baseURL, response) {
  const report = { requests: [], blocked: [], errors: [], bridge: [], images: [] }
  records.set(page, report)
  page.on('pageerror', error => report.errors.push(error.message))
  page.on('console', message => { if (message.text().includes('[Vue warn]')) report.errors.push(message.text()) })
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
    if (req.postData() && !['/api/user/login', '/api/recall/searches'].includes(path)) entry.body = req.postData()
    report.requests.push(entry)
    if (origin === baseURL) {
      if (method === 'GET' && req.isNavigationRequest() && !path.startsWith('/api/')) return route.fallback()
      if (method === 'GET' && /^\/(assets)\//.test(path)) return route.continue()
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
  await writeFile(info.outputPath('network.json'), JSON.stringify(report, null, 2))
  expect(report.blocked).toEqual([])
  expect(report.bridge).toEqual([])
  expect(report.errors).toEqual([])
})

const call = (page, method, ...args) => page.evaluate(([name, values]) => globalThis.desktopMock[name](...values), [method, args])
const status = page => call(page, 'status')
const changeFlags = (page, values) => call(page, 'set', values)
async function approve(page, name) {
  await call(page, 'capture', name)
  expect(await call(page, 'confirm', name)).toBe(true)
}

async function setup(page, baseURL, auth = 200, manyPage) {
  const png = await chart(page)
  const member = { id: '42', userName: '测试用户', userRole: 'user' }
  let posts = 0
  return monitor(page, baseURL, async (route, key, url) => {
    const ok = async data => { await route.fulfill({ json: { code: 0, data } }); return true }
    switch (key) {
      case 'GET /api/user/current':
        if (auth === 200) return ok(member)
        await route.fulfill({ status: auth, json: { code: 50000, message: '未就绪' } })
        if (auth === 503) auth = 200
        return true
      case 'POST /api/user/login': auth = 200; return ok(member)
      case 'POST /api/user/logout': auth = 401; return ok(true)
      case 'POST /api/space/list/page/vo': return ok({ current: 1, size: 20, records: [], total: 0 })
      case 'GET /api/workspace/summary': return ok({ complete: true, recallEnabled: true, spaces: [] })
      case 'GET /api/space/list/level':
      case 'POST /api/spaceUser/list/my': return ok([])
      case 'POST /api/recall/searches': return ok({ searchId: 's' + (++posts), view: manyPage ? 'many' : 'one' })
      case 'GET /api/recall/searches/s' + posts:
        return ok(manyPage ? await manyPage(url.searchParams.get('cursor')) : { done: true, items: mixed })
      case 'GET /fixture/cloud.png':
      case 'GET /fixture/local.png': await route.fulfill({ contentType: 'image/png', body: png }); return true
      default: return false
    }
  })
}

async function login(page) {
  await page.getByLabel('账号', { exact: true }).fill('shell-test')
  await page.getByLabel('密码', { exact: true }).fill('test-only')
  await page.getByRole('button', { name: '登录', exact: true }).click()
}
async function search(page) {
  const input = page.locator('#recall-query')
  await input.fill(query)
  await input.press('Enter')
  await expect(page.locator('.result')).toHaveCount(4)
}

for (const [key, title] of [['devices', '模拟设备'], ['folders', '模拟本机文件夹']]) {
  test('P0 登录、刷新、撤权和实际标题 ' + title, async ({ page, baseURL }) => {
    const report = await setup(page, baseURL, 401)
    const path = '/desktop/' + key + (key === 'devices' ? '?mode=1&n=2#tab' : '')
    await page.goto(path)
    await expect(page.locator('.auth-form')).toBeVisible()
    report.redirect = new URL(page.url()).searchParams.get('redirect')
    expect(report.redirect).toBe(path)
    expect(report.requests.filter(r => r.path.startsWith('/api/')).map(r => r.path)).toEqual(['/api/user/current'])
    expect((await status(page)).loads).toEqual([])
    await login(page)
    for (const refresh of [false, true]) {
      if (refresh) await page.reload()
      await expect(page).toHaveURL(baseURL + path)
      report.destination = page.url().slice(baseURL.length)
      const heading = page.getByRole('heading', { name: title, exact: true })
      await expect(page.locator('.unavailable')).toBeVisible()
      await changeFlags(page, { desktopReady: true })
      expect((await status(page)).loads).toEqual([])
      await changeFlags(page, { devicesEnabled: true })
      if (key === 'folders') {
        await expect(heading).toHaveCount(0)
        expect((await status(page)).loads).toEqual([])
        await approve(page, 'A')
      }
      await expect(heading).toBeVisible()
      report.title = await heading.innerText()
      expect((await status(page)).loads).toEqual([key])
      if (key === 'folders') {
        await call(page, 'change', 'B')
        await expect(heading).toHaveCount(0)
        expect(await status(page)).toMatchObject({ ready: true, matches: false, local: false })
        expect(await call(page, 'confirm', 'A')).toBe(false)
        await approve(page, 'B')
        expect(await call(page, 'confirm', 'A')).toBe(false)
        await expect(heading).toBeVisible()
        await changeFlags(page, { desktopReady: false })
        await expect(heading).toHaveCount(0)
        await approve(page, 'B')
      }
      await changeFlags(page, { devicesEnabled: false })
      expect(await heading.count()).toBe(0)
      await expect(page.locator('.unavailable')).toBeVisible()
      await expect(heading).toHaveCount(0)
    }
  })
}

test('P0 认证 503 不挂业务，重试后按开关恢复', async ({ page, baseURL }) => {
  await setup(page, baseURL, 503)
  await page.goto('/desktop/devices')
  await expect(page.getByText('无法确认登录状态')).toBeVisible()
  await changeFlags(page, { devicesEnabled: true })
  expect((await status(page)).loads).toEqual([])
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page.locator('h1', { hasText: '模拟设备' })).toBeVisible()
})

test('P2-B 模拟桌面菜单与页面入口分离，换号关闭账户，测试插槽不进包', async ({ page, baseURL }, info) => {
  const report = await setup(page, baseURL)
  await page.goto('/space/my')
  await expect(page.locator('.my-space-page')).toBeVisible()
  await changeFlags(page, { devicesEnabled: true })
  await approve(page, 'ready')
  const nav = page.getByRole('navigation', { name: '主导航' })
  const account = page.getByRole('button', { name: '打开账户菜单' })
  await expect(page.locator('.space-actions a[href="/desktop/folders"]')).toBeVisible()
  for (const [width, height] of [[1440, 900], [824, 742], [375, 812], [320, 700]]) {
    await page.setViewportSize({ width, height })
    await expectNoHorizontalOverflow(page)
    await expect(nav).toHaveCount(1)
    await expect(page.locator('.sidebar,.bottom-navigation,.workspace-toolbar a[href^="/desktop/"]')).toHaveCount(0)
    await expect(page.locator('#workspace-main')).toHaveCount(1)
    const actionLines = await page.locator('.space-actions a').evaluateAll(links => links.map(link => {
      const range = link.ownerDocument.createRange()
      range.selectNodeContents(link)
      return range.getClientRects().length
    }))
    expect(actionLines, 'space action labels at ' + width).toEqual([1, 1, 1, 1])
    if (width === 320 || width === 375) {
      await expect(page.locator('.my-space-page')).toHaveAttribute('data-state', 'no-spaces')
      const centers = await page.locator('.space-actions a').evaluateAll(links => links.map(link => {
        const { top, height } = link.getBoundingClientRect()
        return Math.round(top + height / 2)
      }))
      expect(centers[1]).toBe(centers[0])
      expect(centers[2]).toBeGreaterThan(centers[1])
      expect(centers[3]).toBe(centers[2])
    }
    await page.screenshot({ path: info.outputPath('workspace-' + width + '.png'), animations: 'disabled' })
    const tools = nav.getByRole('button', { name: '工具' })
    await tools.click()
    await expect(page.getByRole('dialog')).not.toContainText('绫页任务')
    await expect(page.locator('dialog a[href^="/desktop/"], [aria-label="绫页任务"]')).toHaveCount(0)
    await page.keyboard.press('Escape')
    await expect(tools).toBeFocused()
  }
  await account.click()
  await expect(page.getByRole('dialog').locator('code')).toHaveText('42')
  await call(page, 'change', '81')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await expect(page.locator('.space-actions a[href="/desktop/folders"]')).toHaveCount(0)
  await account.click()
  await expect(page.getByRole('dialog').locator('code')).toHaveText('81')
  expect(report.requests.some(r => r.path.startsWith('/api/') && /task|chat|recall/.test(r.path))).toBe(false)
})

test('P2-D D13 云空间为空仍按本次设备授权展示范围，同号重登移除本机入口', async ({ page, baseURL }, info) => {
  const report = await setup(page, baseURL)
  await page.goto('/space/my')
  const home = page.locator('.my-space-page')
  await expect(home).toHaveAttribute('data-state', 'no-spaces')
  await expect(home.locator('.device-scope')).toHaveCount(0)
  const links = home.locator('a[href^="/desktop/"]')
  await expect(links).toHaveCount(0)
  await changeFlags(page, { devicesEnabled: true })
  await expect(links).toHaveText(['设备'])
  await expect(home.locator('.device-scope')).toContainText('已授权同步的文字')
  await expect(home.locator('.device-scope')).toContainText('不会读取本机图片或私人记录')
  await approve(page, 'before-login')
  await expect(links).toHaveText(['设备', '本机文件夹'])
  await capture(page, info, 'd-devices')
  await call(page, 'change', '42')
  await expect(links).toHaveText(['设备'])
  await expect(home).toHaveAttribute('data-state', 'no-spaces')
  expect(await call(page, 'confirm', 'before-login')).toBe(false)
  expect(await status(page)).toMatchObject({ ready: true, local: false, matches: false, previews: [], loads: [] })
  for (const path of ['/api/space/list/page/vo', '/api/spaceUser/list/my', '/api/workspace/summary']) {
    expect(report.requests.filter(r => r.path === path)).toHaveLength(2)
  }
  expect(report.requests.filter(r => r.path.startsWith('/api/recall/'))).toEqual([])
})

test('P0 跨端开关、同账号重登、入口顺序与混排', async ({ page, baseURL }, info) => {
  const report = await setup(page, baseURL)
  await page.goto('/space/my')
  const links = page.locator('.space-actions a')
  const original = ['进入绫页找回', '+ 创建空间']
  await expect(links).toHaveText(original)
  await changeFlags(page, { desktopReady: true })
  await expect(links).toHaveText(original)
  await changeFlags(page, { devicesEnabled: true })
  await expect(links).toHaveText([...original, '设备'])
  await changeFlags(page, { unavailable: true })
  await expect(links).toHaveText(original)
  await changeFlags(page, { unavailable: false })
  await approve(page, 'A')
  await expect(links).toHaveText([...original, '设备', '本机文件夹'])
  await call(page, 'change', '81')
  await expect(links).toHaveText([...original, '设备'])
  await call(page, 'change', '42')
  await expect(links).toHaveText([...original, '设备'])
  await approve(page, 'A2')
  await expect(page.locator('.my-space-page')).toHaveAttribute('data-state', 'no-spaces')
  await expect(page.getByRole('heading', { name: '从第一个空间开始' })).toBeVisible()
  await expect(page.locator('.space-card, .first-upload, .ai-section')).toHaveCount(0)
  await expect(page.locator('.device-scope')).toContainText('已授权同步的文字')
  await capture(page, info, 'space')
  await links.first().focus()
  for (const index of [1, 2, 3]) {
    await page.keyboard.press('Tab')
    await expect(links.nth(index)).toBeFocused()
  }
  await page.keyboard.press('Enter')
  await expect(page.locator('h1', { hasText: '模拟本机文件夹' })).toBeVisible()
  await page.goBack()
  await links.first().click()
  await expect(page.locator('#recall-query')).toBeFocused()
  await search(page)
  const local = page.locator('.result').nth(1)
  expect((await status(page)).previews).toEqual([['42', 2, false]])
  await call(page, 'finish', 0, '/fixture/local.png')
  await expect.poll(() => page.locator('.result img').evaluateAll(list => list.map(el => el.naturalWidth))).toEqual([800, 800])
  await expect(local.locator('a')).toHaveCount(0)
  await capture(page, info, 'mixed')
  report.mixedSources = await page.locator('.result img').evaluateAll(images => images.map(el => el.getAttribute('src')))
  expect(report.mixedSources).toEqual(['/fixture/cloud.png', '/fixture/local.png'])
  await changeFlags(page, { devicesEnabled: false })
  await expect(local.locator('img')).toHaveCount(0)
  await expect(local).toContainText('回来源电脑查看')
  await changeFlags(page, { devicesEnabled: true })
  await call(page, 'finish', 1, '')
  await expect(local).toContainText('回来源电脑查看')
  expect(report.requests.filter(r => r.method === 'POST' && r.path === '/api/recall/searches')).toHaveLength(1)
  await page.getByRole('button', { name: '打开账户菜单' }).click()
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await expect(page).toHaveURL(baseURL + '/login')
  await login(page)
  await expect(links).toHaveText([...original, '设备'])
  expect(await status(page)).toMatchObject({ ready: true, matches: false, local: false })
  expect(await call(page, 'confirm', 'A2')).toBe(false)
  await links.first().click()
  await expect(page.locator('#recall-query')).toHaveValue('')
  await search(page)
  await expect(local).toContainText('回来源电脑查看')
  expect((await status(page)).previews).toHaveLength(2)
})

test('P0 同页 A 到 B 不复用能力，忽略旧确认和迟到图片', async ({ page, baseURL }) => {
  const report = await setup(page, baseURL)
  await page.goto('/recall')
  await expect(page.locator('#recall-query')).toBeFocused()
  await search(page)
  const local = page.locator('.result').nth(1)
  await expect(local).toContainText('回来源电脑查看')
  await changeFlags(page, { devicesEnabled: true })
  expect((await status(page)).previews).toEqual([])
  await approve(page, 'A')
  await call(page, 'change', 'B')
  await expect(page.locator('.result')).toHaveCount(0)
  await expect(page.locator('#recall-query')).toHaveValue('')
  await search(page)
  await expect(local).toContainText('回来源电脑查看')
  const before = await status(page)
  expect(before).toMatchObject({ ready: true, matches: false, local: false, previews: [['42', 2, true]] })
  expect(await call(page, 'confirm', 'A')).toBe(false)
  await approve(page, 'B')
  await call(page, 'finish', 1, '/fixture/local.png')
  await expect(local.locator('img')).toHaveAttribute('src', '/fixture/local.png')
  expect(await call(page, 'confirm', 'A')).toBe(false)
  await call(page, 'finish', 0, '/late.png')
  const after = await status(page)
  expect(after).toMatchObject({ matches: true, local: true, previews: [['42', 2, true], ['B', 2, false]] })
  report.sessions = { before, after }
  await expect(local.locator('img')).toHaveAttribute('src', '/fixture/local.png')
  await changeFlags(page, { desktopReady: false })
  await expect(local.locator('img')).toHaveCount(0)
  expect(report.requests.filter(r => r.path === '/api/recall/searches')).toHaveLength(2)
})

test('P0 继续看等待下一页保留 12 张预览，返回后只取第 13 张', async ({ page, baseURL }) => {
  const next = Promise.withResolvers()
  const items = Array.from({ length: 13 }, (_, i) => ({ ...device, assetId: i + 1 }))
  const report = await setup(page, baseURL, 200, cursor => cursor === '0'
    ? { items: items.slice(0, 12), done: true, hasMore: true, nextCursor: 12, shownCount: 12 }
    : next.promise)
  await page.goto('/recall')
  const input = page.locator('#recall-query')
  await expect(input).toBeFocused()
  await changeFlags(page, { devicesEnabled: true })
  await approve(page, 'A')
  await input.fill(query)
  await input.press('Enter')
  const cards = page.locator('.result')
  const images = page.locator('.result img')
  const check = async (count, loaded) => {
    await expect(cards).toHaveCount(count)
    expect((await status(page)).previews).toEqual(items.slice(0, count).map(item => ['42', item.assetId, false]))
    await expect(images).toHaveCount(loaded)
  }
  await check(12, 0)
  await page.evaluate(() => {
    for (let i = 0; i < 12; i++) globalThis.desktopMock.finish(i, '/fixture/local.png')
  })
  await expect.poll(() => images.evaluateAll(list => list.filter(el => el.naturalWidth > 0).length)).toBe(12)
  const request = page.waitForRequest(r => r.url().includes('cursor=12'))
  try {
    await page.getByRole('button', { name: '继续看' }).click()
    await request
    await check(12, 12)
  } finally {
    next.resolve({ items: items.slice(12), shownCount: 13, done: true })
  }
  await check(13, 12)
  await call(page, 'finish', 12, '/fixture/local.png')
  await check(13, 13)
  const searches = report.requests.filter(r => r.path.startsWith('/api/recall/'))
  expect(searches.map(r => [r.method, r.path, Object.fromEntries(new URLSearchParams(r.search))])).toEqual([
    ['POST', '/api/recall/searches', {}],
    ['GET', '/api/recall/searches/s1', { view: 'many', cursor: '0' }],
    ['GET', '/api/recall/searches/s1', { view: 'many', cursor: '12' }]
  ])
})

test('P0 模块存在时保留创建和上传', async ({ page, baseURL }) => {
  await setup(page, baseURL)
  await page.goto('/space/my')
  await page.locator('.space-actions a[href="/space/create"]').click()
  await expect(page.locator('.create-page')).toBeVisible()
  await page.goto('/upload')
  await expect(page.locator('.upload-page')).toBeVisible()
  expect((await status(page)).loads).toEqual([])
})
