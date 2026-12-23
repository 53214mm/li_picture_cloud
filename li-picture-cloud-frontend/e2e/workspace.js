import { expect, test } from '@playwright/test'

const member = { id: '9007199254740999', userName: '示例用户', userRole: 'user', userAccount: 'fixture-only' }
const room = { id: '31', userId: member.id, spaceName: '海岸手记', spaceLevel: 0, spaceType: 0,
  totalCount: 0, totalSize: 0, maxCount: 100, maxSize: 104857600 }
const screens = [[1440, 900], [824, 742], [375, 812], [320, 700]]
const navigation = page => page.getByRole('navigation', { name: '主导航' })
const tools = page => navigation(page).getByRole('button', { name: '工具' })
const account = page => page.getByRole('button', { name: '打开账户菜单' })
const dialog = page => page.getByRole('dialog')
const task = page => page.getByRole('button', { name: '绫页任务' })
const snapshot = (page, info, name) => page.screenshot({ path: info.outputPath(name + '.png'), animations: 'disabled' })

async function respond(route, key, ok) {
  if (key === 'GET /api/companion/me') return ok({ companion: null })
  if (key === 'GET /api/space/get/vo') return ok(room)
  if (key === 'GET /api/workspace/summary') return ok({ complete: false, spaces: [] })
  if (key === 'POST /api/spaceUser/permissions') return ok(['picture:view', 'picture:upload'])
  if (key === 'POST /api/picture/list/page/vo/cache') return ok({ records: [], total: 0 })
  return false
}

async function tabTo(page, target, key = 'Tab') {
  await expect(target).toBeVisible()
  for (let i = 0; i < 15 && !await target.evaluate(el => el.matches(':focus')); i++) await page.keyboard.press(key)
  await expect(target).toBeFocused()
}

async function checkShell(page) {
  await expect(navigation(page)).toHaveCount(1)
  await expect(page.locator('.sidebar,.bottom-navigation,.location')).toHaveCount(0)
  await expect(page.locator('main')).toHaveCount(1)
  await expect(page.locator('#workspace-main')).toHaveCount(1)
  await expect(page.locator('a[href="#workspace-main"]')).toHaveCount(1)
  await expect(navigation(page).getByRole('link', { name: '我的空间', exact: true })).toHaveAttribute('href', '/space/my')
  await expect(navigation(page).getByRole('link', { name: '公共图库' })).toHaveAttribute('href', '/gallery')
  await expect(page.locator('[aria-label="绫页任务"]')).toHaveCount(0)
  await expect(page.locator('.workspace-toolbar')).not.toContainText('任务')
}

async function checkWidth(page, width, height) {
  await page.setViewportSize({ width, height })
  await expect(tools(page)).toBeVisible()
  await expect(account(page)).toBeVisible()
  const bar = page.locator('.workspace-toolbar')
  await expect(bar.locator('a[href="/upload"]')).toHaveCount(width <= 600 ? 0 : 1)
  const geometry = await bar.evaluate(el => {
    const box = el.getBoundingClientRect()
    const children = [...el.querySelectorAll('a,button')].filter(control => control.getClientRects().length)
    const rects = children.map(control => control.getBoundingClientRect())
    const doc = el.ownerDocument.documentElement
    return { height: box.height, width: doc.clientWidth, scrollWidth: doc.scrollWidth,
      outside: rects.some(b => b.left < 0 || b.right > doc.clientWidth || b.y < box.y || b.bottom > box.bottom),
      rows: Math.max(...rects.map(b => b.top)) >= Math.min(...rects.map(b => b.bottom)),
      overlap: rects.some((b, i) => rects.slice(i + 1).some(other => b.right > other.left + 0.5 && b.left < other.right - 0.5)) }
  })
  expect(geometry, 'toolbar at width ' + width).toMatchObject({ width, scrollWidth: width, outside: false, rows: false, overlap: false })
  return geometry
}

