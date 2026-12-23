import { expect, test } from '@playwright/test'
import { readFile } from 'node:fs/promises'

const actor = { id: '9007199254740999', userName: '测试用户', userRole: 'user' }
const p = { id: '9223372036854775806', userId: actor.id, spaceName: '我的手记', spaceType: 0,
  spaceLevel: 0, maxCount: 100, totalCount: 0, maxSize: 104857600, totalSize: 0 }
const team = { ...p, id: '9223372036854775805', spaceName: '南风工作室', spaceType: 1, spaceLevel: 1, maxSize: 1048576000 }
const guest = { ...team, id: '9223372036854775804', userId: '71', spaceName: '城市观察小组' }
const grant = ['picture:view', 'picture:upload']
const owned = '/api/space/list/page/vo', joined = '/api/spaceUser/list/my', summary = '/api/workspace/summary'
const space = '/api/space/get/vo', permissions = '/api/spaceUser/permissions', searches = '/api/recall/searches'
const imageUpload = '/api/picture/upload', pdfUpload = '/api/document/upload'
const imageList = '/api/picture/list/page/vo/cache', pdfList = '/api/document/list/page'
const home = page => page.locator('.my-space-page')
const button = (page, name) => page.getByRole('button', { name, exact: true })
const state = (page, value) => expect(home(page)).toHaveAttribute('data-state', value)
const snapshot = (page, info, name) => page.screenshot({ path: info.outputPath(name + '.png'), animations: 'disabled' })
async function tabPath(page, report, width, from) {
  const controls = home(page).locator(from + ', .space-tabs button, .space-actions a, .space-card:first-child a')
  const route = await controls.all()
  const order = await controls.evaluateAll(items => items.map(el => el.getAttribute('aria-label') || el.textContent.trim()))
  expect(order).toEqual(expect.arrayContaining(['全部', '私有', '我创建的', '我加入的', '进入我的手记', '我的手记的图片', '我的手记的文档']))
  await route[0].focus()
  for (const [key, steps] of [['Tab', route.slice(1)], ['Shift+Tab', route.slice(0, -1).reverse()]]) {
    for (const target of steps) {
      await page.keyboard.press(key)
      await expect(target).toBeFocused()
      await expect(target).toBeInViewport()
    }
  }
  report.tabPaths ??= []
  report.tabPaths.push({ width, order, verifiedBothWays: true })
}
const calls = (report, path) => report.requests.filter(r => r.path === path)
const reads = r => [owned, joined, summary].map(path => calls(r, path).length)
const writes = r => r.requests.filter(req => req.path === searches || req.path.includes('/upload') || req.path.includes('/retry'))
const sample = () => readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url))
const member = (s, role) => ({ space: s, spaceId: s.id, spaceRole: role, userId: actor.id })
const pageOf = records => ({ current: 1, size: 20, total: records.length, records })
const normal = () => ({
  own: [{ ...p, totalCount: 28, totalSize: 15728640 }, { ...team, totalCount: 16, totalSize: 25165824 }],
  members: [member({ ...guest, totalCount: 9, totalSize: 6291456 }, 'viewer')]
})

function scope(data) {
  const row = (s, group, canUpload) => ({
    spaceId: s.id, group, canUpload, originals: s.totalCount, ready: s.totalCount, preparing: 0,
    failed: 0, unclassified: 0, ...data.stats[s.id]
  })
  return { complete: true, recallEnabled: data.enabled, spaces: [
    ...data.own.map(s => row(s, 'owned', true)),
    ...data.members.filter(m => m.space?.userId !== actor.id).map(m => row(m.space, 'joined', m.spaceRole !== 'viewer'))
  ] }
}

async function selectFile(page, pdf, bytes) {
  const opener = button(page, pdf ? '上传 PDF' : '上传图片')
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'), opener.click()])
  await chooser.setFiles({ name: pdf ? 'sample.pdf' : 'sample.jpg', mimeType: pdf ? 'application/pdf' : 'image/jpeg', buffer: bytes })
}

async function multipart(req) {
  const response = new globalThis.Response(req.postDataBuffer(), { headers: { 'content-type': req.headers()['content-type'] } })
  const form = await response.formData()
  return { spaceId: form.get('spaceId'), fields: [...form.keys()].sort(), type: form.get('file')?.type, bytes: form.get('file')?.size }
}

