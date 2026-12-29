import { expect, test } from '@playwright/test'
import { join } from 'node:path'

test.beforeEach(async ({ page }, info) => {
  test.skip(!['desktop-on', 'desktop-off'].includes(info.project.name), '仅运行独立桌面页面构建')
  await page.setViewportSize({ width: 1440, height: 900 })
})

const member = { id: '42', userName: '林竹', userRole: 'user' }
const machine = '书房电脑'
const root = 'D:\\工作资料\\项目截图'
const choice = { path: root, imageCount: 1000, estSeconds: 7000, estCost: 1.2, capped: false }
const active = { sourceStatus: 'ACTIVE', root, ready: 0, pending: 1000, failed: 0, scanning: false }
const current = { id: '81', name: machine, status: 'ACTIVE', source: null }
const button = (page, name) => page.getByRole('button', { name, exact: true })
const hostCalls = page => page.evaluate(() => globalThis.fixture.calls)
const change = (page, event, payload = null) => page.evaluate(([type, value]) =>
  globalThis.fixture.push(type, value), [event, payload])

async function setup(page, baseURL, options = {}) {
  const receipt = { approvals: 0, devices: 0, errors: 0, unexpectedRequests: 0 }
  page.on('pageerror', () => { receipt.errors++ })
  page.on('console', msg => {
    if (msg.text().includes('[Vue warn]') || msg.text().includes(root)) receipt.errors++
  })
  await page.route('**/*', async route => {
    const request = route.request()
    const { origin, pathname } = new URL(request.url())
    if (origin !== baseURL) return route.abort()
    if (request.isNavigationRequest()) {
      const response = await route.fetch({ maxRedirects: 0 })
      const body = (await response.text()).replace(/<link[^>]+https:\/\/fonts\.[^>]+>/g, '')
      return route.fulfill({ response, body })
    }
    if (!pathname.startsWith('/api/')) return route.continue()
    const ok = data => route.fulfill({ json: { code: 0, data } })
    const key = request.method() + ' ' + pathname
    if (key === 'GET /api/user/current') return ok(member)
    if (key === 'GET /api/workspace/summary') return ok({ complete: true, recallEnabled: true, spaces: [] })
    if (key === 'POST /api/space/list/page/vo') return ok({ current: 1, size: 20, records: [], total: 0 })
    if (['POST /api/spaceUser/list/my', 'GET /api/space/list/level'].includes(key)) return ok([])
    if (key === 'GET /api/devices') {
      receipt.devices++
      return ok(options.devices || [current])
    }
    if (/^POST \/api\/device\/pairings\/[A-Z2-9]{8}\/approve$/.test(key)) {
      receipt.approvals++
      return ok({ deviceName: machine })
    }
    receipt.unexpectedRequests++
    return route.fulfill({ status: 404 })
  })

  if (!options.browser) await page.addInitScript(({ settings, name, estimate, source }) => {
    const chrome = globalThis.chrome ??= {}
    let receive
    const state = globalThis.fixture = {
      calls: [], checks: [], paired: settings.paired !== false, verified: settings.verified !== false,
      source: settings.source || null,
      push(type, payload) { receive({ data: JSON.stringify({ type, payload }) }) }
    }
    chrome.webview = {
      addEventListener(_, handler) { receive = handler },
      removeEventListener() { receive = null },
      postMessage({ type, id, payload }) {
        state.calls.push(type)
        if (!id) throw Error()
        const reply = (data, error = null) => queueMicrotask(() => receive({
          data: JSON.stringify({ id, ok: !error, data, error })
        }))
        switch (type) {
          case 'hello': return reply({ session: { verified: state.verified, userId: '42' },
            deviceId: state.paired ? '81' : null, deviceName: state.paired ? name : null,
            boundUserId: state.paired ? '42' : null, source: state.source })
          case 'pair': return reply({ userCode: 'A'.repeat(8), deviceName: name })
          case 'pickFolder': return reply(estimate)
          case 'enableSource':
            state.checks.push({ matches: payload.path === estimate.path, startup: payload.autostart })
            if (settings.result !== 'INTERNAL') state.source = source
            reply({ sourceId: '122' }, settings.result)
            if (state.source) queueMicrotask(() => state.push('statusChanged', state.source))
            return
          case 'recheck': return reply({})
          default: return reply(null, 'UNKNOWN_TYPE')
        }
      }
    }
  }, { settings: options, name: machine, estimate: options.estimate || choice, source: active })
  return receipt
}

async function capture(page, name, narrow = false) {
  for (const [width, height] of [[1440, 900], [824, 742], ...(narrow ? [[390, 844], [320, 700]] : [])]) {
    await page.setViewportSize({ width, height })
    await page.evaluate(() => globalThis.document.fonts.ready)
    await expect.poll(() => page.evaluate(() =>
      globalThis.document.documentElement.scrollWidth <= globalThis.innerWidth)).toBe(true)
    if (process.env.LP_DESKTOP_SHOTS) {
      await page.screenshot({ path: join(process.env.LP_DESKTOP_SHOTS, name + '-' + width + 'x' + height + '.png'),
        animations: 'disabled', fullPage: false })
    }
  }
}

test('@off 默认关闭，空间无入口且直达不探测宿主', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL)
  await page.goto('/space/my')
  await expect(page.locator('.space-actions')).toBeVisible()
  await expect(page.locator('.space-actions a[href^="/desktop/"]')).toHaveCount(0)
  expect(await hostCalls(page)).toEqual([])
  await page.goto('/desktop/folders')
  await expect(page.getByRole('heading', { name: '页面不可用', exact: true })).toBeVisible()
  expect(await hostCalls(page)).toEqual([])
  expect(receipt).toEqual({ approvals: 0, devices: 0, errors: 0, unexpectedRequests: 0 })
})