export function workspaceTests(webFixture) {
  const start = (page, baseURL, options) => {
    const fixture = { user: member, spaces: [room], pdf: true, respond, ...options }
    return webFixture(page, baseURL, { ...fixture, respond(route, key, ok) {
      if (key !== 'GET /api/workspace/summary' || new URL(page.url()).pathname !== '/space/my') return fixture.respond(route, key, ok)
      const rows = [...fixture.spaces, ...(fixture.memberships || []).map(m => m.space)]
      return ok({ complete: true, recallEnabled: true, spaces: rows.map(s => ({
        spaceId: s.id, group: s.userId === member.id ? 'owned' : 'joined', canUpload: s.userId === member.id,
        originals: 0, ready: 0, preparing: 0, failed: 0, unclassified: 0
      })) })
    } })
  }

  test('B1 五页共用横栏，匿名图片和图库仍为公开页', async ({ page, baseURL }, info) => {
    const studio = { ...room, id: '32', spaceType: 1, spaceName: '工作室' }
    const invited = { ...studio, id: '33', userId: '43', spaceName: '协作小组' }
    const report = await start(page, baseURL, { spaces: [room, studio], memberships: [{
      userId: member.id, spaceId: invited.id, space: invited, spaceRole: 'viewer'
    }] })
    for (const [url, ready, name] of [
      ['/space/my', '.space-card', 'home'], ['/space/31', '.picture-list', 'space'],
      ['/recall', '#recall-query', 'recall'], ['/picture/501', '.main-image', 'picture'],
      ['/document/901?page=4', '[data-page="4"]', 'pdf']
    ]) {
      await page.goto(url)
      if (name === 'home') await expect(page.locator(ready)).toHaveCount(3)
      await expect(page.locator(ready).first()).toBeVisible({ timeout: 12000 })
      await checkShell(page)
      for (const [width, height] of screens) {
        await checkWidth(page, width, height)
        await snapshot(page, info, name + '-' + width)
      }
    }
    expect(report.requests.filter(r => /recall|task|conversation/.test(r.path) && r.path.startsWith('/api/'))).toEqual([])
    await page.route('**/api/user/current', route => route.fulfill({ json: { code: 0, data: null } }))
    for (const [url, ready] of [['/picture/501', '.main-image'], ['/gallery', '.gallery-page']]) {
      await page.goto(url)
      await expect(page.locator('.public-layout ' + ready)).toBeVisible()
      await expect(page.locator('.app-layout,.workspace-toolbar')).toHaveCount(0)
    }
  })

  test('B1 图片来源仅取本次回包，切图、失权与迟到结果不沿用高亮', async ({ page, baseURL }, info) => {
    const report = await start(page, baseURL)
    const current = navigation(page).locator('[aria-current]')
    const pending = new Map()
    const seen = []
    await page.route('**/api/picture/get/vo?*', async route => {
      const id = new URL(route.request().url()).searchParams.get('id')
      seen.push(id)
      const json = await new Promise(resolve => pending.set(id, resolve))
      await route.fulfill({ json })
    })
    const load = async (id, data) => {
      await expect.poll(() => pending.has(id)).toBe(true)
      pending.get(id)(data ? { code: 0, data: { id, name: '图片 ' + id, url: '/fixture/cloud.png', ...data } }
        : { code: 40101, message: '无权查看' })
    }
    const switchTo = async id => {
      // Drive one mounted router through browser history. Query hints deliberately contradict the response.
      await page.evaluate(id => {
        const { history } = globalThis
        history.replaceState(history.state, '', '/picture/' + id + '?from=gallery')
        globalThis.dispatchEvent(new globalThis.PopStateEvent('popstate', { state: history.state }))
      }, id)
      await expect.poll(() => pending.has(id)).toBe(true)
      await expect(current).toHaveCount(0)
    }
    const verify = async (name, label) => {
      await expect(current).toHaveCount(1)
      await expect(current).toHaveText(label)
      await expect(current).toHaveAttribute('aria-current', 'location')
      for (const width of [1440, 320]) {
        await page.setViewportSize({ width, height: width === 1440 ? 900 : 700 })
        await snapshot(page, info, name + '-' + width)
      }
    }
    await page.goto('/picture/501?spaceId=31')
    await expect(navigation(page)).toBeVisible()
    await expect(current).toHaveCount(0)
    await load('501', { spaceId: null, reviewStatus: 1 })
    await verify('public', '公共图库')
    await switchTo('502')
    await snapshot(page, info, 'switch-loading-320')
    await switchTo('503')
    await load('503', { spaceId: room.id, reviewStatus: 1 })
    await verify('private', '我的空间')
    const late = page.waitForResponse(r => r.url().includes('/picture/get/vo?id=502'))
    await load('502', { spaceId: null, reviewStatus: 1 })
    await (await late).finished()
    await expect(page.locator('.pic-name')).toHaveText('图片 503')
    await expect(current).toHaveText('我的空间')
    await switchTo('504')
    await load('504', { reviewStatus: 1 })
    await expect(page.locator('.pic-name')).toHaveText('图片 504')
    await expect(current).toHaveCount(0)
    await switchTo('505')
    await load('505', { spaceId: null, reviewStatus: 1 })
    await expect(current).toHaveText('公共图库')
    await switchTo('506')
    await load('506', null)
    await expect(page.getByText('无权查看')).toBeVisible()
    await expect(current).toHaveCount(0)
    await snapshot(page, info, 'revoked-320')
    expect(seen).toEqual(['501', '502', '503', '504', '505', '506'])
    report.detailReads = seen.length
    expect(report.requests.filter(r => r.path === '/api/spaceUser/permissions')).toHaveLength(1)
    expect(report.requests.filter(r => r.path === '/api/space/get/vo')).toHaveLength(1)
  })

  test('B1 真实 ID、工具权限、退出与公共上传目标', async ({ page, baseURL }, info) => {
    const report = await start(page, baseURL)
    await page.goto('/space/my')
    await expect(page.getByRole('heading', { name: 'AI 助手' })).toBeVisible()
    await tools(page).click()
    await expect(dialog(page).getByRole('link', { name: '空间管理' })).toHaveAttribute('href', '/spaces')
    await expect(dialog(page).getByRole('link', { name: '空间分析' })).toHaveAttribute('href', '/space/analyze')
    await expect(page.locator('a[href^="/admin"]')).toHaveCount(0)
    await page.keyboard.press('Escape')
    const upload = page.getByRole('link', { name: /图库上传.*默认公共图库.*自建空间/ })
    await expect(upload).toHaveAttribute('href', '/upload')
    await upload.click()
    const target = page.locator('.upload-page select')
    await expect(target.locator('option:checked')).toHaveText(/公共图库/)
    await target.selectOption(room.id)
    await expect(target).toHaveValue(room.id)
    await page.goBack()
    await account(page).click()
    await expect(dialog(page)).toContainText('用户 ID')
    await expect(dialog(page)).toContainText(member.id)
    await expect(dialog(page)).not.toContainText(member.userAccount)
    await snapshot(page, info, 'account')
    await dialog(page).getByRole('button', { name: '退出登录' }).click()
    await expect(page).toHaveURL(baseURL + '/login')
    expect(report.requests.filter(r => r.path === '/api/user/logout')).toHaveLength(1)
    await expect(page.locator('.workspace-toolbar')).toHaveCount(0)
  })

  test('B2 伙伴与管理员分开授权，宽窄屏仅一处，空提供者无停靠点或请求', async ({ page, baseURL }, info) => {
    const enabled = info.project.name === 'development'
    const report = await start(page, baseURL, { user: { ...member, userRole: 'admin' }, spaces: [] })
    await page.goto('/space/my')
    await expect(page.getByRole('heading', { name: '从第一个空间开始' })).toBeVisible()
    await expect(page.locator('.space-card, .first-upload')).toHaveCount(0)
    await expect(page.getByRole('heading', { name: 'AI 助手' })).toHaveCount(0)
    for (const [width, height] of screens) {
      await checkWidth(page, width, height)
      await checkShell(page)
      await expect(page.locator('.workspace-actions > *')).toHaveCount(width > 600 ? 2 : 1)
      await expect(navigation(page).getByRole('link', { name: '伙伴', exact: true })).toHaveCount(enabled && width > 980 ? 1 : 0)
      await tools(page).click()
      await expect(dialog(page).getByRole('link', { name: '用户管理' })).toHaveAttribute('href', '/admin/users')
      await expect(dialog(page).getByRole('link', { name: '图片管理' })).toHaveAttribute('href', '/admin/pictures')
      await expect(dialog(page).locator('a[href="/model-gateway"]')).toHaveCount(enabled ? 1 : 0)
      await expect(dialog(page).getByRole('link', { name: '伙伴', exact: true })).toHaveCount(enabled && width <= 980 ? 1 : 0)
      await expect(page.locator('a[href="/companion"]')).toHaveCount(enabled ? 1 : 0)
      await expect(page.locator('a[href="/upload"]')).toHaveCount(1)
      await expect(task(page)).toHaveCount(0)
      await expect(dialog(page)).not.toContainText('任务')
      await snapshot(page, info, 'tools-' + width)
      await page.keyboard.press('Escape')
      await expect(tools(page)).toBeFocused()
    }
    expect(report.requests.filter(r => r.path.startsWith('/api/')).map(r => r.path).sort())
      .toEqual(['/api/space/list/page/vo', '/api/spaceUser/list/my', '/api/user/current', '/api/workspace/summary'])
  })

  test('B1 空间筛选、公共图库搜索和找回线索互不传递', async ({ page, baseURL }) => {
    const report = await start(page, baseURL)
    const searches = () => report.requests.filter(r => r.path.startsWith('/api/picture/list/')).map(r => JSON.parse(r.body))
    await page.goto('/space/31')
    const input = page.locator('.picture-list input').first()
    await input.fill('窗边')
    await input.press('Enter')
    await expect.poll(() => searches().at(-1)).toMatchObject({ spaceId: room.id, searchText: '窗边' })
    await navigation(page).getByRole('link', { name: '公共图库' }).click()
    const gallery = page.getByRole('searchbox')
    await expect(gallery).toHaveValue('')
    await gallery.fill('落日')
    await gallery.press('Enter')
    await expect.poll(() => searches().at(-1)?.searchText).toBe('落日')
    expect(searches().at(-1)).not.toHaveProperty('spaceId')
    await page.locator('.sidebar .brand').click()
    await page.locator('.my-space-page a[href="/recall"]').click()
    await expect(page.locator('#recall-query')).toHaveValue('')
    await page.locator('#recall-query').fill('手动线索')
    await navigation(page).getByRole('link', { name: '公共图库' }).click()
    await expect(gallery).toHaveValue('')
    expect(report.requests.filter(r => r.path.startsWith('/api/recall/'))).toEqual([])
    expect(searches().some(r => r.searchText === '手动线索')).toBe(false)
  })

  test('B2 断点两侧和 390 回流，测试页注入单个任务按钮', async ({ page, baseURL }, info) => {
    const report = await start(page, baseURL, { user: { ...member, userName: '超长昵称'.repeat(12) } })
    await page.goto('/space/my')
    await expect(page.locator('.space-card')).toBeVisible()
    report.reflow = []
    for (const width of [1366, 390, ...[1250, 1110, 980, 800, 720, 600, 360].flatMap(w => [w + 1, w, w - 1])]) {
      report.reflow.push(await checkWidth(page, width, width === 390 ? 844 : 768))
      if ([390, 1366].includes(width)) await snapshot(page, info, 'reflow-' + width)
    }
    report.reflow.push(await checkWidth(page, 1024, 640))
    await snapshot(page, info, 'reflow-1024')
    if (info.project.name !== 'development') return
    await page.route('**/workspace-slot-test', route => route.fulfill({ contentType: 'text/html',
      body: '<!doctype html><meta charset="utf-8"><div id="app"></div><script type="module" src="/tests/fixtures/workspace-toolbar.mjs"></script>' }))
    await page.route('**/tests/fixtures/workspace-toolbar.mjs', route => route.continue())
    await page.goto('/workspace-slot-test')
    for (const [width, height] of screens) {
      await checkWidth(page, width, height)
      if (width <= 600) {
        await expect(task(page)).toHaveCount(0)
        await tools(page).click()
        await expect(dialog(page).getByText('账户', { exact: true })).toBeVisible()
        await expect(page.locator('.workspace-toolbar')).not.toContainText('绫页任务')
      }
      await expect(task(page)).toHaveCount(1)
      await expect(task(page)).toHaveText(width === 824 ? '任务' : '绫页任务')
      expect(await task(page).evaluate(el => el.nextElementSibling?.matches('.account-button, .account-summary'))).toBe(true)
      await snapshot(page, info, 'slot-' + width)
      if (width <= 600) await page.keyboard.press('Escape')
    }
    expect(report.requests.some(r => r.path.startsWith('/api/') && /task|chat|recall/.test(r.path))).toBe(false)
  })

  const dragPicture = { id: '501', spaceId: room.id, userId: member.id, name: '海岸选图', url: '/fixture/cloud.png' }
  const dropTarget = page => page.locator('.workspace-toolbar .is-drop-target:visible')
  const selectionReads = ['GET /api/picture/get/vo', 'GET /api/space/get/vo']
  const dragRequests = (report, before) => report.requests.slice(before)
    .filter(r => r.path.startsWith('/api/')).map(r => r.method + ' ' + r.path)
  async function grabImage(page, image) {
    await expect(image).toBeVisible()
    await image.scrollIntoViewIfNeeded()
    const box = await image.boundingBox()
    const x = box.x + box.width / 3, y = box.y + box.height / 3
    await page.mouse.move(x, y)
    await page.mouse.down()
    await page.mouse.move(x + 24, y - 10, { steps: 6 })
  }

  async function releaseOn(page, target) {
    const box = await target.boundingBox()
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2, { steps: 10 })
    await page.mouse.up()
  }

  for (const width of [768, 824, 980, 981]) {
    test('B2 伙伴拖图在原页直接松手 ' + width, async ({ page, baseURL }, info) => {
      const enabled = info.project.name === 'development'
      const report = await start(page, baseURL, { picture: dragPicture })
      await page.setViewportSize({ width, height: 742 })
      await page.goto('/picture/501')
      await expect(navigation(page).locator('[aria-current]')).toHaveText('我的空间')
      await expect(page.getByRole('button', { name: '选给绫页' })).toHaveCount(enabled ? 1 : 0)
      await expect(page.locator('.presence:visible')).toHaveCount(enabled && width > 980 ? 1 : 0)
      await expect(dropTarget(page)).toHaveCount(0)
      const before = report.requests.length
      await grabImage(page, page.locator('.main-image'))
      if (enabled) {
        const target = dropTarget(page)
        await expect(target).toHaveCount(1)
        await expect(target).toBeInViewport()
        if (width <= 980) await expect(target).toContainText('绫页')
        await expect(dialog(page)).toHaveCount(0)
        await snapshot(page, info, 'drag-' + width)
        await releaseOn(page, target)
        await expect(dialog(page)).toHaveAccessibleName('和绫页互动')
        await expect(dialog(page).locator('.interaction-picture strong')).toHaveText(dragPicture.name)
        await snapshot(page, info, 'picked-' + width)
        await page.keyboard.press('Escape')
      } else {
        await expect(dropTarget(page)).toHaveCount(0)
        await page.keyboard.press('Escape')
        await page.mouse.up()
      }
      await expect(dialog(page)).toHaveCount(0)
      await expect(dropTarget(page)).toHaveCount(0)
      expect(dragRequests(report, before)).toEqual(enabled ? selectionReads : [])
      await tools(page).click()
      await expect(task(page)).toHaveCount(0)
      await page.keyboard.press('Escape')
      await expect(tools(page)).toBeFocused()
    })
  }

  test('B2 伙伴拖图从滚动后的私有空间列表选图，松手时重验归属', async ({ page, baseURL }, info) => {
    const space = { ...room }
    const report = await start(page, baseURL, { picture: dragPicture, respond(route, key, ok) {
      if (key === 'GET /api/space/get/vo') return ok(space)
      if (key === 'POST /api/picture/list/page/vo/cache') return ok({ records: [dragPicture], total: 1 })
      return respond(route, key, ok)
    } })
    await page.setViewportSize({ width: 824, height: 500 })
    await page.goto('/space/31')
    const image = page.locator('.card-img')
    await expect(image).toBeVisible()
    await image.evaluate(el => el.scrollIntoView({ block: 'center', behavior: 'instant' }))
    await expect(tools(page)).not.toBeInViewport()
    for (const owner of [member.id, '82']) {
      const before = report.requests.length
      await grabImage(page, image)
      if (info.project.name !== 'development') {
        await expect(dropTarget(page)).toHaveCount(0)
        await page.keyboard.press('Escape')
        await page.mouse.up()
        await expect(dialog(page)).toHaveCount(0)
        expect(dragRequests(report, before)).toEqual([])
        break
      }
      await expect(dropTarget(page)).toBeInViewport()
      if (owner === member.id) await snapshot(page, info, 'drag-list-824')
      space.userId = owner
      await releaseOn(page, tools(page))
      const selection = dialog(page).locator('.interaction-picture')
      if (owner === member.id) await expect(selection.locator('strong')).toHaveText(dragPicture.name)
      else {
        await expect(selection.getByRole('alert')).toBeVisible()
        await expect(selection.locator('strong')).toHaveCount(0)
        await snapshot(page, info, 'drag-rejected-824')
      }
      expect(dragRequests(report, before)).toEqual(selectionReads)
      await page.keyboard.press('Escape')
      await expect(dropTarget(page)).toHaveCount(0)
    }
  })

  test('B2 伙伴拖图取消、外来内容、伪票据和换号均不选图，窄屏无新入口', async ({ page, baseURL }, info) => {
    const picture = { ...dragPicture }
    const report = await start(page, baseURL, { picture })
    const image = page.locator('.main-image')
    const transfer = () => page.evaluateHandle(() => new globalThis.DataTransfer())
    const type = 'application/x-lipicturecloud-companion-picture'
    const enabled = info.project.name === 'development'
    await page.setViewportSize({ width: 824, height: 742 })
    for (const candidate of [{ ...dragPicture, userId: '82' }, { ...dragPicture, spaceId: null }, dragPicture]) {
      Object.assign(picture, candidate)
      await page.goto('/picture/501')
      await expect(image).toBeVisible()
      const dataTransfer = await transfer()
      await image.dispatchEvent('dragstart', { dataTransfer })
      const eligible = enabled && candidate === dragPicture
      expect(await dataTransfer.evaluate((data, type) => data.types.includes(type), type)).toBe(eligible)
      await expect(dropTarget(page)).toHaveCount(eligible ? 1 : 0)
      await image.dispatchEvent('dragend', { dataTransfer })
      await expect(dropTarget(page)).toHaveCount(0)
      await dataTransfer.dispose()
    }
    await expect(navigation(page).locator('[aria-current]')).toHaveText('我的空间')
    const before = report.requests.length
    const external = await transfer()
    await external.evaluate((data, type) => {
      data.setData('text/plain', 'outside')
      data.setData(type, '501')
    }, type)
    await tools(page).dispatchEvent('dragover', { dataTransfer: external })
    await expect(dropTarget(page)).toHaveCount(0)
    await tools(page).dispatchEvent('drop', { dataTransfer: external })
    if (enabled) {
      await grabImage(page, image)
      await expect(dropTarget(page)).toBeVisible()
      await page.keyboard.press('Escape')
      await page.mouse.up()
      await expect(dropTarget(page)).toHaveCount(0)
      await expect(dialog(page)).toHaveCount(0)
      const dataTransfer = await transfer()
      await image.dispatchEvent('dragstart', { dataTransfer })
      await dropTarget(page).dispatchEvent('drop', { dataTransfer: external })
      await expect(dropTarget(page)).toHaveCount(0)
      await expect(dialog(page)).toHaveCount(0)
      for (const width of [767, 375]) {
        await page.setViewportSize({ width, height: 742 })
        await image.dispatchEvent('dragstart', { dataTransfer })
        await expect(dropTarget(page)).toHaveCount(0)
        await image.dispatchEvent('dragend', { dataTransfer })
      }
      await page.setViewportSize({ width: 824, height: 742 })
      await image.dispatchEvent('dragstart', { dataTransfer })
      await expect(dropTarget(page)).toBeVisible()
      expect(dragRequests(report, before)).toEqual([])
      const oldTarget = await dropTarget(page).elementHandle()
      await page.evaluate(async () => {
        const { useUserStore } = await import('/src/stores/user.js')
        const user = useUserStore()
        user.currentUser = { ...user.currentUser, id: '82' }
      })
      await expect(dropTarget(page)).toHaveCount(0)
      await expect(navigation(page).locator('[aria-current]')).toHaveText('我的空间')
      const afterChange = report.requests.length
      await oldTarget.dispatchEvent('drop', { dataTransfer })
      await tools(page).dispatchEvent('drop', { dataTransfer })
      expect(dragRequests(report, afterChange)).toEqual([])
      await oldTarget.dispose()
      await dataTransfer.dispose()
    } else expect(dragRequests(report, before)).toEqual([])
    await external.dispose()
    await expect(dialog(page)).toHaveCount(0)
    await expect(task(page)).toHaveCount(0)
    expect(report.requests.filter(r => r.path.startsWith('/api/companion/') || r.path.startsWith('/api/recall/'))).toEqual([])
  })

  test('B2 伙伴头像打开互动，文字进入伙伴页，Esc 回到可见入口', async ({ page, baseURL }, info) => {
    const report = await start(page, baseURL)
    for (const width of [824, 320]) {
      await page.setViewportSize({ width, height: width === 824 ? 742 : 700 })
      await page.goto('/space/my')
      await tabTo(page, tools(page))
      await page.keyboard.press('Enter')
      const mark = dialog(page).getByRole('button', { name: '和绫页互动' })
      const link = dialog(page).getByRole('link', { name: '伙伴', exact: true })
      if (info.project.name !== 'development') {
        await expect(mark).toHaveCount(0)
        await expect(link).toHaveCount(0)
        await page.keyboard.press('Escape')
        await expect(tools(page)).toBeFocused()
        continue
      }
      await tabTo(page, mark)
      await page.keyboard.press('Enter')
      await expect(dialog(page)).toHaveCount(1)
      await expect(dialog(page)).toHaveAccessibleName('和绫页互动')
      await expect(page.getByText(/还没有唤醒伙伴/)).toBeVisible()
      await expect.poll(() => dialog(page).locator('.companion-portrait img').evaluate(el => el.naturalWidth)).toBeGreaterThan(0)
      await snapshot(page, info, 'interaction-' + width)
      await page.keyboard.press('Escape')
      await expect(tools(page)).toBeFocused()
      await expect(page.locator('body')).not.toHaveCSS('overflow', 'hidden')
      await snapshot(page, info, 'return-' + width)
      await page.keyboard.press('Enter')
      await tabTo(page, link)
      await snapshot(page, info, 'partner-link-' + width)
      await page.keyboard.press('Enter')
      await expect(page).toHaveURL(baseURL + '/companion')
      await expect(page.locator('.companion-page')).toBeVisible()
      await expect(dialog(page)).toHaveCount(0)
      await expect(page.locator('.workspace-toolbar')).toHaveCount(0)
    }
    expect(report.requests.filter(r => r.path.startsWith('/api/companion/')).map(r => r.method + ' ' + r.path))
      .toEqual(info.project.name === 'development' ? Array(4).fill('GET /api/companion/me') : [])
  })

  test('B3 减少动效时仍有等待、错误与重试，焦点在窄屏可见', async ({ page, baseURL }, info) => {
    await start(page, baseURL)
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.setViewportSize({ width: 320, height: 700 })
    let release
    const held = new Promise(resolve => { release = resolve })
    await page.route('**/api/space/get/vo?*', async route => {
      await held
      await route.fulfill({ json: { code: 50000, message: '暂时无法读取空间' } })
    }, { times: 1 })
    await page.goto('/space/31')
    await expect(page.getByRole('status')).toContainText('正在加载空间')
    await snapshot(page, info, 'motion-wait')
    release()
    await expect(page.getByRole('alert')).toContainText('暂时无法读取空间')
    const retry = page.getByRole('button', { name: '重新加载空间' })
    await tabTo(page, retry)
    await expect(retry).toHaveCSS('transition-property', 'none')
    await expect(retry).toHaveCSS('outline-width', '3px')
    await snapshot(page, info, 'motion-error')
    await page.keyboard.press('Enter')
    await expect(page.locator('.picture-list')).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
  })

  test('B3 放大字号后导航和菜单仍可达，焦点不压字', async ({ page, baseURL }, info) => {
    const report = await start(page, baseURL)
    await page.goto('/space/my')
    await tabTo(page, tools(page))
    report.zoom = []
    for (const width of [320, 375, 824, 1024, 1440]) {
      await page.setViewportSize({ width, height: 640 })
      for (const percent of [100, 125, 150, 200]) {
        await page.evaluate(size => { globalThis.document.documentElement.style.fontSize = size + '%' }, percent)
        const layout = await page.locator('.workspace-toolbar').evaluate(bar => {
          const boxes = [...bar.querySelectorAll('a,button,.workspace-brand')].map(el => el.getBoundingClientRect())
          const box = bar.getBoundingClientRect()
          const style = globalThis.getComputedStyle(bar.querySelector('.workspace-tools'))
          const avatar = bar.querySelector('.workspace-avatar')
          return {
            inside: boxes.every(b => b.x >= 0 && b.right <= box.right && b.top >= 0 && b.bottom <= box.bottom),
            initialFits: avatar.scrollHeight <= avatar.clientHeight && avatar.scrollWidth <= avatar.clientWidth,
            overlaps: boxes.some((b, i) => boxes.slice(i + 1).some(o =>
              b.right > o.left && o.right > b.left && b.bottom > o.top && o.bottom > b.top)),
            focusOffset: style.outlineOffset
          }
        })
        report.zoom.push({ width, percent, ...layout })
        expect.soft(layout, width + ' @ ' + percent).toMatchObject({ inside: true, initialFits: true, overlaps: false, focusOffset: '3px' })
      }
      if (width === 320) {
        await snapshot(page, info, 'text-200')
        await page.keyboard.press('Enter')
        await tabTo(page, dialog(page).getByRole('button', { name: '退出登录' }), 'Shift+Tab')
        await expect(dialog(page).getByRole('button', { name: '退出登录' })).toBeInViewport()
        expect(await dialog(page).locator('section').first().evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
        await page.keyboard.press('Escape')
        await expect(tools(page)).toBeFocused()
      }
    }
  })

  test('B3 禁用按钮不响应点击和悬停，首末页和空线索各自可辨', async ({ page, baseURL }, info) => {
    const report = await start(page, baseURL)
    await page.emulateMedia({ reducedMotion: 'reduce' })
    const checkDisabled = async button => {
      await expect(button).toBeDisabled()
      await expect(button).toHaveCSS('background-color', 'rgb(241, 242, 238)')
      await button.hover()
      await expect(button).toHaveCSS('cursor', 'not-allowed')
      await expect(button).toHaveCSS('color', 'rgb(100, 109, 116)')
      await expect(button).toHaveCSS('background-color', 'rgb(241, 242, 238)')
      await button.click({ force: true })
    }
    await page.goto('/document/901?page=1')
    const previous = page.getByRole('button', { name: '上一页' })
    const next = page.getByRole('button', { name: '下一页' })
    await expect(page.getByTestId('pdf-page')).toHaveAttribute('data-page', '1')
    await checkDisabled(previous)
    await expect(next).toBeEnabled()
    await snapshot(page, info, 'first-page')
    await page.locator('.controls input').fill('4')
    await page.locator('.controls input').press('Enter')
    await expect(page.getByTestId('pdf-page')).toHaveAttribute('data-page', '4')
    await checkDisabled(next)
    await expect(previous).toBeEnabled()
    await snapshot(page, info, 'last-page')
    await page.goto('/recall')
    const submit = page.getByRole('button', { name: '找图', exact: true })
    await checkDisabled(submit)
    await snapshot(page, info, 'query-empty')
    await page.locator('#recall-query').fill('蓝色的窗口')
    await expect(submit).toBeEnabled()
    await page.mouse.move(0, 0)
    await expect(submit).toHaveCSS('background-color', 'rgb(49, 79, 116)')
    await snapshot(page, info, 'query-ready')
    expect(report.requests.filter(r => r.path.startsWith('/api/recall/'))).toEqual([])
  })

  test('B3 键盘跳转、菜单焦点循环、Esc 返回与背景恢复', async ({ page, baseURL }, info) => {
    await start(page, baseURL)
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.goto('/space/my')
    await expect(page.locator('.space-card')).toBeVisible()
    await page.keyboard.press('Tab')
    await expect(page.locator('.skip-link')).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page.locator('#workspace-main')).toBeFocused()
    await page.keyboard.press('Shift+Tab')
    await expect(account(page)).toBeFocused()
    for (const [opener, name] of [[account(page), 'account'], [tools(page), 'tools']]) {
      await tabTo(page, opener, 'Shift+Tab')
      await expect(opener).toHaveCSS('outline-color', 'rgb(34, 99, 166)')
      await page.keyboard.press('Enter')
      const close = dialog(page).getByRole('button', { name: '关闭菜单' })
      await expect(close).toBeFocused()
      await expect(page.locator('body')).toHaveCSS('overflow', 'hidden')
      await page.locator('.space-card .open-card').evaluate(el => el.focus())
      await expect(close).toBeFocused()
      await page.keyboard.press('Shift+Tab')
      await expect(dialog(page).locator('a,button').last()).toBeFocused()
      await page.keyboard.press('Tab')
      await expect(close).toBeFocused()
      await snapshot(page, info, name + '-focus')
      await page.keyboard.press('Escape')
      await expect(opener).toBeFocused()
      await expect(page.locator('body')).not.toHaveCSS('overflow', 'hidden')
    }
    await page.locator('.space-card .open-card').focus()
    await expect(page.locator('.space-card .open-card')).toBeFocused()
  })

  test('B1 搜索不折行，宽屏保留输入区，窄屏按原有单列回流', async ({ page, baseURL }) => {
    const report = await start(page, baseURL)
    await page.goto('/space/31')
    const group = page.locator('.picture-list .search-box-inline')
    await expect(group).toBeVisible()
    report.search = []
    for (const [width, height] of [...screens, [768, 840], [481, 820], [480, 820]]) {
      await page.setViewportSize({ width, height })
      const measurements = await group.evaluate(box => {
        const button = box.querySelector('button')
        const range = box.ownerDocument.createRange()
        range.selectNodeContents(button)
        return { width: box.ownerDocument.documentElement.clientWidth, buttonLines: range.getClientRects().length,
          inputWidth: box.querySelector('input').offsetWidth, boxWidth: box.offsetWidth, buttonHeight: button.offsetHeight }
      })
      report.search.push(measurements)
      expect(measurements.buttonLines).toBe(1)
      expect(measurements.inputWidth).toBeGreaterThanOrEqual(width >= 768 ? 385 : 260)
      if (width <= 480) expect(measurements.inputWidth).toBe(measurements.boxWidth)
    }
  })

  test('B3 空间和图片两处分享显式打开、关闭、重开，不向站外发请求', async ({ page, baseURL }) => {
    const report = await start(page, baseURL)
    const pic = { id: 501, name: '海岸', url: '/fixture/cloud.png' }
    await page.route('**/api/spaceUser/permissions?*', route =>
      route.fulfill({ json: { code: 0, data: ['picture:view', 'picture:edit'] } }))
    await page.route('**/api/picture/list/page/vo/cache', route =>
      route.fulfill({ json: { code: 0, data: { records: [pic], total: 1 } } }))
    report.localQrStubs = 0
    await page.route('https://api.qrserver.com/**', route => {
      report.localQrStubs++
      return route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" />' })
    })
    for (const url of ['/space/31', '/picture/501']) {
      await page.goto(url)
      if (url === '/space/31') await page.locator('.gallery-card').hover()
      const open = url === '/space/31' ? page.locator('.action-btn.share') : page.getByRole('button', { name: '分享', exact: true })
      const modal = page.locator('.share-overlay')
      await expect(open).toBeVisible()
      await expect(modal).toHaveCount(0)
      for (let cycle = 0; cycle < 2; cycle++) {
        await open.click()
        await expect(modal.locator('input')).toHaveValue(baseURL + '/picture/501')
        await expect(page.locator('.workspace-toolbar')).toHaveAttribute('inert', '')
        const close = modal.getByRole('button', { name: '关闭分享弹窗' })
        await close.focus()
        await expect(close).toBeFocused()
        await close.press('Enter')
        await expect(modal).toHaveCount(0)
        await expect(page.locator('.workspace-toolbar')).not.toHaveAttribute('inert')
      }
    }
    expect(report.localQrStubs).toBeGreaterThan(0)
  })

  test('B3 页面原有全屏层仅隔离外壳，关闭后解除', async ({ page, baseURL }) => {
    await start(page, baseURL)
    await page.goto('/picture/501')
    await page.locator('.main-image').click()
    await expect(page.locator('.workspace-toolbar')).toHaveAttribute('inert', '')
    await expect(page.locator('#workspace-main')).not.toHaveAttribute('inert')
    const close = page.getByRole('button', { name: '退出全屏' })
    await close.focus()
    await page.locator('.workspace-toolbar button').first().evaluate(el => el.focus())
    await expect(close).toBeFocused()
    await page.keyboard.press('Escape')
    await expect(page.locator('.workspace-toolbar')).not.toHaveAttribute('inert')
    await tools(page).focus()
    await expect(tools(page)).toBeFocused()
  })
}