export function mySpaceTests(monitor, fourPages, signIn) {
  async function start(page, baseURL, options = {}) {
    const data = { own: [], members: [], stats: {}, enabled: true, grants: grant, uploads: [], ...options }
    const report = await monitor(page, baseURL, async (route, key, url, log) => {
      const req = route.request()
      const ok = async value => { await route.fulfill({ json: { code: 0, data: value } }); return true }
      const fail = async (message, code = 50000) => { await route.fulfill({ json: { code, message } }); return true }
      if (await data.intercept?.({ route, req, url, key, ok, fail, data, log })) return true
      switch (key) {
        case 'GET /api/user/current':
        case 'POST /api/user/login': return ok(actor)
        case 'POST /api/user/logout': return ok(true)
        case 'POST ' + owned: return ok(pageOf(data.own))
        case 'POST ' + joined: return ok(data.members)
        case 'GET ' + summary: return ok(scope(data))
        case 'GET /api/space/list/level': return ok([])
        case 'POST /api/space/add': data.own = [p]; return ok(p.id)
        case 'GET ' + space: return ok([...data.own, ...data.members.map(m => m.space)].find(s => s.id === url.searchParams.get('id')))
        case 'POST ' + permissions: return ok(data.grants)
        case 'GET /api/picture/tag_category': return ok({ tagList: [], categoryList: [] })
        case 'POST ' + imageList:
        case 'POST ' + pdfList: return ok({ records: [], total: 0 })
        case 'POST ' + pdfUpload:
        case 'POST ' + imageUpload: {
          const body = await multipart(req)
          data.uploads.push(body)
          if (data.onUpload) return data.onUpload({ data, route, ok, fail, body })
          return ok({ id: '87', spaceId: body.spaceId })
        }
        case 'POST ' + searches: {
          const payload = req.postDataJSON()
          log.onlyQuery = Object.keys(payload).join() === 'query' && payload.query === data.expected
          return data.rejectQuery ? fail('检索暂不可用') : ok({ searchId: 'fixture', view: 'one' })
        }
        case 'GET ' + searches + '/fixture': return ok({ done: true, items: [] })
        default: return false
      }
    })
    report.uploads = data.uploads
    return { report, data }
  }

  test('D01/D05 慢汇总、局部失败、重读次数和私有草稿，撤权不恢复', async ({ page, baseURL }, info) => {
    const pending = Promise.withResolvers()
    const { report, data } = await start(page, baseURL, {
      ...normal(), intercept: async ({ key, ok }) => {
        if (key === 'GET ' + summary) return ok(await pending.promise)
      }
    })
    await page.goto('/space/my')
    await expect(home(page).locator('.space-card')).toHaveCount(3)
    await state(page, 'loading')
    await expect(home(page).locator('.first-upload, form')).toHaveCount(0)
    expect(reads(report)).toEqual([1, 1, 1])
    expect(JSON.parse(calls(report, owned)[0].body)).toEqual({ current: 1, pageSize: 20, userId: actor.id })
    expect(calls(report, summary)[0]).toMatchObject({ method: 'GET', search: '' })
    expect(calls(report, joined)[0].method).toBe('POST')
    pending.resolve(scope(data))
    await state(page, 'ready')
    const draft = page.locator('.chat-input')
    await draft.fill('未发送的本地草稿')
    data.intercept = ({ key, fail }) => key === 'POST ' + joined && fail('受邀列表暂不可读')
    await button(page, '重新加载加入的团队').click()
    await expect(page.getByRole('alert')).toHaveText('受邀列表暂不可读')
    await state(page, 'unknown')
    await expect(page.locator('.space-card')).toHaveCount(3)
    await expect(draft).toHaveValue('未发送的本地草稿')
    await snapshot(page, info, 'partial-read')
    expect(reads(report)).toEqual([1, 2, 2])
    data.intercept = ({ key, fail }) => key === 'GET ' + summary && fail('汇总读取失败')
    await button(page, '重新加载加入的团队').click()
    await expect(page.getByRole('alert')).toHaveText('汇总读取失败')
    expect(reads(report)).toEqual([1, 3, 3])
    data.intercept = null
    await button(page, '重新核对汇总').click()
    await state(page, 'ready')
    expect(reads(report)).toEqual([1, 3, 4])
    await expect(draft).toHaveValue('未发送的本地草稿')
    data.intercept = ({ key, fail }) => key === 'POST ' + owned && fail('失权', 40300)
    await button(page, '重新加载已创建空间').click()
    await expect(draft).toHaveCount(0)
    await expect(page.locator('.space-card')).toHaveCount(1)
    await expect(page.locator('.space-card')).toContainText(guest.spaceName)
    expect(reads(report)).toEqual([2, 3, 5])
    expect(writes(report)).toEqual([])
    expect(report.requests.some(r => [space, permissions, imageList, pdfList].includes(r.path))).toBe(false)
  })

  test('D02/D03 初次创建返回，ID 精确，选择优先于新建提示，重登不沿用', async ({ page, baseURL }, info) => {
    const { report, data } = await start(page, baseURL)
    await page.goto('/space/my?spaceId=' + team.id)
    await state(page, 'no-spaces')
    await expect(home(page).locator('code')).toHaveText(actor.id)
    await expect(home(page).locator('.first-upload, .ai-section')).toHaveCount(0)
    for (const [w, h] of [[1440, 900], [824, 742], [320, 700]]) {
      await page.setViewportSize({ width: w, height: h })
      await snapshot(page, info, 'fresh-' + w)
    }
    await home(page).locator('a[href="/space/create"]').click()
    await page.locator('.create-page input').fill(p.spaceName)
    await button(page, '创建空间').click()
    await expect(page).toHaveURL(baseURL + '/space/' + p.id)
    await expect(page.locator('.space-detail-page')).toContainText('上传第一份素材')
    data.members = [member(guest, 'editor')]
    await page.getByRole('link', { name: '返回我的空间' }).click()
    await state(page, 'first-upload')
    const target = home(page).locator('select')
    await expect(target).toHaveValue(p.id)
    await expect(home(page)).toContainText('空间所有者和平台管理员可见')
    for (const [width, height] of [[1440, 900], [824, 742], [320, 700]]) {
      await page.setViewportSize({ width, height })
      await target.evaluate(el => el.ownerDocument.defaultView.scrollTo(0, 0))
      await expect(page.locator('#recipient')).toContainText(p.spaceName)
      await expect(button(page, '上传图片')).toBeInViewport()
      await expect(button(page, '上传 PDF')).toBeInViewport()
      await snapshot(page, info, 'blank-' + width)
      if (width >= 824) await tabPath(page, report, width, '.first-upload select, .file-actions button')
    }
    await expect(button(page, '上传图片')).toHaveAccessibleDescription(/JPEG.*PNG.*WebP.*2 MiB.*PDF.*20 MiB.*100 页/)
    await target.selectOption(guest.id)
    await expect(home(page)).toContainText('有查看权限的成员和平台管理员可见')
    await button(page, '私有').click()
    await expect(target).toHaveValue(guest.id)
    await button(page, '打开账户菜单').click()
    await button(page, '退出登录').click()
    await expect(page).toHaveURL(baseURL + '/login')
    await signIn(page)
    await state(page, 'choose-target')
    await expect(target).toHaveValue('')
    await expect(button(page, '上传图片')).toHaveCount(0)
    expect(calls(report, '/api/space/add')).toHaveLength(1)
    expect(writes(report)).toEqual([])
  })

  test('D03/D04 只读→可写→成员冲突→失权，原目标不能改投', async ({ page, baseURL }, info) => {
    const { data, report } = await start(page, baseURL, { members: [member(guest, 'viewer')] })
    await page.goto('/space/my')
    await state(page, 'read-only')
    await expect(page.locator('.workspace-guide a')).toHaveAttribute('href', '/space/' + guest.id)
    await expect(page.locator('.first-upload, .examples')).toHaveCount(0)
    await snapshot(page, info, 'read-only')
    data.members = [member(guest, 'editor')]
    await button(page, '重新加载加入的团队').click()
    await state(page, 'first-upload')
    await expect(home(page).locator('#recipient')).toContainText(guest.spaceName)
    await expect(home(page).locator('select')).toHaveCount(0)
    data.own = [p]
    await button(page, '重新加载已创建空间').click()
    await state(page, 'choose-target')
    await home(page).locator('select').selectOption(guest.id)
    await state(page, 'first-upload')
    data.members = [member(guest, 'viewer')]
    data.stats = { [guest.id]: { canUpload: true } }
    await button(page, '重新加载加入的团队').click()
    await state(page, 'unknown')
    await expect(page.locator('.first-upload')).toHaveCount(0)
    data.stats = {}
    await button(page, '重新加载加入的团队').click()
    await state(page, 'reselect')
    await expect(page.getByRole('alert')).toContainText('重新选择')
    await expect(home(page).locator('select')).toHaveValue('')
    expect(calls(report, permissions)).toHaveLength(0)
    expect(writes(report)).toEqual([])
  })

  test('D06/D07 原件和额度分开，整理状态逐项核对，不自动检索或重试', async ({ page, baseURL }, info) => {
    const { report, data } = await start(page, baseURL, {
      own: [{ ...p, totalSize: 22, totalCount: 2 }], stats: { [p.id]: { originals: 1, ready: 1 } }
    })
    await page.goto('/space/my')
    await state(page, 'ready')
    const card = page.locator('.space-card')
    await expect(card).toContainText('1 项素材')
    await expect(card).toContainText('22 B')
    await expect(card).toContainText('核对')
    await expect(card).not.toContainText('2 项素材')
    await snapshot(page, info, 'usage-mismatch')
    for (const [status, counts] of [
      ['unknown', { originals: 0, ready: 0 }], ['preparing', { preparing: 2 }], ['failed', { failed: 2 }],
      ['mixed', { failed: 1, preparing: 1 }], ['unclassified', { unclassified: 2 }],
      ['classification-unknown', { ready: null }], ['disabled', { ready: 2 }], ['ready', { ready: 1, failed: 1 }]
    ]) {
      data.stats[p.id] = { ready: 0, ...counts }
      data.enabled = status !== 'disabled'
      await button(page, '重新加载已创建空间').click()
      await state(page, status)
      await expect(page.locator('.first-upload')).toHaveCount(0)
      if (status === 'ready') await expect(home(page)).toContainText('仅能查到已整理的部分')
      else await expect(page.locator('.examples, .finder')).toHaveCount(0)
      if (!['ready', 'unknown'].includes(status)) await expect(page.locator('.destinations a')).toHaveAttribute('href', '/space/' + p.id)
      await snapshot(page, info, status)
    }
    expect(reads(report)).toEqual([9, 1, 9])
    expect(writes(report)).toEqual([])
  })

  test('D08 四个筛选不改变找回、助手和范围，长 ID 两个分区互不混淆', async ({ page, baseURL }) => {
    const input = normal()
    input.members.push(member(input.own[1], 'admin'))
    const { report, data } = await start(page, baseURL, input)
    await page.goto('/space/my')
    await state(page, 'ready')
    const query = page.getByLabel('找回线索', { exact: true })
    await query.fill('合成内容')
    await page.locator('.chat-input').fill('保留草稿')
    for (const [name, expected] of [['私有', [p]], ['我创建的', [team]], ['我加入的', [guest]], ['全部', [p, team, guest]]]) {
      await button(page, name).focus()
      await page.keyboard.press('Enter')
      await expect(button(page, name)).toHaveAttribute('aria-pressed', 'true')
      await expect(page.locator('.space-name')).toHaveText(expected.map(s => s.spaceName))
      await expect(query).toHaveValue('合成内容')
      await expect(page.locator('.chat-input')).toHaveValue('保留草稿')
      await expect(home(page).locator('.scope')).toHaveText('有权访问且已整理的云素材')
    }
    for (const row of [p, team, guest]) {
      const card = home(page).locator('[data-space="' + row.id + '"]')
      const path = '/space/' + row.id
      expect(await card.locator('a').evaluateAll(items => items.map(item => item.getAttribute('href'))))
        .toEqual([path, path + '?tab=pictures', path + '?tab=documents'])
      await expect(card.locator('button, a a')).toHaveCount(0)
    }
    expect(reads(report)).toEqual([1, 1, 1])
    data.members = []
    await button(page, '重新加载加入的团队').click()
    await state(page, 'ready')
    await button(page, '我加入的').click()
    await expect(page.locator('.space-card')).toHaveCount(0)
    await button(page, '查看全部').click()
    await expect(page.locator('.space-card')).toHaveCount(2)
    expect(reads(report)).toEqual([1, 2, 2])
    expect(writes(report)).toEqual([])
    await page.locator('[data-space="' + team.id + '"] .quick-actions a').last().click()
    await expect(page).toHaveURL(baseURL + '/space/' + team.id + '?tab=documents')
    await expect(page.locator('.space-documents')).toBeVisible()
    await expect.poll(() => calls(report, pdfList).length).toBe(1)
    expect(JSON.parse(calls(report, pdfList)[0].body).spaceId).toBe(team.id)
    expect(calls(report, imageList)).toHaveLength(0)
  })

  test('D03/D09 320 两个同名受邀团队按长编号互切，确认与写入一致', async ({ page, baseURL }, info) => {
    const other = { ...guest, id: '9223372036854775803', userId: '72' }
    const { report } = await start(page, baseURL, { members: [member(guest, 'editor'), member(other, 'editor')] })
    await page.setViewportSize({ width: 320, height: 700 })
    await page.goto('/space/my')
    await state(page, 'choose-target')
    const select = page.locator('.destination select')
    const labels = await select.locator('option:not(:disabled)').allTextContents()
    expect(labels.map(s => s.trim().split(' · ')[0])).toEqual(['ID ' + guest.id, 'ID ' + other.id])
    for (const id of [guest.id, other.id]) {
      await select.selectOption(id)
      await expect(select).toHaveValue(id)
      await expect(page.locator('#space-id')).toContainText('我加入的团队')
      await expect(page.locator('#space-id')).toContainText(id)
      await expect(button(page, '上传 PDF')).toHaveAccessibleDescription(new RegExp(guest.spaceName + '.*' + id))
      await expect(page.locator('#space-id')).toBeInViewport()
      await snapshot(page, info, 'same-name-' + id.slice(-4))
    }
    await selectFile(page, true, fourPages())
    const panel = page.locator('.upload-panel')
    await expect(button(page, '取消上传')).toBeFocused()
    await expect(panel).toHaveAccessibleDescription(new RegExp('我加入的团队.*' + other.id))
    await expect(panel).toContainText(guest.spaceName)
    await expect(page.locator('#space-id')).toBeInViewport()
    await expect(button(page, '上传到空间')).toBeInViewport()
    await expect(page.locator('#space-id')).not.toContainText(guest.id)
    expect(writes(report)).toHaveLength(0)
    await snapshot(page, info, 'same-name-confirm')
    await page.keyboard.press('Tab')
    await expect(button(page, '上传到空间')).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page.locator('.upload-receipt')).toContainText(other.id)
    expect(report.uploads.map(u => u.spaceId)).toEqual([other.id])
    expect(calls(report, permissions).map(r => r.search)).toEqual(Array(2).fill('?spaceId=' + other.id))
    expect(writes(report).map(r => r.path)).toEqual([pdfUpload])
    expect(await page.evaluate(() => globalThis.document.documentElement.scrollWidth - globalThis.innerWidth)).toBe(0)
  })

  for (const width of [320, 824]) {
    test('D09 改名后可重选，最终只读时定位说明 ' + width, async ({ page, baseURL }, info) => {
      const { report, data } = await start(page, baseURL, { members: [member(guest, 'editor')] })
      const renamed = { ...guest, spaceName: '新团队名' }
      await page.setViewportSize({ width, height: width === 320 ? 700 : 742 })
      await page.goto('/space/my')
      await state(page, 'first-upload')
      const confirm = async () => {
        const submit = button(page, '上传到空间')
        if (width === 824) await submit.click()
        else {
          await page.keyboard.press('Tab')
          await expect(submit).toBeFocused()
          await page.keyboard.press('Enter')
        }
      }
      await selectFile(page, true, fourPages())
      await expect(button(page, '取消上传')).toBeFocused()
      data.members = [member(renamed, 'editor')]
      await confirm()
      await state(page, 'reselect')
      const target = page.locator('.destination select')
      await expect(target).toBeFocused()
      await expect(target).toHaveAccessibleDescription(/重新选择/)
      await expect(target).toBeInViewport()
      await expect(page.getByRole('alert')).toBeInViewport()
      await expect(page.locator('.upload-panel')).toHaveCount(0)
      await snapshot(page, info, 'reselect-' + width)
      if (width === 320) await page.keyboard.press('ArrowDown')
      else await target.selectOption(guest.id)
      await expect(button(page, '上传图片')).toBeFocused()
      await expect(page.locator('#recipient')).toContainText(renamed.spaceName)
      await selectFile(page, true, fourPages())
      await expect(button(page, '取消上传')).toBeFocused()
      data.members = [member(renamed, 'viewer')]
      data.grants = ['picture:view']
      await confirm()
      await state(page, 'read-only')
      const reason = page.getByRole('heading', { name: '当前只能查看' })
      await expect(reason).toBeFocused()
      await expect(reason).toBeInViewport()
      await expect(page.locator('.first-upload, .upload-panel')).toHaveCount(0)
      await snapshot(page, info, 'lost-write-' + width)
      expect(reads(report)).toEqual([3, 3, 3])
      expect(writes(report)).toEqual([])
    })
  }

  test('D09 选择失效、权限等待时取消、改名后重选、两端焦点与不误发', async ({ page, baseURL }, info) => {
    const gate = Promise.withResolvers()
    const { report, data } = await start(page, baseURL, { own: [p, team] })
    await page.setViewportSize({ width: 320, height: 700 })
    await page.goto('/space/my')
    await state(page, 'choose-target')
    const target = page.locator('.destination select')
    await target.selectOption(team.id)
    await expect(button(page, '上传 PDF')).toBeVisible()
    await Promise.all([page.waitForEvent('filechooser'), button(page, '上传 PDF').click()])
    const old = await page.locator('input[data-kind=pdf]').elementHandle()
    await target.selectOption(p.id)
    await old.evaluate(input => {
      const transfer = new globalThis.DataTransfer()
      transfer.items.add(new globalThis.File(['sample'], 'old.pdf', { type: 'application/pdf' }))
      input.files = transfer.files
      input.dispatchEvent(new globalThis.Event('change'))
    })
    expect(calls(report, space)).toHaveLength(0)
    await old.dispose()
    data.intercept = async ({ key, ok }) => {
      if (key === 'POST ' + permissions) return ok(await gate.promise)
    }
    await selectFile(page, true, fourPages())
    await expect.poll(() => calls(report, permissions).length).toBe(1)
    await button(page, '取消选择').click()
    await expect(button(page, '上传 PDF')).toBeFocused()
    gate.resolve(grant)
    data.intercept = null
    const file = await sample()
    await selectFile(page, false, file)
    await expect(button(page, '取消上传')).toBeFocused()
    await expect(page.locator('.upload-panel')).not.toContainText('URL 上传')
    await page.keyboard.press('Escape')
    await expect(button(page, '上传图片')).toBeFocused()
    await expect(page.locator('.upload-panel')).toHaveCount(0)
    await selectFile(page, true, fourPages())
    await expect(button(page, '取消上传')).toBeFocused()
    data.own = [{ ...p, spaceName: '刚刚改名' }, team]
    await button(page, '上传到空间').click()
    await state(page, 'reselect')
    await expect(page.getByRole('alert')).toContainText('重新选择')
    await expect(page.locator('.upload-panel')).toHaveCount(0)
    await expect(target).toBeFocused()
    await expect(page.getByRole('alert')).toBeInViewport()
    await snapshot(page, info, 'renamed-320')
    await target.selectOption(team.id)
    data.grants = ['picture:view']
    await selectFile(page, false, file)
    await state(page, 'reselect')
    expect(writes(report)).toEqual([])
    expect(reads(report)).toEqual([3, 3, 3])
  })

  for (const kind of ['picture', 'pdf']) {
    const pdf = kind === 'pdf'
    const upload = pdf ? pdfUpload : imageUpload
    const tab = pdf ? 'documents' : 'pictures'
    const target = pdf ? guest : p
    for (const outcome of ['saved', 'unknown', 'refused', 'revoked']) {
      test('D10/D11 ' + kind + ' ' + outcome + ' 一次写入，核对原空间和类别', async ({ page, baseURL }, info) => {
        const held = Promise.withResolvers()
        const { report } = await start(page, baseURL, {
          own: [p, team], members: [member(guest, 'editor')],
          async onUpload({ data, route, ok, fail }) {
            await held.promise
            if (outcome === 'unknown') { await route.abort('connectionreset'); return true }
            if (outcome === 'refused') return fail('空间大小不足', 50001)
            if (outcome === 'revoked') {
              if (pdf) data.members = []
              else data.own = [team]
            } else {
              const saved = { ...target, totalCount: 1, totalSize: 1024, spaceName: '写入期间已改名' }
              if (pdf) data.members = [member(saved, 'editor')]
              else data.own = [saved, team]
              data.stats[target.id] = { ready: 0, preparing: 1 }
            }
            return ok({ id: '732', spaceId: target.id })
          }
        })
        await page.setViewportSize({ width: pdf ? 320 : 824, height: pdf ? 700 : 742 })
        await page.goto('/space/my')
        await state(page, 'choose-target')
        const select = page.locator('.destination select')
        await select.selectOption(target.id)
        const file = pdf ? fourPages() : await sample()
        if (outcome === 'saved') await snapshot(page, info, kind + '-target')
        await selectFile(page, pdf, file)
        await expect(button(page, '上传到空间')).toBeEnabled()
        expect(writes(report)).toEqual([])
        if (outcome === 'saved') {
          await expect(page.locator('.upload-panel')).toContainText(target.spaceName)
          await expect(page.locator('.upload-panel')).toContainText('平台管理员可见')
          await expect(button(page, '取消上传')).toBeFocused()
          await expect(page.locator('#file-target')).toBeInViewport({ ratio: 1 })
          await expect(page.locator('.filename')).toBeInViewport()
          await expect(button(page, '上传到空间')).toBeInViewport()
          await snapshot(page, info, kind + '-confirm')
        }
        await button(page, '上传到空间').focus()
        await page.keyboard.press('Enter')
        await page.keyboard.press('Enter')
        await expect.poll(() => report.uploads.length).toBe(1)
        await expect(select).toBeDisabled()
        await expect(button(page, '重新加载已创建空间')).toBeDisabled()
        await expect(button(page, '上传 PDF')).toBeDisabled()
        await button(page, '我创建的').click()
        await expect(page.locator('.space-name')).toHaveText(team.spaceName)
        expect(calls(report, space).map(r => r.search)).toEqual(Array(2).fill('?id=' + target.id))
        expect(calls(report, permissions).map(r => r.search)).toEqual(Array(2).fill('?spaceId=' + target.id))
        expect(report.uploads).toEqual([{ spaceId: target.id, fields: ['file', 'spaceId'],
          type: pdf ? 'application/pdf' : 'image/jpeg', bytes: file.length }])
        held.resolve()
        const receipt = page.locator('.upload-receipt')
        if (outcome === 'refused') {
          await expect(page.getByRole('alert')).toContainText('空间大小不足')
          await expect(select).toHaveValue(target.id)
          await expect(button(page, '上传到空间')).toBeEnabled()
          await expect(receipt).toHaveCount(0)
          expect(reads(report)).toEqual([1, 1, 1])
          await button(page, '取消上传').click()
        } else {
          await expect(receipt).toBeVisible()
          await expect.poll(() => reads(report)).toEqual([2, 2, 2])
          if (outcome === 'revoked') {
            await expect(receipt).toContainText('访问权限已变化')
            await expect(receipt).toContainText('文件已存入')
            await expect(receipt).not.toContainText(/尚未确认|图片|文档|PDF|sample\./)
            await expect(home(page)).not.toContainText(/上传第一份素材|重新选择上传空间/)
            await expect(button(page, '开始另一笔上传')).toBeVisible()
            await expect(page.locator('.first-upload')).toHaveCount(0)
            await snapshot(page, info, kind + '-saved-revoked')
            await expect(receipt.locator('a')).toHaveCount(0)
            await expect(receipt).not.toContainText(target.spaceName)
            await expect(receipt).not.toContainText(target.id)
          } else {
            if (outcome === 'saved') {
              await state(page, 'preparing')
              await expect(receipt).toContainText('已存入「写入期间已改名」')
              await expect(receipt).toContainText('正在整理')
            } else {
              await state(page, 'verify-upload')
              await expect(page.getByRole('heading', { name: '请先核对上传结果' })).toBeVisible()
              await expect(receipt).toContainText('上传结果尚未确认')
              await expect(receipt).toContainText(target.spaceName)
            }
            await expect(page.locator('.first-upload')).toHaveCount(0)
            const check = receipt.getByRole('link', { name: pdf ? '核对文档' : '核对图片' })
            const path = '/space/' + target.id + '?tab=' + tab
            await expect(check).toHaveAttribute('href', path)
            await snapshot(page, info, kind + '-' + outcome)
            await check.click()
            await expect(page).toHaveURL(baseURL + path)
            await expect.poll(() => calls(report, pdf ? pdfList : imageList).length).toBe(1)
            expect(calls(report, permissions).map(r => r.search)).toEqual(Array(3).fill('?spaceId=' + target.id))
            expect(calls(report, pdf ? imageList : pdfList)).toHaveLength(0)
            expect(JSON.parse(calls(report, pdf ? pdfList : imageList)[0].body).spaceId).toBe(target.id)
          }
        }
        expect(writes(report).map(r => r.path)).toEqual([upload])
      })
    }
  }

  for (const width of [824, 320]) {
    const pdf = width === 320
    test('R1 D09 草稿反向 Tab 换选、真实限制与取消回焦 ' + width, async ({ page, baseURL }, info) => {
      const other = { ...guest, id: '9223372036854775803', userId: '72' }
      const { report } = await start(page, baseURL, { members: [member(guest, 'editor'), member(other, 'editor')] })
      await page.setViewportSize({ width, height: pdf ? 700 : 742 })
      await page.goto('/space/my')
      await state(page, 'choose-target')
      await page.locator('.destination select').selectOption(other.id)
      const name = isPDF => isPDF ? '上传 PDF' : '上传图片'
      const formats = isPDF => isPDF ? /PDF.*20\s*MiB.*100\s*页/ : /JPEG.*PNG.*WebP.*2\s*MiB/
      const inspect = async stage => {
        for (const isPDF of [true, false]) {
          const action = button(page, name(isPDF))
          await expect(action).toHaveAccessibleDescription(formats(isPDF))
          await expect(action).toHaveAccessibleDescription(new RegExp(guest.spaceName + '.*成员和平台管理员可见.*' + other.id))
          await expect(action).not.toHaveAccessibleDescription(new RegExp(guest.id))
        }
        expect(writes(report)).toEqual([])
        report.switches.push(stage)
      }
      report.switches = []
      await inspect('initial')
      const picture = await sample()
      await selectFile(page, pdf, pdf ? fourPages() : picture)
      await expect(button(page, '取消上传')).toBeFocused()
      await expect(page.locator('#file-limits')).toContainText(formats(pdf))
      await expect(page.locator('#file-limits')).not.toContainText(formats(!pdf))
      await page.keyboard.press('Shift+Tab')
      await expect(button(page, '上传 PDF')).toBeFocused()
      if (pdf) await page.keyboard.press('Shift+Tab')
      const alternate = button(page, name(!pdf))
      await expect(alternate).toBeFocused()
      await expect(alternate).toBeInViewport()
      await inspect(pdf ? 'pdf' : 'picture')
      await snapshot(page, info, 'switch-' + width)
      const [picker] = await Promise.all([page.waitForEvent('filechooser'), page.keyboard.press('Enter')])
      await picker.setFiles(pdf
        ? { name: 'new.jpg', mimeType: 'image/jpeg', buffer: picture }
        : { name: 'new.pdf', mimeType: 'application/pdf', buffer: fourPages() })
      await expect(page.locator('.filename')).toContainText(pdf ? 'new.jpg' : 'new.pdf')
      await expect(button(page, '取消上传')).toBeFocused()
      await expect(page.locator('#file-limits')).toContainText(formats(!pdf))
      await expect(page.locator('#file-limits')).not.toContainText(formats(pdf))
      await inspect(pdf ? 'picture' : 'pdf')
      await snapshot(page, info, 'changed-' + width)
      await page.keyboard.press('Escape')
      await expect(alternate).toBeFocused()
      await expect(page.locator('.upload-panel')).toHaveCount(0)
      await inspect('cancel')
      await snapshot(page, info, 'cancel-' + width)
      expect(calls(report, space).map(r => r.search)).toEqual(Array(2).fill('?id=' + other.id))
      expect(calls(report, permissions).map(r => r.search)).toEqual(Array(2).fill('?spaceId=' + other.id))
    })

    for (const next of ['another', 'login']) {
      test('R1 D11 断线后失去团队权限 ' + width + ' ' + next, async ({ page, baseURL }, info) => {
        const pending = Promise.withResolvers()
        const { report, data } = await start(page, baseURL, {
          own: [p], members: [member(guest, 'editor')],
          async onUpload({ route, ok, body }) {
            if (body.spaceId === p.id) return ok({ spaceId: p.id, id: '942' })
            await pending.promise
            await route.abort('connectionreset')
            return true
          }
        })
        await page.setViewportSize({ width, height: pdf ? 700 : 742 })
        await page.goto('/space/my')
        await state(page, 'choose-target')
        const destination = page.locator('.destination select')
        const note = page.locator('.upload-receipt')
        const another = button(page, '开始另一笔上传')
        await destination.selectOption(guest.id)
        const picture = await sample()
        await selectFile(page, pdf, pdf ? fourPages() : picture)
        await button(page, '上传到空间').click()
        await expect.poll(() => report.uploads.length).toBe(1)
        data.members = []
        pending.resolve()
        const anonymous = async () => {
          await expect(note).toContainText(/上传结果尚未确认.*访问权限已变化.*请勿重复上传/)
          await expect(note.locator('a')).toHaveCount(0)
          await expect(note).not.toContainText(/城市观察小组|922337|sample\.|图片|PDF|文档/)
          await expect(home(page)).not.toContainText(/上传第一份素材|重新选择上传空间/)
          await expect(page.locator('.first-upload')).toHaveCount(0)
          await expect(another).toBeVisible()
          expect(report.uploads.map(u => u.spaceId)).toEqual([guest.id])
          expect(writes(report).map(r => r.path)).toEqual([pdf ? pdfUpload : imageUpload])
        }
        await anonymous()
        await expect(note).toBeFocused()
        await expect(another).toBeInViewport()
        expect(reads(report)).toEqual([2, 2, 2])
        await snapshot(page, info, 'unknown-' + next + '-' + width)
        if (next === 'login') {
          const user = { ...actor, id: '9007199254740988' }
          data.intercept = async ({ key, ok }) => {
            if (key === 'POST /api/user/login') {
              data.own = []
              return ok(user)
            }
          }
          await button(page, '打开账户菜单').click()
          await button(page, '退出登录').click()
          await expect(page).toHaveURL(baseURL + '/login')
          await signIn(page)
          await state(page, 'no-spaces')
          await expect(page.locator('.invite')).toContainText(user.id)
          await expect(note).toHaveCount(0)
          await expect(another).toHaveCount(0)
          expect(writes(report).map(r => r.path)).toEqual([pdf ? pdfUpload : imageUpload])
          expect(reads(report)).toEqual([3, 3, 3])
        } else {
          if (pdf) {
            data.members = [member(guest, 'editor')]
            await button(page, '重新加载加入的团队').click()
            await expect(page.locator('.space-card')).toHaveCount(2)
            await anonymous()
          }
          const before = reads(report)
          await another.focus()
          await page.keyboard.press('Enter')
          await expect(destination).toBeFocused()
          await expect(destination).toHaveValue('')
          await expect(note).toHaveCount(0)
          await expect(page.locator('#target-change')).toHaveCount(0)
          await expect(button(page, '上传图片')).toHaveCount(0)
          expect(reads(report)).toEqual(before)
          await snapshot(page, info, 'start-' + width)
          await destination.selectOption(p.id)
          await expect(page.locator('#recipient')).toContainText(p.spaceName)
          await selectFile(page, !pdf, pdf ? picture : fourPages())
          await expect(button(page, '取消上传')).toBeFocused()
          expect(report.uploads.map(u => u.spaceId)).toEqual([guest.id])
          await button(page, '上传到空间').click()
          await expect(note).toContainText('已存入「我的手记」')
          await expect(note.locator('a')).toHaveAttribute('href', '/space/' + p.id + '?tab=' + (pdf ? 'pictures' : 'documents'))
          await expect(note).not.toContainText(/结果尚未确认|访问权限已变化/)
          expect(report.uploads.map(u => u.spaceId)).toEqual([guest.id, p.id])
          expect(writes(report).map(r => r.path)).toEqual(pdf ? [pdfUpload, imageUpload] : [imageUpload, pdfUpload])
          expect(reads(report)).toEqual(before.map(n => n + 1))
        }
        const ids = next === 'another' ? [guest.id, guest.id, p.id, p.id] : [guest.id, guest.id]
        expect(calls(report, permissions).map(r => r.search)).toEqual(ids.map(id => '?spaceId=' + id))
        expect(calls(report, space).map(r => r.search)).toEqual(ids.map(id => '?id=' + id))
        await snapshot(page, info, 'after-' + next + '-' + width)
      })
    }
  }

  test('D10/D13 上传写出后退出重登，旧结果不能控制当前面板', async ({ page, baseURL }) => {
    const pending = Promise.withResolvers()
    const { report } = await start(page, baseURL, { own: [p],
      async onUpload({ ok }) {
        await pending.promise
        return ok({ id: '87', spaceId: p.id })
      }
    })
    await page.goto('/space/my')
    await state(page, 'first-upload')
    await selectFile(page, true, fourPages())
    await button(page, '上传到空间').click()
    await expect.poll(() => calls(report, pdfUpload).length).toBe(1)
    await button(page, '打开账户菜单').click()
    await button(page, '退出登录').click()
    await expect(page).toHaveURL(baseURL + '/login')
    await signIn(page)
    await state(page, 'first-upload')
    await selectFile(page, false, await sample())
    await expect(button(page, '上传到空间')).toBeEnabled()
    await expect(button(page, '取消上传')).toBeFocused()
    const oldResponse = page.waitForResponse(baseURL + pdfUpload)
    pending.resolve()
    const response = await oldResponse
    expect(await response.finished()).toBeNull()
    await page.evaluate(() => new Promise(resolve => globalThis.requestAnimationFrame(() => resolve())))
    await expect(page.locator('.filename')).toContainText('sample.jpg')
    await expect(page.locator('.upload-receipt')).toHaveCount(0)
    await expect(button(page, '取消上传')).toBeFocused()
    await button(page, '取消上传').click()
    await expect(button(page, '上传图片')).toBeFocused()
    report.lateUpload = { previousStatus: response.status(), newDraftIntact: true, receipt: false, cancelRestored: true }
    expect(reads(report)).toEqual([2, 2, 2])
    expect(writes(report).map(r => r.path)).toEqual([pdfUpload])
  })

  for (const fail of [false, true]) {
    test('D12 明确提交一次、拒绝不补发、刷新后退不重放 ' + (fail ? '拒绝' : '正常'), async ({ page, baseURL }) => {
      const { report } = await start(page, baseURL, { ...normal(), expected: '仅本地测试条件', rejectQuery: fail })
      await page.goto('/space/my')
      await state(page, 'ready')
      const query = page.getByLabel('找回线索', { exact: true })
      const example = page.locator('.examples button').first()
      await example.click()
      await expect(query).toBeFocused()
      await expect(query).toHaveValue(await example.textContent())
      await query.fill('    ')
      await query.press('Enter')
      await expect(button(page, '找回')).toBeDisabled()
      await button(page, '我加入的').click()
      await query.fill('  仅本地测试条件  ')
      expect(writes(report)).toEqual([])
      await query.evaluate(el => {
        el.form.requestSubmit()
        el.form.requestSubmit()
      })
      await expect(page).toHaveURL(baseURL + '/recall')
      await expect(page.locator('#recall-query')).toBeFocused()
      await expect.poll(() => calls(report, searches).length).toBe(1)
      expect(report.onlyQuery).toBe(true)
      if (fail) await expect(page.locator('.recall-page')).toContainText('检索暂不可用')
      else await expect.poll(() => calls(report, searches + '/fixture').length).toBe(1)
      const history = await page.evaluate(() => {
        const state = globalThis.history.state
        const clue = globalThis.document.querySelector('#recall-query').value
        return { valid: /^[0-9a-f]{32}$/.test(state.workspaceRecall),
          leaked: [globalThis.location.href, JSON.stringify(state), JSON.stringify(globalThis.localStorage),
            JSON.stringify(globalThis.sessionStorage)].some(s => s.includes(clue)) }
      })
      expect(history).toEqual({ valid: true, leaked: false })
      await page.goBack()
      await state(page, 'ready')
      await expect(query).toHaveValue('')
      await page.goForward()
      await expect(page.locator('#recall-query')).toHaveValue('')
      await page.reload()
      await expect(page.locator('#recall-query')).toHaveValue('')
      await page.goto('/space/my')
      await state(page, 'ready')
      await query.fill('不应传入')
      await home(page).locator('a[href="/recall"]').click()
      await expect(page.locator('#recall-query')).toHaveValue('')
      expect(writes(report).map(r => r.path)).toEqual([searches])
      expect(calls(report, searches + '/fixture')).toHaveLength(fail ? 0 : 1)
    })
  }

  test('D12 真实键盘 Enter 导航并创建一次，筛选无附加参数', async ({ page, baseURL }) => {
    const { report } = await start(page, baseURL, { ...normal(), expected: '本地键盘测试' })
    await page.goto('/space/my')
    await state(page, 'ready')
    await button(page, '私有').click()
    const input = page.getByLabel('找回线索', { exact: true })
    await input.fill('本地键盘测试')
    await input.press('Enter')
    await expect(page).toHaveURL(baseURL + '/recall')
    await expect.poll(() => calls(report, searches + '/fixture').length).toBe(1)
    expect(report.onlyQuery).toBe(true)
    expect(writes(report).map(r => r.path)).toEqual([searches])
  })

  test('D13 单一助手清空入口保留草稿，没有隐式会话写入', async ({ page, baseURL }) => {
    const clear = '/api/ai/chat/clear'
    const release = Promise.withResolvers()
    await page.addInitScript(id => {
      globalThis.localStorage.setItem('ai_msgs_' + id, JSON.stringify([
        { role: 'assistant', content: '起始' }, { role: 'user', content: '本地历史' }
      ]))
    }, actor.id)
    const { report } = await start(page, baseURL, { ...normal(), intercept: async ({ key, ok }) => {
      if (key === 'POST ' + clear) { await release.promise; return ok(true) }
    } })
    await page.goto('/space/my')
    await expect(page.locator('.ai-card')).toContainText('本地历史')
    await page.locator('.chat-input').fill('未发送')
    await button(page, '重新加载已创建空间').click()
    await state(page, 'ready')
    const action = button(page, '清空对话')
    await expect(page.locator('.ai-section button').filter({ hasText: '清空' })).toHaveCount(1)
    expect(calls(report, clear)).toHaveLength(0)
    await action.click()
    await expect(action).toBeDisabled()
    await expect(page.locator('.ai-card')).not.toContainText('本地历史')
    release.resolve()
    await expect(action).toBeEnabled()
    await expect(page.locator('.chat-input')).toHaveValue('未发送')
    expect(calls(report, clear)).toHaveLength(1)
    expect(await page.evaluate(id => globalThis.localStorage.getItem('ai_msgs_' + id)?.includes('本地历史'), actor.id)).toBe(false)
    expect(writes(report)).toEqual([])
  })

  for (const narrow of [false, true]) {
    test('D14 首屏、长名、回流、键盘和减少动效 ' + (narrow ? '窄屏' : '大中屏'), async ({ page, baseURL }, info) => {
      const options = normal()
      const longName = '长名称与连续字符' + 'W'.repeat(21)
      if (narrow) options.own[1].spaceName = longName
      const { report } = await start(page, baseURL, options)
      const sizes = narrow
        ? [[721, 810], [720, 810], [601, 810], [600, 810], [390, 844], [375, 812], [320, 700]]
        : [[1440, 900], [824, 742], [1366, 768], [1024, 640], [980, 690]]
      await page.goto('/space/my')
      await state(page, 'ready')
      await expect(home(page).locator('.panorama img')).toHaveJSProperty('complete', true)
      await expect.poll(() => home(page).locator('.panorama img').evaluate(el => el.naturalWidth)).toBeGreaterThan(0)
      await expect(page.getByRole('navigation', { name: '主导航' })).toHaveCount(1)
      await expect(page.locator('.workspace-toolbar')).toHaveCount(1)
      await expect(page.locator('[aria-label="绫页任务"]')).toHaveCount(0)
      await expect(home(page).locator('.space-card')).toHaveCount(3)
      if (narrow) await expect(home(page).getByRole('link', { name: '进入' + longName, exact: true })).toBeVisible()
      report.layout = []
      for (const [width, height] of sizes) {
        await page.setViewportSize({ width, height })
        const metrics = await home(page).evaluate(root => {
          const cards = [...root.querySelectorAll('.space-card')]
          const rect = el => el.getBoundingClientRect()
          const actions = [...root.querySelectorAll('.quick-actions a')]
          const titles = [...root.querySelectorAll('.space-name')]
          const input = root.querySelector('.finder input')
          const measure = root.ownerDocument.createElement('canvas').getContext('2d')
          measure.font = globalThis.getComputedStyle(input).font
          const primary = [...root.querySelectorAll('.space-actions a')].slice(0, 2)
          return {
            fullHint: measure.measureText(input.placeholder).width <= input.clientWidth - 4,
            sameLine: Math.abs(rect(primary[0]).top - rect(primary[1]).top) < 5,
            overflow: root.ownerDocument.documentElement.scrollWidth - globalThis.innerWidth,
            columns: cards.filter(c => rect(c).top === rect(cards[0]).top).length,
            bottom: Math.ceil(Math.max(...actions.map(a => rect(a).bottom))),
            content: rect(root.querySelector('.space-grid')).width,
            twoLines: titles.every(el => rect(el).height <= 2 * parseFloat(globalThis.getComputedStyle(el).lineHeight) + 1),
            outsideCard: actions.some(a => rect(a).right > rect(a.closest('article')).right),
            controls: actions.length
          }
        })
        report.layout.push({ width, height, ...metrics })
        expect(metrics).toMatchObject({ columns: width > 720 ? 3 : width > 600 ? 2 : 1,
          overflow: 0, controls: 6, outsideCard: false, twoLines: true, sameLine: true, fullHint: true })
        expect(metrics.content).toBeLessThanOrEqual(1192)
        if (!narrow) expect(metrics.bottom).toBeLessThanOrEqual(height)
        await snapshot(page, info, 'home-' + width + 'x' + height)
        if (width === 1440 || width === 824) {
          await tabPath(page, report, width, '.finder input, .examples button')
          await page.evaluate(() => globalThis.scrollTo(0, 0))
        }
      }
      await page.emulateMedia({ reducedMotion: 'reduce' })
      const title = home(page).locator('.open-card').first()
      await title.focus()
      for (const expected of ['pictures', 'documents']) {
        await page.keyboard.press('Tab')
        const link = home(page).locator('.quick-actions a[href$="' + expected + '"]').first()
        await expect(link).toBeFocused()
        await expect(link).toHaveCSS('outline-width', '3px')
      }
      await expect(home(page).locator('.space-card').first()).toHaveCSS('transition-duration', '0s')
      await page.evaluate(() => { globalThis.document.documentElement.style.fontSize = '150%' })
      expect(await page.evaluate(() => globalThis.document.documentElement.scrollWidth - globalThis.innerWidth)).toBe(0)
      report.zoom = await home(page).locator('.finder input').evaluate(input => {
        const measure = input.ownerDocument.createElement('canvas').getContext('2d')
        measure.font = globalThis.getComputedStyle(input).font
        return { available: input.clientWidth - 4, required: Math.ceil(measure.measureText(input.placeholder).width) }
      })
      await snapshot(page, info, 'zoom-150-' + sizes.at(-1)[0])
      expect(report.zoom.required).toBeLessThanOrEqual(report.zoom.available)
      expect(reads(report)).toEqual([1, 1, 1])
      expect(writes(report)).toEqual([])
      expect(report.requests.filter(r => r.path.startsWith('/api/')).map(r => r.path).sort())
        .toEqual(['/api/user/current', owned, joined, summary].sort())
    })
  }
}