for (const scenario of [{ browser: true }, { verified: false }]) {
  test('@on ' + (scenario.browser ? '普通网页' : '账号未核实') + '不显示授权入口', async ({ page, baseURL }) => {
    const receipt = await setup(page, baseURL, scenario)
    await page.goto('/space/my')
    await expect(page.locator('.space-actions')).toBeVisible()
    await expect(page.locator('.space-actions a[href="/desktop/folders"]')).toHaveCount(0)
    await page.goto('/desktop/folders')
    await expect(page.getByRole('heading', { name: '页面不可用', exact: true })).toBeVisible()
    if (!scenario.browser) expect(await hostCalls(page)).toEqual(['hello'])
    expect(receipt).toEqual({ approvals: 0, devices: 0, errors: 0, unexpectedRequests: 0 })
  })
}

test('@on 从我的空间核对电脑、取消再开、绑定，选目录取消时零请求', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { paired: false })
  await page.goto('/space/my')
  await page.locator('.space-actions a[href="/desktop/folders"]').click()
  const pair = button(page, '核对并绑定')
  await expect(pair).toBeVisible()
  await capture(page, '01-绑定')
  await pair.click()
  await expect(page.getByRole('dialog')).toContainText(machine)
  await expect(button(page, '取消')).toBeFocused()
  await capture(page, '02-核对')
  await page.keyboard.press('Escape')
  await expect(pair).toBeFocused()
  expect(receipt.approvals).toBe(0)
  await pair.click()
  await button(page, '确认绑定').click()
  await expect.poll(() => receipt.approvals).toBe(1)
  await page.evaluate(() => { globalThis.fixture.paired = true })
  await change(page, 'paired', { deviceId: current.id })
  const pick = button(page, '选择文件夹')
  await expect(pick).toBeVisible()
  await capture(page, '03-选择文件夹')
  await pick.click()
  await expect(page.getByText(root, { exact: true })).toBeVisible()
  await expect(page.getByRole('checkbox')).toBeChecked()
  await capture(page, '04-确认授权', true)
  await page.getByRole('checkbox').focus()
  await page.keyboard.press('Tab')
  await expect(button(page, '取消')).toBeFocused()
  await page.keyboard.press('Tab')
  const confirm = button(page, '确认并开启整理')
  await expect(confirm).toBeFocused()
  await expect.poll(() => confirm.evaluate(el => {
    const rect = el.getBoundingClientRect()
    return el.contains(globalThis.document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2))
  })).toBe(true)
  if (process.env.LP_DESKTOP_SHOTS)
    await page.screenshot({ path: join(process.env.LP_DESKTOP_SHOTS, '04-键盘-320x700.png') })
  const before = { ...receipt }
  await button(page, '取消').click()
  await expect(pick).toBeFocused()
  expect(receipt).toEqual(before)
  expect(await hostCalls(page)).toEqual(['hello', 'pair', 'hello', 'pickFolder'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

for (const result of [null, 'AUTOSTART_FAILED', 'INTERNAL']) {
  test('@on 确认一次并核对实际结果 ' + (result || '成功'), async ({ page, baseURL }) => {
    const receipt = await setup(page, baseURL, { result })
    await page.goto('/desktop/folders')
    await button(page, '选择文件夹').click()
    if (!result) await page.getByRole('checkbox').uncheck()
    await button(page, '确认并开启整理').click()
    if (result === 'AUTOSTART_FAILED') await expect(page.getByText(/已开启整理，但没能设置自动启动/)).toBeVisible()
    if (result === 'INTERNAL') {
      await expect.poll(() => hostCalls(page)).toContain('recheck')
      await expect(button(page, '选择文件夹')).toBeVisible()
    } else {
      await expect(page.getByText(root, { exact: true })).toBeVisible()
    }
    expect(await page.evaluate(() => globalThis.fixture.checks)).toEqual([{ matches: true, startup: !!result }])
    expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
  })
}

test('@on 长路径、数量上限、键盘与切号清除', async ({ page, baseURL }) => {
  const path = root + '\\设计协作\\年度归档\\移动客户端\\文档交接与验收\\' +
    'Windows 桌面工作区\\易用性走查\\文件夹与图片检索\\' + 'LayoutRegressionCheck'.repeat(4)
  const receipt = await setup(page, baseURL, {
    estimate: { path, imageCount: 200000, estSeconds: 1400000, estCost: 240, capped: true }
  })
  await page.goto('/desktop/folders')
  await button(page, '选择文件夹').click()
  await expect(page.getByText('至少 20 万张')).toBeVisible()
  await expect(page.getByText(path, { exact: true })).toBeVisible()
  await capture(page, '05-长路径', true)
  for (const width of [460, 461, 700, 701, 945, 946]) {
    await page.setViewportSize({ width, height: 742 })
    expect(await page.evaluate(() => globalThis.document.documentElement.scrollWidth <= globalThis.innerWidth)).toBe(true)
  }
  await change(page, 'sessionChanged')
  await expect(page.getByText(path, { exact: true })).toHaveCount(0)
  await expect(page.getByRole('heading', { name: '页面不可用', exact: true })).toBeVisible()
  expect(await page.evaluate(() => [globalThis.location.href, JSON.stringify(globalThis.history.state),
    ...Object.values(globalThis.sessionStorage), ...Object.values(globalThis.localStorage)]
    .some(value => value?.includes('项目截图')))).toBe(false)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})
