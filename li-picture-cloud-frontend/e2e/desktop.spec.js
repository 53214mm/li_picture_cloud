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
  const localText = [root, '其他电脑的目录', ...(options.failures?.items.map(item => item.name) || [])]
  const leaked = text => localText.some(name => text.includes(name) || text.includes(encodeURIComponent(name)))
  page.on('pageerror', () => { receipt.errors++ })
  page.on('console', msg => {
    if (msg.text().includes('[Vue warn]') || leaked(msg.text())) receipt.errors++
  })
  await page.route('**/*', async route => {
    const request = route.request()
    if (leaked(request.url()) || leaked(request.postData() || '')) receipt.errors++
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
    if (key === 'GET /api/user/current') return ok(options.guest ? null : member)
    if (key === 'POST /api/user/login' && options.guest) return ok(member)
    if (key === 'GET /api/picture/tag_category') return ok({ tagList: [], categoryList: [] })
    if (key === 'POST /api/picture/list/page/vo/cache') return ok({ records: [], total: 0 })
    if (key === 'GET /api/workspace/summary') return ok({ complete: true, recallEnabled: true, spaces: [] })
    if (key === 'POST /api/space/list/page/vo') return ok({ current: 1, size: 20, records: [], total: 0 })
    if (['POST /api/spaceUser/list/my', 'GET /api/space/list/level'].includes(key)) return ok([])
    if (key === 'GET /api/devices') {
      receipt.devices++
      if (receipt.devices === options.failRead) return route.abort('connectionreset')
      if (options.noDevices) return route.fulfill({ status: 404, json: { code: 40400 } })
      const steps = options.readings
      return ok(steps ? steps[Math.min(receipt.devices, steps.length) - 1] : options.devices || [current])
    }
    if (options.deleteId && key === 'DELETE /api/devices/' + options.deleteId) {
      receipt.deletions = (receipt.deletions || 0) + 1
      if (options.lost) return route.abort('connectionreset')
      return route.fulfill({ status: 204 })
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
      calls: [], tray: [], checks: [], paired: settings.paired !== false, verified: settings.verified !== false,
      source: settings.source || null, failures: settings.failures,
      push(type, payload) { receive({ data: JSON.stringify({ type, payload }) }) }
    }
    chrome.webview = {
      addEventListener(_, handler) { receive = handler },
      removeEventListener() { receive = null },
      postMessage({ type, id, payload }) {
        if (!id && type === 'recallSubscribe') {
          state.tray.push(type)
          state.push('recallChallenge', { challenge: 'b'.repeat(32) })
          return
        }
        if (!id && ['recallReady', 'recallUnsubscribe'].includes(type) && payload.challenge === 'b'.repeat(32)) {
          state.tray.push(type)
          return
        }
        state.calls.push(type)
        if (!id) throw Error()
        const reply = (data, error = null) => queueMicrotask(() => receive({
          data: JSON.stringify({ id, ok: !error, data, error })
        }))
        switch (type) {
          case 'recallCreate':
            if (settings.queryError) return reply(settings.queryError === 'SEARCH_FAILED' ?
              { message: '服务暂不可用' } : null, settings.queryError)
            return reply({ searchId: 's1', view: 'one' })
          case 'recallGet':
            if (payload.searchId !== 's1') throw Error()
            return reply(settings.resultPage)
          case 'hello': {
            const data = { session: { verified: state.verified, userId: '42' },
              deviceId: state.paired ? '81' : null, deviceName: state.paired ? name : null,
              boundUserId: state.paired ? '42' : null, source: state.source }
            if (settings.holdHello?.includes(state.calls.length)) {
              state.held ??= []
              state.held.push(() => reply(data))
              return
            }
            return reply(data)
          }
          case 'pair': return reply({ userCode: 'A'.repeat(8), deviceName: name })
          case 'pickFolder': return reply(estimate)
          case 'enableSource':
            state.checks.push({ matches: payload.path === estimate.path, startup: payload.autostart })
            if (settings.result !== 'INTERNAL') state.source = source
            reply({ sourceId: '122' }, settings.result)
            if (state.source) queueMicrotask(() => state.push('statusChanged', state.source))
            return
          case 'listFailures': return state.failures ? reply(state.failures) : reply(null, 'INTERNAL')
          case 'retryFailed': {
            const { items } = state.failures
            const count = settings.queued ?? state.failures.retryableTotal
            state.failures = { total: state.failures.total - count, retryableTotal: 0, items: items.filter(row => !row.retryable) }
            state.source.pending += count
            state.source.failed -= count
            state.push('statusChanged', state.source)
            return reply({ count })
          }
          case 'recheck': return reply({})
          case 'pause':
          case 'resume':
            if (settings.holdPause) {
              state.finishPause = () => reply(null, 'NOT_READY')
              return
            }
            state.source.sourceStatus = type === 'pause' ? 'PAUSED' : 'ACTIVE'
            state.push('statusChanged', state.source)
            return reply({})
          case 'removeSource':
            state.source = null
            state.push('previewsInvalidated', null)
            return reply({})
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
  expect(await page.evaluate(() => globalThis.fixture.tray)).toEqual([])
  await page.goto('/recall')
  await expect(page.locator('#recall-query')).toBeVisible()
  expect(await page.evaluate(() => globalThis.fixture.tray)).toEqual([])
  expect(await hostCalls(page)).toEqual([])
  expect(await hostCalls(page)).toEqual([])
  await page.goto('/desktop/folders')
  await expect(page.getByRole('heading', { name: '页面不可用', exact: true })).toBeVisible()
  expect(await hostCalls(page)).toEqual([])
  await page.goto('/desktop/devices')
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

const progress = { ...active, ready: 124, pending: 8 }
const twoFailures = {
  total: 2, retryableTotal: 1,
  items: [
    { name: '码头交接-01.png', hint: '.', code: 'TIMEOUT', retryable: true },
    { name: '码头交接-01.png', hint: '旧稿', code: 'DECODE_ERROR', retryable: false }
  ]
}

test('@on 统计不填零、整理中、额度与本机文字识别', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { source: { ...active, scanning: true } })
  await page.goto('/desktop/folders')
  await expect(page.getByText('待统计', { exact: true })).toHaveCount(3)
  await expect(page.getByText('0 张', { exact: true })).toHaveCount(0)
  await capture(page, '06-统计')
  await change(page, 'statusChanged', progress)
  await page.getByText('识别方式与费用').click()
  await expect(page.getByText('整理中', { exact: true })).toBeVisible()
  await capture(page, '07-进度', true)
  await change(page, 'statusChanged', { ...progress, ocrUnavailable: true, quotaPausedUntil: '2027-01-01T00:05:00Z' })
  await expect(page.getByText(/今天的识别额度已用完/)).toBeVisible()
  await expect(page.getByText(/本机文字识别暂不可用/)).toBeVisible()
  await capture(page, '08-额度与文字识别')
  expect(await hostCalls(page)).toEqual(['hello'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 失败同名与键盘重试，只在本机展示', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { source: { ...progress, failed: 2 }, failures: twoFailures })
  await page.goto('/desktop/folders')
  const rows = page.getByRole('list', { name: '本机失败清单' })
  await expect(rows.getByText('码头交接-01.png')).toHaveCount(2)
  await expect(rows.getByText(/就在授权文件夹里/)).toBeVisible()
  await expect(rows.getByText(/旧稿/)).toBeVisible()
  await capture(page, '09-同名失败', true)
  await page.setViewportSize({ width: 824, height: 742 })
  const retry = button(page, '重试 1 项')
  await retry.focus()
  await page.keyboard.press('Enter')
  await expect(page.getByText('9 张', { exact: true })).toBeVisible()
  await expect(page.getByText('1 张', { exact: true })).toBeVisible()
  await expect(retry).toHaveCount(0)
  await expect(rows.getByText(/检查原图/)).toBeVisible()
  await capture(page, '10-已重试')
  expect(await page.evaluate(() => {
    const text = JSON.stringify([globalThis.localStorage, globalThis.sessionStorage, globalThis.history.state,
      decodeURIComponent(globalThis.location.href)])
    return ['项目截图', '码头交接', '旧稿'].some(piece => text.includes(piece))
  })).toBe(false)
  expect(await hostCalls(page)).toEqual(['hello', 'listFailures', 'retryFailed', 'listFailures'])
  await change(page, 'sessionChanged')
  await expect(page.getByText(/码头交接/)).toHaveCount(0)
  expect(receipt.errors + receipt.unexpectedRequests + receipt.devices).toBe(0)
})

function longFailureList() {
  const items = Array.from({ length: 200 }, (_, i) => ({
    name: i === 0 ? '预览草稿-' + 'long-file-'.repeat(10) + '.png' : '校稿-' + i + '.png',
    hint: null, code: 'DECODE_ERROR', retryable: false
  }))
  return { source: { ...progress, failed: 201 }, queued: 0, failures: { total: 201, retryableTotal: 1, items } }
}

test('@on 只有第 201 项可重试，窄屏可读长名，按执行时零项反馈', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, longFailureList())
  await page.goto('/desktop/folders')
  const rows = page.getByRole('list', { name: '本机失败清单' })
  await expect(rows.getByRole('listitem')).toHaveCount(200)
  await expect(page.getByText(/最新 200 项/)).toBeVisible()
  await capture(page, '13-超出清单', true)
  expect(await rows.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await rows.focus()
  await page.keyboard.press('End')
  await expect(rows.getByText('校稿-199.png')).toBeInViewport()
  await button(page, '重试 1 项').click()
  await expect(page.getByText('当前没有可重试项')).toBeVisible()
  await expect(button(page, '重试 1 项')).toHaveCount(0)
  expect(await hostCalls(page)).toEqual(['hello', 'listFailures', 'retryFailed', 'listFailures'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 失败明细不可用时只显示总数，断盘后无重试', async ({ page, baseURL }) => {
  const source = { ...progress, failed: 2 }
  const receipt = await setup(page, baseURL, { source })
  await page.goto('/desktop/folders')
  await expect(page.getByText('2 张', { exact: true })).toBeVisible()
  await expect(button(page, '重新获取明细')).toBeVisible()
  await capture(page, '11-无明细')
  await page.evaluate(rows => { globalThis.fixture.failures = rows }, twoFailures)
  await button(page, '重新获取明细').click()
  await expect(button(page, '重试 1 项')).toBeVisible()
  for (const override of [{ sourceStatus: 'PAUSED' }, { error: 'QUOTA_EXCEEDED' }, { sourceStatus: 'UNAVAILABLE' }]) {
    await change(page, 'statusChanged', { ...source, ...override })
    await expect(button(page, '重试 1 项')).toHaveCount(0)
  }
  await expect(page.getByText(/以上是上次可用时的记录/)).toBeVisible()
  await capture(page, '12-断盘')
  expect(await hostCalls(page)).toEqual(['hello', 'listFailures', 'listFailures'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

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

const authorised = { ...current, lastSeenAt: '2026-12-28T06:28:00Z',
  source: { id: '122', folderPath: root, status: 'ACTIVE', readyCount: 126 } }
const notebook = { id: '9123456789123456789', name: '随身笔记本', status: 'ACTIVE',
  lastSeenAt: '2026-12-11T09:20:00Z',
  source: { id: '127', folderPath: '其他电脑的目录', status: 'UNAVAILABLE', readyCount: 34 } }
const deviceRows = [authorised, notebook, { ...current, id: '84', name: '已移除设备样本', status: 'REVOKED' }]
const removeLabel = '移除文件夹并清除记录'
const linkTo = (page, name) => page.getByRole('link', { name, exact: true })

test('@on 从设备去本机文件夹再返回，当前电脑按绑定编号判定', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { devices: deviceRows, source: progress })
  await page.goto('/space/my')
  await page.locator('.space-actions a[href="/desktop/devices"]').click()
  await expect(page.getByText('这台电脑', { exact: true })).toHaveCount(1)
  await expect(page.getByText(/已移除设备样本|其他电脑的目录|项目截图|在线/)).toHaveCount(0)
  await expect(page.getByText(/上次连接/)).toHaveCount(2)
  await capture(page, '14-桌面设备', true)
  await linkTo(page, '本机文件夹').click()
  await expect(page.getByText(root, { exact: true })).toBeVisible()
  await linkTo(page, '返回设备').click()
  await expect(button(page, '移除设备 随身笔记本')).toBeVisible()
  await change(page, 'sessionChanged')
  await expect(page.getByText(/随身笔记本|书房电脑/)).toHaveCount(0)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

for (const options of [{ browser: true }, { verified: false }]) {
  test('@on 设备可管理但不标记本机 ' + (options.browser ? '普通网页' : '未核实桌面账号'), async ({ page, baseURL }) => {
    const receipt = await setup(page, baseURL, { ...options, devices: deviceRows, deleteId: notebook.id })
    await page.goto('/space/my')
    await page.locator('.space-actions a[href="/desktop/devices"]').click()
    const remove = button(page, '移除设备 随身笔记本')
    await expect(remove).toBeVisible()
    await expect(page.getByText(/这台电脑|本机文件夹|项目截图|其他电脑的目录|已移除设备样本/)).toHaveCount(0)
    if (options.browser) await capture(page, '15-网页设备')
    await remove.press('Enter')
    const cancel = button(page, '取消')
    await expect(cancel).toBeFocused()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toContainText('影响 34 张已整理图片')
    await expect(dialog).toContainText('设备离线时，重连后才会清除本机预览')
    await expect(dialog).not.toContainText('其他电脑的目录')
    if (options.browser) await capture(page, '16-移除旧设备', true)
    const reads = receipt.devices
    await page.keyboard.press('Escape')
    await expect(remove).toBeFocused()
    expect(receipt.devices).toBe(reads)
    expect(receipt.deletions ?? 0).toBe(0)
    await page.keyboard.press('Enter')
    await expect(button(page, '确认移除设备')).toBeVisible()
    await page.keyboard.press('Tab')
    await expect(button(page, '确认移除设备')).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(dialog).toHaveCount(0)
    await expect(remove).toHaveCount(0)
    await expect(button(page, '移除设备 书房电脑')).toBeVisible()
    await expect(page.getByRole('heading', { name: '设备', exact: true })).toBeFocused()
    expect(receipt.deletions).toBe(1)
    if (options.browser) expect(await page.evaluate(() => !!globalThis.chrome?.webview)).toBe(false)
    else expect(await hostCalls(page)).toEqual(['hello'])
    expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
  })
}

test('@on 暂停取消与确认、恢复、本机移除，键盘全程核对焦点', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, {
    source: progress, readings: [[authorised], [authorised], [authorised], [current]]
  })
  await page.goto('/desktop/folders')
  await expect(linkTo(page, '返回我的空间')).toBeVisible()
  const pause = button(page, '暂停整理')
  await pause.press('Enter')
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('本机删除仍会同步给平台，不发送任何图片')
  await expect(button(page, '取消')).toBeFocused()
  await capture(page, '17-暂停确认')
  await page.keyboard.press('Escape')
  await expect(pause).toBeFocused()
  expect(await hostCalls(page)).toEqual(['hello'])
  await page.keyboard.press('Enter')
  await expect(button(page, '取消')).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(button(page, '确认暂停')).toBeFocused()
  await page.keyboard.press('Enter')
  const resume = button(page, '恢复整理')
  await expect(resume).toBeVisible()
  await expect(dialog).toHaveCount(0)
  await capture(page, '18-暂停中')
  await resume.press('Enter')
  await expect(pause).toBeVisible()
  const remove = button(page, removeLabel)
  await remove.press('Enter')
  await expect(button(page, '取消')).toBeFocused()
  await expect(dialog).toContainText('当前已整理 126 张。移除前张数可能增加')
  await expect(dialog).toContainText(root)
  await expect(dialog).toContainText('备份从创建时起按保留期过期。')
  await capture(page, '19-移除文件夹', true)
  await page.keyboard.press('Escape')
  await expect(remove).toBeFocused()
  expect(receipt.devices).toBe(1)
  expect(await hostCalls(page)).toEqual(['hello', 'pause', 'resume'])
  await page.keyboard.press('Enter')
  await expect(button(page, '确认移除文件夹')).toBeVisible()
  await page.keyboard.press('Tab')
  await expect(button(page, '确认移除文件夹')).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(button(page, '选择文件夹')).toBeVisible()
  await expect(page.getByText(root, { exact: true })).toHaveCount(0)
  expect(await hostCalls(page)).toEqual(['hello', 'pause', 'resume', 'removeSource'])
  expect(receipt.devices).toBe(4)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 数量未知、数量变更、断线后核实均不能触发第二次删除', async ({ page, baseURL }) => {
  const missing = { ...notebook, source: { ...notebook.source, readyCount: null } }
  const changed = { ...notebook, source: { ...notebook.source, readyCount: 35 } }
  const receipt = await setup(page, baseURL, { browser: true, deleteId: notebook.id, lost: true,
    readings: [[missing], [missing], [notebook], [changed], [changed], [changed], []] })
  await page.goto('/desktop/devices')
  await button(page, '移除设备 随身笔记本').click()
  await expect(page.getByText(/影响张数待核对/)).toBeVisible()
  const confirm = button(page, '确认移除设备')
  await expect(confirm).toHaveCount(0)
  await capture(page, '20-数量待核')
  await button(page, '重新核对').click()
  await expect(page.getByText(/影响 34 张已整理图片/)).toBeVisible()
  await confirm.click()
  await expect(page.getByText(/影响张数已变化/)).toBeVisible()
  await expect(confirm).toHaveCount(0)
  await capture(page, '21-数量变化')
  expect(receipt.deletions ?? 0).toBe(0)
  await button(page, '重新核对').click()
  await expect(page.getByText(/影响 35 张已整理图片/)).toBeVisible()
  await confirm.click()
  await expect(page.getByText('还没有绑定的设备')).toBeVisible()
  await capture(page, '22-无设备')
  expect(receipt.deletions).toBe(1)
  expect(receipt.devices).toBe(7)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 明确空设备也核对两次，移除本机仅发一次主动检查', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { devices: [current], deleteId: current.id })
  await page.goto('/desktop/devices')
  await button(page, '移除设备 书房电脑').click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('这台设备没有已授权的文件夹')
  await expect(dialog).not.toContainText('影响 0 张')
  await capture(page, '23-移除空设备')
  await button(page, '确认移除设备').click()
  await expect(dialog).toHaveCount(0)
  expect(receipt.devices).toBe(3)
  expect(receipt.deletions).toBe(1)
  expect(await hostCalls(page)).toEqual(['hello', 'recheck'])
  await page.evaluate(() => { globalThis.fixture.paired = false })
  await change(page, 'deviceRevoked')
  await expect.poll(() => hostCalls(page)).toEqual(['hello', 'recheck', 'hello'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 登录后接口尚未开放，显示关闭提示', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { browser: true, noDevices: true })
  await page.goto('/desktop/devices')
  await expect(page.getByText('设备功能暂未开放')).toBeVisible()
  await expect(page.getByText('还没有绑定的设备')).toHaveCount(0)
  await capture(page, '24-设备未开放')
  expect(receipt.devices).toBe(1)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 320 像素宽从页首自然 Tab 到重试，焦点完整避开底栏', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { source: { ...progress, failed: 2 }, failures: twoFailures })
  await page.setViewportSize({ width: 320, height: 700 })
  await page.goto('/desktop/folders')
  const retry = button(page, '重试 1 项')
  await expect(retry).toBeVisible()
  for (let i = 0; i < 40 && !(await retry.evaluate(el => el === globalThis.document.activeElement)); i++)
    await page.keyboard.press('Tab')
  await expect(retry).toBeFocused()
  await expect.poll(() => retry.evaluate(el => {
    const rect = el.getBoundingClientRect()
    return [rect.top + 1, rect.bottom - 1].every(y =>
      el.contains(globalThis.document.elementFromPoint(rect.x + rect.width / 2, y)))
  })).toBe(true)
  if (process.env.LP_DESKTOP_SHOTS)
    await page.screenshot({ path: join(process.env.LP_DESKTOP_SHOTS, '25-重试焦点-320x700.png') })
  await page.keyboard.press('Enter')
  await expect(page.getByText(/已将 1 项/)).toBeVisible()
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

async function focusVisible(locator) {
  await expect(locator).toBeFocused()
  await expect.poll(() => locator.evaluate(el => {
    const rect = el.getBoundingClientRect()
    return [rect.top + 1, rect.bottom - 1].every(y =>
      el.contains(globalThis.document.elementFromPoint(rect.x + rect.width / 2, y)))
  })).toBe(true)
}

for (const [scenario, count, message] of [
  ['R1-01-无来源', null],
  ['R1-02-有来源零张', 0],
  ['R1-03-终次读取失败', 34, '暂时无法核实授权或影响张数，请重新核对。'],
  ['R1-04-数量变化', 34, '授权或影响张数已变化，请重新核对后再确认。']
]) {
  test('@on ' + scenario + '，取消优先，需重新确认才写入', async ({ page, baseURL }) => {
    const item = { ...notebook, source: count === null ? null : { ...notebook.source, readyCount: count } }
    const failedRead = scenario === 'R1-03-终次读取失败'
    const updated = count === 34 && !failedRead ? { ...item, source: { ...item.source, readyCount: 35 } } : item
    const receipt = await setup(page, baseURL, {
      browser: true, deleteId: item.id, readings: [[item], [item], [updated]], failRead: failedRead ? 3 : undefined
    })
    await page.goto('/desktop/devices')
    const open = button(page, '移除设备 随身笔记本')
    const cancel = button(page, '取消')
    const confirm = button(page, '确认移除设备')
    const dialog = page.getByRole('dialog')
    await open.press('Enter')
    await expect(confirm).toBeEnabled()
    await focusVisible(cancel)
    await expect(dialog).toContainText('设备离线时，重连后才会清除本机预览')
    if (count === null) {
      await expect(dialog).toHaveAccessibleName('移除设备？')
      await expect(dialog).toContainText('将解除『随身笔记本』与当前账号的绑定')
      await expect(dialog).not.toContainText(/清除记录|收藏|备注|该来源|备份|影响 0 张/)
    } else {
      await expect(dialog).toHaveAccessibleName('移除设备并清除记录？')
      await expect(dialog).toContainText('影响 ' + count + ' 张已整理图片，未完成的整理任务也会停止')
      await expect(dialog).toContainText('该来源的收藏和备注也会清除')
    }
    if (message) {
      await page.keyboard.press('Tab')
      await focusVisible(confirm)
      await page.keyboard.press('Enter')
      await expect(dialog.getByRole('alert')).toHaveText(message)
      await expect(confirm).toHaveCount(0)
    }
    await focusVisible(cancel)
    await capture(page, scenario, true)
    await focusVisible(cancel)
    expect(receipt.deletions ?? 0).toBe(0)
    await page.keyboard.press('Tab')
    if (message) {
      await focusVisible(button(page, '重新核对'))
      await page.keyboard.press('Enter')
      await expect(dialog).toContainText('影响 ' + updated.source.readyCount + ' 张已整理图片')
      await expect(confirm).toBeEnabled()
      await focusVisible(cancel)
      expect(receipt.deletions ?? 0).toBe(0)
      await page.keyboard.press('Tab')
    }
    await focusVisible(confirm)
    if (process.env.LP_DESKTOP_SHOTS)
      await page.screenshot({ path: join(process.env.LP_DESKTOP_SHOTS, scenario + '-确认焦点-320x700.png') })
    await page.keyboard.press('Enter')
    await expect(dialog).toHaveCount(0)
    expect(receipt.deletions).toBe(1)
    expect(receipt.devices).toBe(message ? 5 : 3)
    expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
  })
}

test('@on R1-05-201 项从页首 Tab 到重试，观察零项回执后的焦点', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, longFailureList())
  await page.setViewportSize({ width: 320, height: 700 })
  await page.goto('/desktop/folders')
  const retry = button(page, '重试 1 项')
  await expect(retry).toBeVisible()
  for (let i = 0; i < 40 && !(await retry.evaluate(el => el === globalThis.document.activeElement)); i++)
    await page.keyboard.press('Tab')
  await expect(retry).toBeFocused()
  const before = await retry.evaluate(el => {
    const rect = el.getBoundingClientRect()
    const hit = y => el.contains(globalThis.document.elementFromPoint(rect.x + rect.width / 2, y))
    return { top: rect.top, bottom: rect.bottom, topVisible: hit(rect.top + 1), bottomVisible: hit(rect.bottom - 1) }
  })
  const shot = async name => {
    if (process.env.LP_DESKTOP_SHOTS)
      await page.screenshot({ path: join(process.env.LP_DESKTOP_SHOTS, 'R1-05-' + name + '-320x700.png') })
  }
  await shot('长清单重试')
  await page.keyboard.press('Enter')
  await expect(page.getByText('当前没有可重试项')).toBeVisible()
  await expect(retry).toHaveCount(0)
  await shot('零项回执')
  const after = await page.evaluate(() => globalThis.document.activeElement?.tagName)
  console.log('R1-05', JSON.stringify({ before, after }))
  expect(await hostCalls(page)).toEqual(['hello', 'listFailures', 'retryFailed', 'listFailures'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on F3 在设备页丢失一次 hello，锁住后拒收迟到回复，随后自行恢复', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { devices: deviceRows, source: progress, holdHello: [2, 3] })
  await page.goto('/desktop/devices')
  const local = linkTo(page, '本机文件夹')
  await expect(local).toBeVisible()
  await change(page, 'identityChanged')
  const locked = page.getByText('正在核对账号…')
  await expect(locked).toBeVisible({ timeout: 9000 })
  await expect(local).toHaveCount(0)
  await expect.poll(() => hostCalls(page)).toEqual(['hello', 'hello', 'hello'])
  await page.evaluate(() => globalThis.fixture.held.shift()())
  await expect(locked).toBeVisible()
  await expect(local).toHaveCount(0)
  expect(receipt.devices).toBe(1)
  await page.evaluate(() => globalThis.fixture.held.shift()())
  await expect(local).toBeVisible()
  expect(receipt.devices).toBe(2)
  expect(await hostCalls(page)).toEqual(['hello', 'hello', 'hello'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on F1 同一授权连续增长，核对范围后只写一次', async ({ page, baseURL }) => {
  const rows = [33, 34, 35].map(readyCount => [{ ...notebook,
    source: { ...notebook.source, readyCount, status: 'ACTIVE' } }])
  const receipt = await setup(page, baseURL, { browser: true, readings: rows, deleteId: notebook.id })
  await page.goto('/desktop/devices')
  await button(page, '移除设备 ' + notebook.name).press('Enter')
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('当前已整理 34 张。移除前张数可能增加，届时会清除该来源的全部整理记录。')
  await expect(dialog).toContainText('该来源的收藏和备注也会清除')
  await focusVisible(button(page, '取消'))
  await capture(page, 'F1-增长', true)
  expect(receipt.deletions ?? 0).toBe(0)
  await page.keyboard.press('Tab')
  await focusVisible(button(page, '确认移除设备'))
  await page.keyboard.press('Enter')
  await expect(dialog).toHaveCount(0)
  expect(receipt.devices).toBe(3)
  expect(receipt.deletions).toBe(1)
  expect(await page.evaluate(() => !!globalThis.chrome?.webview)).toBe(false)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

for (const local of [false, true]) {
  test('@on F2 设备已移除，更新列表并回焦标题 ' + (local ? '本机' : '异机'), async ({ page, baseURL }) => {
    const item = local ? authorised : notebook
    const readings = local ? [deviceRows, deviceRows, [notebook]] : [[item], [{ ...item, status: 'REVOKED' }]]
    const receipt = await setup(page, baseURL, { browser: !local, source: progress, readings, deleteId: item.id })
    await page.goto('/desktop/devices')
    const remove = button(page, '移除设备 ' + item.name)
    await remove.press('Enter')
    if (local) await button(page, '确认移除设备').press('Enter')
    await expect(page.getByText('设备『' + item.name + '』已移除。')).toBeVisible()
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await expect(remove).toHaveCount(0)
    if (!local) await expect(page.getByText('还没有绑定的设备')).toBeVisible()
    await expect(page.getByRole('heading', { name: '设备', exact: true })).toBeFocused()
    await capture(page, 'F2-已移除-' + (local ? '本机' : '异机'), true)
    expect(receipt.deletions ?? 0).toBe(0)
    if (local) expect(await hostCalls(page)).toEqual(['hello', 'recheck'])
    else expect(await page.evaluate(() => !!globalThis.chrome?.webview)).toBe(false)
    expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
  })
}

for (const mode of ['browser', 'late']) {
  test('@on 普通查询不因桌面就绪补取本机图 ' + mode, async ({ page, baseURL }) => {
    const receipt = await setup(page, baseURL, {
      browser: mode === 'browser', source: progress, holdHello: mode === 'late' ? [1] : []
    })
    let probes = 0
    await page.route('https://device.lipicturecloud.local/**', route => {
      probes++
      return route.abort()
    })
    const item = { kind: 'IMAGE', assetId: '52', deviceId: current.id, deviceName: machine, origin: 'DEVICE',
      sourceStatus: 'ACTIVE', fileName: '示例截图', reason: '示例窗口' }
    const reads = []
    await page.route('**/api/recall/searches**', route => {
      const create = route.request().method() === 'POST'
      reads.push(route.request().method())
      return route.fulfill({ json: { code: 0, data: create ? { searchId: 's1', view: 'one' } :
        { done: true, items: [item] } } })
    })
    await page.goto('/recall')
    const input = page.locator('#recall-query')
    await input.fill('示例窗口')
    await input.press('Enter')
    const message = page.getByText('回来源电脑查看', { exact: true })
    await expect(message).toBeVisible()
    if (mode === 'late') await page.evaluate(() => globalThis.fixture.held.shift()())
    if (mode !== 'browser') {
      await change(page, 'previewsInvalidated')
      await page.evaluate(() => new Promise(resolve => globalThis.requestAnimationFrame(() => globalThis.requestAnimationFrame(resolve))))
      expect(await hostCalls(page)).toEqual(['hello'])
    }
    await expect(message).toBeVisible()
    await expect(page.locator('.result img')).toHaveCount(0)
    expect(reads).toEqual(['POST', 'GET'])
    expect(probes).toBe(0)
    expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
  })
}

const queryField = page => page.locator('#recall-query')
const localScope = '这台电脑还有图片待整理。查找只覆盖已整理的内容，稍后可以再查。'
const found = (i, extra = {}) => ({
  kind: 'IMAGE', origin: 'DEVICE', deviceId: current.id, assetId: String(i), sourceStatus: 'ACTIVE',
  deviceName: machine, fileName: '例图' + i + '.png', width: 600, height: 400, reason: '本机线索', ...extra
})
async function tray(page) {
  await change(page, 'focusRecall')
  await expect(queryField(page)).toBeFocused()
}

test('@on 已绑定桌面一次查询两个来源，列表中段重试、主动移焦、原图与托盘', async ({ page, baseURL }) => {
  const items = Array.from({ length: 24 }, (_, i) => found(i + 1))
  items.push(found(25, { deviceId: '82', deviceName: '旧电脑' }),
    found(26, { origin: 'CLOUD', deviceId: null, fileName: '云图', reason: '云端线索' }))
  const receipt = await setup(page, baseURL, { source: progress, resultPage: { items, done: true, pendingInScope: 7 } })
  const reads = []
  const blocked = [Promise.withResolvers(), Promise.withResolvers()]
  await page.route('https://device.lipicturecloud.local/**', async route => {
    const path = new URL(route.request().url()).pathname
    reads.push(path)
    const n = reads.filter(p => p === path).length
    const headers = { 'access-control-allow-origin': baseURL, 'access-control-allow-private-network': 'true' }
    // Only the two retry clicks wait. Switching to "many" mounts a new list.
    if (path === '/thumb/14' && (n === 2 || n === 3)) await blocked[n - 2].promise
    if (path === '/thumb/14' && n < 3) return route.fulfill({ status: 404, headers })
    return route.fulfill({ headers, contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="600" height="400"><rect width="600" height="400" fill="#336699"/></svg>' })
  })
  await page.goto('/recall')
  await expect.poll(() => hostCalls(page)).toEqual(['hello'])
  await queryField(page).fill('线索')
  await queryField(page).press('Enter')
  await expect(page.getByText('绫页：云端线索')).toBeVisible()
  await expect(page.getByText('绫页：本机线索').first()).toBeVisible()
  const card = name => page.locator('.result').filter({ has: page.getByRole('heading', { name, exact: true }) })
  const here = card('例图1.png')
  await expect(here).toContainText('本机截图 · 书房电脑')
  await expect(here).toContainText('绫页：本机线索')
  await expect(here.getByRole('button', { name: '查看原图 例图1.png' })).toBeVisible()
  const other = card('例图25.png')
  await expect(other).toContainText('本机截图 · 旧电脑')
  await expect(other).toContainText('回到那台电脑的桌面端查看')
  await expect(other).toContainText('绫页：本机线索')
  await expect(other.locator('button,img')).toHaveCount(0)
  const cloud = card('云图')
  await expect(cloud).toContainText('云空间')
  await expect(cloud).toContainText('绫页：云端线索')
  await expect(cloud.getByRole('button', { name: /查看原图/ })).toHaveCount(0)
  await expect(page.getByText(/回到那台电脑/)).toBeVisible()
  await expect(page.getByText(/还有 7 张图在整理/)).toBeVisible()
  await expect(page.getByText(localScope)).toHaveCount(0)
  await expect(page.getByText(/当前只查了/)).toHaveCount(0)
  await expect(page.getByRole('link', { name: '查看本机进度' })).toHaveAttribute('href', '/desktop/folders')
  await expect(page.locator('.result img')).toHaveCount(23)
  await capture(page, '33-双来源', true)
  await page.setViewportSize({ width: 824, height: 742 })
  await cloud.scrollIntoViewIfNeeded()
  if (process.env.LP_DESKTOP_SHOTS) await page.screenshot({
    path: join(process.env.LP_DESKTOP_SHOTS, '36-异机与云图.png')
  })
  await page.setViewportSize({ width: 320, height: 700 })
  expect(reads).toHaveLength(24)
  expect(reads.some(p => p.includes('original') || p === '/thumb/25')).toBe(false)
  const retry = button(page, '重试预览 例图14.png')
  const full = n => button(page, '查看原图 例图' + n + '.png')
  await retry.scrollIntoViewIfNeeded()
  await full(13).focus()
  await page.keyboard.press('Tab')
  await expect(retry).toBeFocused()
  await page.keyboard.press('Enter')
  await expect.poll(() => reads.length).toBe(25)
  await page.keyboard.press('Tab')
  await expect(full(15)).toBeFocused()
  blocked[0].resolve()
  await expect(retry).toBeVisible()
  await expect(full(15)).toBeFocused()
  await page.keyboard.press('Shift+Tab')
  await expect(retry).toBeFocused()
  await page.keyboard.press('Enter')
  await expect.poll(() => reads.length).toBe(26)
  blocked[1].resolve()
  await expect(full(14)).toBeFocused()
  if (process.env.LP_DESKTOP_SHOTS) await page.screenshot({
    path: join(process.env.LP_DESKTOP_SHOTS, '34-列表中段重试.png')
  })
  const y = await page.evaluate(() => globalThis.scrollY)
  await page.keyboard.press('Enter')
  await expect(page.locator('dialog img')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(full(14)).toBeFocused()
  expect(await page.evaluate(() => globalThis.scrollY)).toBe(y)
  await page.keyboard.press('Enter')
  await expect(page.locator('dialog img')).toBeVisible()
  await change(page, 'focusRecall')
  await tray(page)
  await expect(page.locator('dialog[open]')).toHaveCount(0)
  await expect(queryField(page)).toHaveValue('线索')
  expect(reads.filter(path => path === '/thumb/14')).toHaveLength(3)
  await page.getByRole('tab', { name: '看同类' }).click()
  await expect(page.locator('.result')).toHaveCount(12)
  await button(page, '继续看').click()
  await expect(page.locator('.result')).toHaveCount(24)
  await expect(page.locator('.result img')).toHaveCount(24)
  expect(reads.filter(path => path === '/thumb/14')).toHaveLength(4)
  expect(await hostCalls(page)).toEqual(['hello', 'recallCreate', 'recallGet', 'recallGet'])
  await change(page, 'deviceRevoked')
  await expect(page.locator('.result')).toHaveCount(0)
  await expect(page.getByText(/授权有变化/)).toBeVisible()
  await expect(queryField(page)).toHaveValue('线索')
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 托盘从图库进找图，hello 未完成也能输入，不自动查找', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { holdHello: [1] })
  await page.goto('/gallery')
  await expect.poll(() => hostCalls(page)).toEqual(['hello'])
  await expect.poll(() => page.evaluate(() => globalThis.fixture.tray)).toEqual(['recallSubscribe', 'recallReady'])
  await tray(page)
  await page.keyboard.type('abc')
  await tray(page)
  await expect(queryField(page)).toHaveValue('abc')
  expect(await hostCalls(page)).toEqual(['hello'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

for (const error of ['NOT_READY', 'TIMEOUT', 'REQUEST_FAILED', 'SEARCH_FAILED']) {
  test('@on 宿主查询失败不重发不切网页 ' + error, async ({ page, baseURL }) => {
    const receipt = await setup(page, baseURL, { source: progress, queryError: error })
    await page.goto('/recall')
    await expect(page.getByRole('link', { name: '查看本机进度' })).toBeVisible()
    await queryField(page).fill('线索')
    await queryField(page).press('Enter')
    await expect(page.locator('#recall-results [role=alert]')).toBeVisible()
    if (error === 'SEARCH_FAILED') await expect(page.getByText('服务暂不可用')).toBeVisible()
    expect(await hostCalls(page)).toEqual(['hello', 'recallCreate'])
    expect(receipt.unexpectedRequests + receipt.errors).toBe(0)
  })
}

test('@on 本机 pending 独立提示，零命中与来源不可用分开', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { source: progress, resultPage: { items: [], done: true } })
  await page.goto('/recall')
  await expect(page.getByText(localScope)).toBeVisible()
  await expect(page.getByText(/当前只查了/)).toHaveCount(0)
  await tray(page)
  await expect(queryField(page)).toHaveValue('')
  await expect(page.getByText(localScope)).toBeVisible()
  expect(await hostCalls(page)).toEqual(['hello'])
  await capture(page, '37-托盘尚未查询', true)
  await queryField(page).fill('线索')
  await queryField(page).press('Enter')
  await expect(page.getByRole('heading', { name: '没有找到' })).toBeVisible()
  await expect(page.getByText(localScope)).toBeVisible()
  await capture(page, '35-待整理和空结果', true)
  await expect(page.getByText('来源暂不可用')).toHaveCount(0)
  await change(page, 'statusChanged', { ...progress, pending: 0 })
  await expect(page.getByText(localScope)).toHaveCount(0)
  await expect(page.getByRole('link', { name: '查看本机进度' })).toHaveCount(0)
  expect(await hostCalls(page)).toEqual(['hello', 'recallCreate', 'recallGet'])
  await expect(page.getByText(/当前只查了/)).toHaveCount(0)
  expect(receipt.unexpectedRequests + receipt.errors).toBe(0)
})

test('@on 未登录时托盘先登录再回找图，输入无需点击', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { guest: true })
  await page.goto('/gallery')
  await expect.poll(() => page.evaluate(() => globalThis.fixture.tray)).toContain('recallReady')
  await change(page, 'focusRecall')
  await expect(page).toHaveURL(/\/login\?redirect=(?:%2F|\/)recall/)
  await page.locator('.auth-form input[type=text]').fill('fixture')
  await page.locator('.auth-form input[type=password]').fill('test-only')
  await page.locator('.auth-form button[type=submit]').click()
  await expect(queryField(page)).toBeFocused()
  await page.keyboard.type('abc')
  await expect(queryField(page)).toHaveValue('abc')
  expect(await hostCalls(page)).toEqual(['hello'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 设备移除只取消，不确认、不抢回找图焦点', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { devices: deviceRows, deleteId: notebook.id })
  await page.goto('/desktop/devices')
  await button(page, '移除设备 随身笔记本').click()
  await expect(button(page, '取消')).toBeFocused()
  await tray(page)
  await page.keyboard.type('abc')
  await expect(queryField(page)).toHaveValue('abc')
  expect(receipt.deletions ?? 0).toBe(0)
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 选好目录不丢弃也不代确认，用户取消后响应一次', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL)
  await page.goto('/desktop/folders')
  await button(page, '选择文件夹').click()
  const cancel = button(page, '取消')
  await expect(cancel).toBeVisible()
  await change(page, 'focusRecall')
  await change(page, 'focusRecall')
  await expect(button(page, '确认并开启整理')).toBeVisible()
  await cancel.click()
  await expect(queryField(page)).toBeFocused()
  expect(await hostCalls(page)).toEqual(['hello', 'pickFolder'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 正在写暂停时等待回执再聚焦，不重发', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, { source: progress, holdPause: true })
  await page.goto('/desktop/folders')
  await button(page, '暂停整理').click()
  await button(page, '确认暂停').click()
  await expect(button(page, '取消')).toBeDisabled()
  await change(page, 'focusRecall')
  await change(page, 'focusRecall')
  await expect(button(page, '取消')).toBeDisabled()
  await page.evaluate(() => globalThis.fixture.finishPause())
  await expect(queryField(page)).toBeFocused()
  expect(await hostCalls(page)).toEqual(['hello', 'pause'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

test('@on 正式列表第三项重试移到第四项，切号后旧图迟到不可见', async ({ page, baseURL }) => {
  const items = Array.from({ length: 5 }, (_, i) => found(i + 1))
  const receipt = await setup(page, baseURL, { source: progress, resultPage: { items, done: true } })
  const pending = Promise.withResolvers()
  let third = 0
  await page.route('https://device.lipicturecloud.local/**', async route => {
    const headers = { 'access-control-allow-origin': baseURL, 'access-control-allow-private-network': 'true' }
    if (route.request().url().endsWith('/thumb/3')) {
      if (++third === 1) return route.fulfill({ status: 404, headers })
      await pending.promise
    }
    await route.fulfill({ headers, contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" width="60" height="40"/>' })
  })
  await page.goto('/recall')
  await expect(page.getByText(localScope)).toBeVisible()
  await queryField(page).fill('示例')
  await queryField(page).press('Enter')
  await expect(page.locator('.result img')).toHaveCount(4)
  await button(page, '重试预览 例图3.png').focus()
  await page.keyboard.press('Enter')
  await expect.poll(() => third).toBe(2)
  await page.keyboard.press('Tab')
  await expect(button(page, '查看原图 例图4.png')).toBeFocused()
  await change(page, 'sessionChanged')
  await expect(page.locator('.result')).toHaveCount(0)
  pending.resolve()
  await queryField(page).focus()
  await page.keyboard.type('abc')
  await expect(queryField(page)).toHaveValue('示例abc')
  await expect(page.locator('.result img')).toHaveCount(0)
  expect(await hostCalls(page)).toEqual(['hello', 'recallCreate', 'recallGet'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})

for (const leave of ['finish', 'sessionChanged', 'navigate']) {
  test('@on 恢复写入时托盘意图随会话与页面失效 ' + leave, async ({ page, baseURL }) => {
    const receipt = await setup(page, baseURL, {
      source: { ...progress, sourceStatus: 'PAUSED' }, holdPause: true
    })
    await page.goto('/desktop/folders')
    await button(page, '恢复整理').click()
    await expect(button(page, '恢复整理')).toBeDisabled()
    await change(page, 'focusRecall')
    await change(page, 'focusRecall')
    await expect(button(page, '恢复整理')).toBeDisabled()
    if (leave === 'sessionChanged') await change(page, 'sessionChanged')
    if (leave === 'navigate') {
      await page.locator('.dt-back').click()
      await expect(page).toHaveURL(/\/space\/my$/)
    }
    await page.evaluate(() => globalThis.fixture.finishPause())
    if (leave === 'finish') await expect(queryField(page)).toBeFocused()
    else {
      await page.evaluate(() => new Promise(done => globalThis.requestAnimationFrame(done)))
      await expect(queryField(page)).toHaveCount(0)
    }
    expect(await hostCalls(page)).toEqual(['hello', 'resume'])
    expect(receipt.unexpectedRequests + receipt.errors).toBe(0)
  })
}

test('@on 只有平台待处理时不附加本机提示或链接', async ({ page, baseURL }) => {
  const receipt = await setup(page, baseURL, {
    source: { ...progress, pending: 0 }, resultPage: { items: [], pendingInScope: 7, done: true }
  })
  await page.goto('/recall')
  await expect.poll(() => hostCalls(page)).toEqual(['hello'])
  await queryField(page).fill('线索')
  await queryField(page).press('Enter')
  await expect(page.getByText(/还有 7 张图在整理/)).toBeVisible()
  await expect(page.getByText(localScope)).toHaveCount(0)
  await expect(page.getByRole('link', { name: '查看本机进度' })).toHaveCount(0)
  expect(await hostCalls(page)).toEqual(['hello', 'recallCreate', 'recallGet'])
  expect(receipt.errors + receipt.unexpectedRequests).toBe(0)
})
