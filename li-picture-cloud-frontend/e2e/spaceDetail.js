import { expect, test } from '@playwright/test'
import { Buffer } from 'node:buffer'
import { readFile } from 'node:fs/promises'

const actor = { id: '9007199254740999', userName: '示例用户', userRole: 'user' }
const team = { id: '9223372036854775806', userId: actor.id, spaceType: 1, spaceName: '海岸考察组',
  spaceLevel: 0, totalCount: 6, maxCount: 100, totalSize: 254054, maxSize: 104857600 }
const privateSpace = { ...team, id: '9223372036854775805', spaceType: 0, spaceName: '旅行手记' }
const invited = { ...team, id: '9223372036854775804', userId: '77', spaceName: '工作室' }
const edit = ['picture:view', 'picture:upload', 'picture:edit', 'picture:delete']
const manage = [...edit, 'spaceUser:manage']
const view = ['picture:view']
const images = [
  { id: '901', name: '海岸行记', picFormat: 'jpg', picWidth: 960, picHeight: 640, url: '/images/mosaic/travel.jpg', recallStatus: 'READY' },
  { id: '902', name: '山间视野', picFormat: 'jpg', picWidth: 960, picHeight: 640, url: '/images/mosaic/nature.jpg', recallStatus: 'PROCESSING' }
]
const files = ['PDF', 'DOCX', 'MD', 'TXT'].map((format, index) => ({
  id: String(701 + index), format, name: ['海岸考察记录.pdf', '观测点位.docx', '潮汐摘要.md', '现场笔记.txt'][index],
  pageCount: 7, fileSize: 25700, createTime: '2026-12-15T00:00:00Z', recallStatus: ['READY', 'PROCESSING', 'READY', 'FAILED'][index],
  failReason: index === 3 ? '整理时出错，可以稍后重试' : undefined
}))
const photoPath = '/api/picture/list/page/vo/cache'
const docPath = '/api/document/list/page'
const summaryPath = '/api/workspace/summary'
const permissionsPath = '/api/spaceUser/permissions'
const uploadPaths = ['/api/picture/upload', '/api/picture/upload/url', '/api/document/upload']
const button = (page, name) => page.getByRole('button', { name, exact: true })
const main = page => page.locator('.space-detail-page')
const pathFor = (space, docs = false) => '/space/' + space.id + (docs ? '?tab=documents' : '')
const screenshot = (page, info, name) => page.screenshot({ path: info.outputPath(name + '.png'), animations: 'disabled' })
const calls = (report, path) => report.requests.filter(request => request.path === path)
const writes = report => report.requests.filter(request => uploadPaths.includes(request.path))
const fail = async (route, code, message, status = 200) => {
  await route.fulfill({ status, json: { code, message } })
  return true
}
const forbidden = route => fail(route, 40101, '权限已撤销')
const waitFor = () => {
  let release
  const promise = new Promise(done => { release = done })
  return { promise, release }
}

async function navigate(page, path) {
  await page.evaluate(url => {
    const { history } = globalThis
    history.replaceState(history.state, '', url)
    globalThis.dispatchEvent(new globalThis.PopStateEvent('popstate', { state: history.state }))
  }, path)
}

async function fixedFile(page, name, mimeType, buffer) {
  const pending = page.waitForEvent('filechooser')
  await button(page, '选择文件').or(button(page, '重新选择')).click()
  const chooser = await pending
  await chooser.setFiles({ name, mimeType, buffer })
}

async function multipart(route) {
  const request = route.request()
  const body = new globalThis.Response(request.postDataBuffer(), { headers: { 'content-type': request.headers()['content-type'] } })
  const form = await body.formData()
  const file = form.get('file')
  return { fields: [...form.keys()].sort(), spaceId: form.get('spaceId'), type: file?.type, bytes: file?.size, name: file?.name }
}

export function spaceDetailTests(webFixture, fourPages, signIn) {
  async function start(page, baseURL, config = {}) {
    const data = { images: [...images], files: [...files], grants: manage, ...config }
    const rooms = [team, privateSpace, invited]
    const report = await webFixture(page, baseURL, {
      user: actor, spaces: rooms.slice(0, 2), memberships: [{
        userId: actor.id, spaceId: invited.id, get spaceRole() { return data.role || 'editor' }, space: invited
      }],
      categories: ['自然', '旅行'], picture: { ...images[0], spaceId: team.id },
      async respond(route, key, ok) {
        const req = route.request()
        const path = new URL(req.url())
        if (await data.intercept?.({ route, key, ok, req, path, data })) return true
        if (key === 'GET /api/space/get/vo') return ok(data.space ?? rooms.find(room => room.id === path.searchParams.get('id')))
        if (key === 'POST ' + permissionsPath) return ok(data.grants)
        if (key === 'POST /api/spaceUser/list') return ok([])
        if (key === 'POST ' + photoPath || key === 'POST ' + docPath) {
          const rows = path.pathname === photoPath ? data.images : data.files
          return ok({ records: rows.map(row => ({ ...row, spaceId: req.postDataJSON().spaceId })), total: rows.length })
        }
        if (key === 'GET ' + summaryPath) return ok({
          complete: true, recallEnabled: true,
          spaces: rooms.map(room => ({ spaceId: room.id, group: room === invited ? 'joined' : 'owned',
            originals: data.images.length + data.files.length, canUpload: data.grants.includes('picture:upload'),
            ready: [...data.images, ...data.files].filter(item => item.recallStatus === 'READY').length }))
        })
        if (key === 'GET /images/mosaic/travel.jpg' || key === 'GET /images/mosaic/nature.jpg') {
          await route.continue()
          return true
        }
        if (key === 'POST /api/space/add') return ok(privateSpace.id)
        if (uploadPaths.includes(path.pathname)) {
          const info = path.pathname.endsWith('/url') ? req.postDataJSON() : await multipart(route)
          data.uploads.push(info)
          if (data.upload) return data.upload({ info, route, ok, data })
          return ok({ id: '801', spaceId: info.spaceId, recallStatus: 'PROCESSING' })
        }
        return false
      }
    })
    report.uploads = data.uploads = []
    return { data, report }
  }

  test('C1 真实分组与用量、原件链接和权限动作，跨断点回流', async ({ page, baseURL }, info) => {
    const { report } = await start(page, baseURL)
    await page.goto(pathFor(team))
    await expect(main(page).locator('h1')).toHaveText(team.spaceName)
    await expect(main(page).locator('.identity')).toHaveText(/我创建的团队.*管理员/)
    await expect(main(page).locator('.usage')).toContainText('6 / 100')
    await expect(main(page).locator('.usage')).toContainText('248.1 KB / 100.0 MB')
    await expect(main(page).locator('.card-img')).toHaveCount(2)
    await expect.poll(() => page.locator('.card-img').evaluateAll(nodes => nodes.every(img => img.naturalWidth > 0))).toBe(true)
    const geometry = report.geometry = []
    for (const [width, height] of [[1440, 900], [824, 742], [1366, 768], [1024, 640], [981, 810], [980, 810],
      [768, 840], [767, 840], [721, 800], [720, 800], [601, 800], [600, 800], [481, 820], [480, 820], [390, 844], [375, 812], [320, 700]]) {
      await page.setViewportSize({ width, height })
      const size = await main(page).evaluate(el => {
        const doc = el.ownerDocument.documentElement
        const box = el.querySelector('.search-box-inline')
        const selects = [...el.querySelectorAll('.filter-select')]
        const elements = [...el.querySelectorAll('a, button, input, select')].filter(item => item.getClientRects().length)
        return { width: doc.clientWidth, scroll: doc.scrollWidth, input: box.querySelector('input').offsetWidth, box: box.offsetWidth,
          options: selects.map(select => select.offsetWidth), clipped: elements.some(item => {
            const rect = item.getBoundingClientRect()
            return rect.right > doc.clientWidth + 0.1 || rect.left < -0.1
          }) }
      })
      geometry.push(size)
      expect(size).toMatchObject({ width, scroll: width, clipped: false })
      expect(Math.min(...size.options)).toBeGreaterThanOrEqual(90)
      expect(size.input).toBeGreaterThanOrEqual(width >= 768 ? 385 : 260)
      if (width <= 480) expect(size.input).toBe(size.box)
      if ([1440, 824, 390, 375, 320].includes(width)) await screenshot(page, info, 'pictures-' + width)
    }
    await button(page, '成员管理').click()
    await expect(page.getByRole('dialog', { name: '团队成员管理' })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(button(page, '成员管理')).toBeFocused()
    await button(page, '文档').click()
    await expect(main(page).locator('.documents li')).toHaveCount(4)
    for (const [i, doc] of files.entries()) {
      const link = main(page).getByRole('link', { name: doc.name, exact: true })
      await expect(link).toHaveAttribute('href', '/document/' + doc.id + (i ? '/read' : '?page=1'))
    }
    await expect(button(page, '重试整理 现场笔记.txt')).toBeVisible()
    for (const [width, height] of [[1440, 900], [824, 742], [390, 844], [320, 700]]) {
      await page.setViewportSize({ width, height })
      await page.evaluate(() => globalThis.scrollTo(0, 0))
      expect(await main(page).evaluate(el => el.ownerDocument.documentElement.scrollWidth)).toBe(width)
      await screenshot(page, info, 'documents-' + width)
    }
    await expect(button(page, '上传文档')).toBeVisible()
    expect(writes(report)).toEqual([])
  })

  test('C1 图片原件支持 Enter 和空格，返回后卡片操作独立可达', async ({ page, baseURL }) => {
    const { report } = await start(page, baseURL)
    await page.goto(pathFor(team))
    const link = main(page).getByRole('link', { name: '查看图片：海岸行记', exact: true })
    for (const key of ['Enter', 'Space']) {
      await expect(link).toHaveAttribute('href', '/picture/901')
      await link.focus()
      await page.keyboard.press(key)
      await expect(page).toHaveURL(baseURL + '/picture/901')
      await expect(page.locator('.pic-name')).toHaveText('海岸行记')
      await expect.poll(() => calls(report, '/api/picture/get/vo').length).toBe(key === 'Enter' ? 1 : 2)
      await page.goBack()
      await expect(page).toHaveURL(baseURL + pathFor(team))
    }
    const editButton = button(page, '编辑 海岸行记')
    await editButton.focus()
    await page.keyboard.press('Space')
    await expect(page.getByRole('dialog', { name: '编辑图片' })).toBeVisible()
    await expect(page).toHaveURL(baseURL + pathFor(team))
    expect(calls(report, '/api/picture/get/vo')).toHaveLength(2)
    expect(writes(report)).toEqual([])
  })

  test('C1 授权前不泄露资料，换空间的旧权限不回填，查看者无写入', async ({ page, baseURL }, info) => {
    const wait = waitFor()
    const { data, report } = await start(page, baseURL, {
      grants: view, role: 'viewer', images: [{ ...images[0], recallStatus: 'FAILED' }],
      intercept: async ({ key, path, ok }) => {
        if (key === 'POST ' + permissionsPath && path.searchParams.get('spaceId') === team.id) {
          await wait.promise
          return ok(manage)
        }
      }
    })
    await page.goto(pathFor(team))
    await expect.poll(() => calls(report, permissionsPath).length).toBe(1)
    await expect(main(page)).not.toContainText(team.spaceName)
    await expect(main(page)).not.toContainText('素材数量')
    expect(calls(report, photoPath)).toEqual([])
    await navigate(page, pathFor(invited))
    await expect(main(page).locator('h1')).toHaveText(invited.spaceName)
    wait.release()
    await expect(main(page).locator('.identity')).toHaveText(/我加入的团队.*查看者/)
    await expect(main(page).getByRole('link', { name: '查看图片：海岸行记' })).toBeVisible()
    await expect(main(page).locator('.recall-status')).toHaveText('整理失败')
    expect(calls(report, photoPath).map(r => JSON.parse(r.body).spaceId)).toEqual([invited.id])
    const excluded = main(page).getByRole('button', { name: /成员管理|批量管理|上传|编辑|删除|重试/ })
    await expect(excluded).toHaveCount(0)
    await button(page, '文档').click()
    await expect(main(page).locator('.documents li')).toHaveCount(4)
    await expect(excluded).toHaveCount(0)
    await expect(main(page)).toContainText('请联系空间管理员或编辑者处理')
    await page.setViewportSize({ width: 824, height: 742 })
    await screenshot(page, info, 'viewer-824')
    data.intercept = ({ key, route }) => key === 'POST ' + photoPath ? forbidden(route) : false
    await button(page, '图片').click()
    await expect(main(page).getByRole('alert')).toContainText('空间或权限已变化')
    await expect(main(page)).not.toContainText(invited.spaceName)
    await expect(main(page).locator('img, .usage, .documents, .picture-list, .space-header')).toHaveCount(0)
    await screenshot(page, info, 'denied-824')
    data.grants = []
    await button(page, '重新加载空间权限').click()
    await expect(main(page).getByRole('alert')).toContainText('空间或权限已变化')
    expect(calls(report, photoPath)).toHaveLength(2)
    expect(writes(report)).toEqual([])
    await main(page).getByRole('link', { name: '返回我的空间' }).click()
    await expect(page).toHaveURL(baseURL + '/space/my')
  })

  test('C1 先前可写但随后只读的受邀成员，核对前只可查看', async ({ page, baseURL }, info) => {
    const { data, report } = await start(page, baseURL, {
      role: 'viewer', grants: manage, images: [], files: [{ ...files[3] }]
    })
    await page.goto(pathFor(invited))
    await expect(main(page).locator('.identity')).toContainText('查看者')
    await expect(main(page)).toContainText('仅可查看原件')
    await expect(main(page)).toContainText('空间暂无图片')
    await expect(main(page).getByRole('button', { name: /上传|管理/ })).toHaveCount(0)
    await button(page, '文档').click()
    const title = main(page).getByRole('link', { name: files[3].name, exact: true })
    const read = main(page).getByRole('link', { name: '阅读 ' + files[3].name, exact: true })
    await expect(title).toHaveAttribute('href', '/document/704/read')
    await expect(read).toHaveAttribute('href', '/document/704/read')
    await expect(main(page).getByRole('button', { name: /重试|删除|上传|管理/ })).toHaveCount(0)
    await page.setViewportSize({ width: 824, height: 742 })
    await screenshot(page, info, 'role-conflict-824')
    data.grants = view
    await button(page, '重新加载空间权限').click()
    await expect(main(page)).toContainText('可以查看原件')
    await expect(title).toBeVisible()
    await expect(read).toBeVisible()
    expect(calls(report, permissionsPath)).toHaveLength(2)
    expect(calls(report, summaryPath)).toHaveLength(0)
    expect(writes(report)).toEqual([])
  })

  test('C1 名称或简介、分类、格式与排序只影响本空间，区分空、筛选空、失败和翻页', async ({ page, baseURL }) => {
    const { data, report } = await start(page, baseURL, { grants: edit, images: [] })
    await page.goto(pathFor(invited) + '?tab=other&target=gallery')
    await expect(main(page)).toContainText('空间暂无图片')
    await expect(main(page).locator('.identity')).toHaveText(/我加入的团队.*编辑者/)
    await expect(button(page, '成员管理')).toHaveCount(0)
    await expect(button(page, '上传图片')).toBeVisible()
    await expect(main(page)).not.toContainText('上传第一份素材')
    const search = page.getByRole('searchbox', { name: '本空间图片名称或简介' })
    await search.fill('  雪山  ')
    await search.press('Enter')
    await expect(main(page)).toContainText('没有符合筛选条件的图片')
    const filters = main(page).locator('select.filter-select')
    await filters.nth(0).selectOption('自然')
    await filters.nth(1).selectOption('png')
    await filters.nth(2).selectOption('ascend')
    const params = () => JSON.parse(calls(report, photoPath).at(-1).body)
    await expect.poll(params).toEqual({ spaceId: invited.id, current: 1, pageSize: 12, searchText: '雪山',
      category: '自然', picFormat: 'png', sortField: 'createTime', sortOrder: 'ascend' })
    data.intercept = ({ key, route }) => key === 'POST ' + photoPath ? fail(route, 50000, '暂时无法加载', 503) : false
    await button(page, '清除筛选').click()
    await expect(main(page).getByRole('alert')).toContainText('暂时无法加载')
    await expect(main(page)).not.toContainText(/空间暂无图片|没有符合筛选/)
    await expect(search).toHaveValue('')
    const before = calls(report, photoPath).length
    data.intercept = ({ key, req, ok }) => key === 'POST ' + photoPath
      ? ok({ records: [images[req.postDataJSON().current - 1]], total: 13 }) : false
    await button(page, '重新加载图片').click()
    await expect(main(page)).toContainText('海岸行记')
    await button(page, '下一页').click()
    await expect(main(page)).toContainText('山间视野')
    expect(params()).toEqual({ spaceId: invited.id, current: 2, pageSize: 12, sortField: 'createTime', sortOrder: 'ascend' })
    expect(calls(report, photoPath)).toHaveLength(before + 2)
    expect(writes(report)).toEqual([])
    await main(page).getByRole('link', { name: '返回我的空间' }).click()
    await expect(page).toHaveURL(baseURL + '/space/my')
  })

  for (const doc of [false, true]) {
    const label = doc ? 'PDF' : '图片'
    const name = doc ? 'sample.pdf' : 'sample.jpg'
    const mime = doc ? 'application/pdf' : 'image/jpeg'
    const limit = (doc ? 20 : 2) * 1024 * 1024
    const list = doc ? docPath : photoPath
    const path = doc ? '/api/document/upload' : '/api/picture/upload'
    const small = async () => doc ? fourPages() : readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url))

    test('C2 ' + label + ' 类型、大小、取消重选、唯一 multipart 及成功后重新核对', async ({ page, baseURL }, info) => {
      const wait = waitFor()
      const { report } = await start(page, baseURL, {
        space: { ...invited, totalCount: 0, totalSize: 0 }, grants: edit, images: [], files: [],
        async upload({ info, data, ok }) {
          await wait.promise
          data.space.totalCount = 9
          data[doc ? 'files' : 'images'] = [{ ...(doc ? files[0] : images[0]), id: '801', name, recallStatus: 'PROCESSING' }]
          return ok({ id: '801', spaceId: info.spaceId, recallStatus: 'PROCESSING' })
        }
      })
      await page.goto(pathFor(invited, doc))
      await expect(main(page).getByRole('heading', { name: '上传第一份素材' })).toBeVisible()
      await button(page, '上传' + (doc ? ' PDF' : '图片')).click()
      const panel = main(page).locator('.upload-panel')
      await expect(panel).toContainText('上传到「工作室」')
      await expect(panel).toContainText('有查看权限的成员和平台管理员可见')
      await expect(panel).toContainText(doc ? 'PDF 最多 100 页' : '2 MiB')
      await fixedFile(page, 'bad.gif', 'image/gif', Buffer.from('GIF89a'))
      await expect(panel.getByRole('alert')).toContainText(doc ? 'PDF' : 'JPEG')
      await expect(button(page, '上传到空间')).toBeDisabled()
      await fixedFile(page, name, mime, Buffer.alloc(limit + 1))
      await expect(panel.getByRole('alert')).toContainText(doc ? '20MB' : '2 MiB')
      await expect(button(page, '上传到空间')).toBeDisabled()
      const sample = await small()
      await fixedFile(page, name, mime, sample)
      await expect(button(page, '上传到空间')).toBeEnabled()
      const opening = page.waitForEvent('filechooser')
      await button(page, '重新选择').click()
      await (await opening).setFiles([])
      await expect(button(page, '上传到空间')).toBeDisabled()
      await fixedFile(page, name, mime, sample)
      await button(page, '取消上传').click()
      await expect(panel).toHaveCount(0)
      expect(writes(report)).toEqual([])
      await button(page, '上传' + (doc ? ' PDF' : '图片')).click()
      const buffer = Buffer.alloc(limit, 32)
      sample.copy(buffer)
      await fixedFile(page, name, mime, buffer)
      await expect(panel).toContainText(name)
      await expect(button(page, '上传到空间')).toBeEnabled()
      for (const [width, height] of [[1440, 900], [824, 742], [320, 700]]) {
        await page.setViewportSize({ width, height })
        await page.evaluate(() => globalThis.scrollTo(0, 0))
        expect(await panel.evaluate(el => el.ownerDocument.documentElement.scrollWidth)).toBe(width)
        await screenshot(page, info, (doc ? 'pdf-' : 'upload-') + width)
      }
      const summaries = calls(report, summaryPath).length
      const lists = calls(report, list).length
      const checks = calls(report, permissionsPath).length
      await button(page, '上传到空间').dblclick()
      await expect.poll(() => report.uploads.length, { timeout: 20000 }).toBe(1)
      expect(writes(report).map(r => r.path)).toEqual([path])
      expect(report.uploads).toEqual([{ fields: ['file', 'spaceId'], spaceId: invited.id, type: mime, name, bytes: limit }])
      expect(calls(report, permissionsPath)).toHaveLength(checks + 1)
      expect(calls(report, permissionsPath).at(-1).search).toBe('?spaceId=' + invited.id)
      await expect(button(page, '正在上传…')).toBeDisabled()
      wait.release()
      await expect(main(page)).toContainText('已存入「工作室」')
      await expect(main(page).locator('.usage')).toContainText('9 / 100')
      await expect(main(page).locator(doc ? '.doc-state' : '.recall-status')).toContainText('整理中')
      await expect(main(page)).not.toContainText('已可找回')
      await expect.poll(() => calls(report, summaryPath).length).toBe(summaries + 1)
      expect(calls(report, list).length).toBe(lists + 1)
      expect(calls(report, '/api/space/get/vo')).toHaveLength(3)
      expect(writes(report)).toHaveLength(1)
    })

    test('C2 ' + label + ' 目标变化、丢权与网络中断都不能把旧选择发往别处', async ({ page, baseURL }) => {
      const { data, report } = await start(page, baseURL, { grants: edit, upload: async ({ route }) => {
        await route.abort('connectionreset')
        return true
      } })
      const ready = async () => {
        await button(page, doc ? '上传文档' : '上传图片').click()
        await fixedFile(page, name, mime, await small())
        await expect(button(page, '上传到空间')).toBeEnabled()
      }
      await page.goto(pathFor(privateSpace, doc))
      await ready()
      await expect(main(page).locator('.target-line')).toContainText('私有空间，空间所有者和平台管理员可见')
      const held = waitFor()
      data.intercept = async ({ key, path, ok }) => {
        if (key === 'POST ' + permissionsPath && path.searchParams.get('spaceId') === privateSpace.id) {
          await held.promise
          return ok(edit)
        }
      }
      await button(page, '上传到空间').click()
      await expect(button(page, '正在核对权限…')).toBeDisabled()
      await navigate(page, pathFor(invited, doc))
      await expect(main(page).locator('h1')).toHaveText(invited.spaceName)
      held.release()
      await expect(main(page).locator('.upload-panel')).toHaveCount(0)
      await ready()
      data.grants = view
      await button(page, '上传到空间').click()
      await expect(main(page)).toContainText('空间或权限已变化')
      await expect(main(page)).not.toContainText(name)
      expect(writes(report)).toHaveLength(0)
      data.grants = edit
      await button(page, '重新加载空间权限').click()
      await ready()
      const lists = calls(report, list).length
      await button(page, '上传到空间').click()
      await expect(main(page)).toContainText('上传结果尚未确认，请核对')
      await expect.poll(() => calls(report, list).length).toBeGreaterThan(lists)
      expect(JSON.parse(calls(report, list).at(-1).body).spaceId).toBe(invited.id)
      await expect(button(page, '上传到空间')).toHaveCount(0)
      await button(page, '重新核对').click()
      await expect(main(page)).toContainText('上传结果尚未确认')
      expect(writes(report).map(r => r.path)).toEqual([path])
      expect(report.uploads[0].spaceId).toBe(invited.id)
      expect(calls(report, summaryPath).length).toBeGreaterThanOrEqual(1)
    })

    for (const result of ['断线', '成功', '拒绝']) {
      test('C-R2 ' + label + ' 写出后浏览器后退到另一分区，' + result, async ({ page, baseURL }) => {
        const gate = waitFor()
        const { report } = await start(page, baseURL, {
          grants: edit, images: images.slice(0, 1), files: files.slice(0, 1),
          async upload({ route, ok, info }) {
            await gate.promise
            if (result === '拒绝') return fail(route, 50001, '空间大小不足')
            if (result === '成功') return ok({ id: '809', spaceId: info.spaceId })
            await route.abort('connectionreset')
            return true
          }
        })
        const original = doc ? '文档' : '图片'
        const other = doc ? '图片' : '文档'
        const rows = isDoc => main(page).locator(isDoc ? '.documents li' : '.card-img')
        const previous = pathFor(privateSpace, !doc)
        const source = '/space/' + privateSpace.id + '?tab=' + (doc ? 'documents' : 'pictures')
        await page.goto(previous)
        await expect(rows(!doc)).toHaveCount(1)
        // 页内切区用 replace，先保留一条同文档历史，再通过浏览器真实后退返回它。
        await page.evaluate(() => globalThis.history.pushState(globalThis.history.state, '', globalThis.location.href))
        await button(page, original).click()
        await expect(page).toHaveURL(baseURL + source)
        await expect(rows(doc)).toHaveCount(1)
        await button(page, '上传' + original).click()
        await fixedFile(page, name, mime, await small())
        await button(page, '上传到空间').click()
        await expect.poll(() => report.uploads.length).toBe(1)
        expect(report.uploads[0]).toMatchObject({ spaceId: privateSpace.id, name, type: mime })
        const before = report.requests.length
        const historyReads = report.historyReads = []
        const sinceWrite = endpoint => report.requests.slice(before).filter(r => r.path === endpoint)
        const reads = () => report.requests.slice(before).filter(r => [photoPath, docPath].includes(r.path))
        const verify = async (times, target) => {
          await expect.poll(() => sinceWrite(summaryPath).length).toBe(times)
          historyReads.push({ target, source: original, result, pictures: sinceWrite(photoPath).length,
            documents: sinceWrite(docPath).length, permissions: sinceWrite(permissionsPath).length, summaries: sinceWrite(summaryPath).length })
          expect(sinceWrite(permissionsPath).map(r => r.search)).toEqual(
            Array(times).fill('?spaceId=' + privateSpace.id))
          expect(reads().map(r => r.path).sort()).toEqual([doc ? photoPath : docPath, ...Array(times).fill(list)].sort())
          for (const request of reads()) expect(JSON.parse(request.body)).toMatchObject({ spaceId: privateSpace.id, current: 1 })
          await expect(button(page, target)).toHaveAttribute('aria-pressed', 'true')
        }
        await page.goBack()
        await expect(page).toHaveURL(baseURL + previous)
        await expect(button(page, other)).toBeDisabled()
        expect(reads()).toEqual([])
        gate.release()
        await expect(button(page, other)).toHaveAttribute('aria-pressed', 'true')
        await expect(rows(!doc)).toHaveCount(1)
        await expect(page).toHaveURL(baseURL + previous)
        await expect(main(page).locator('.upload-panel')).toHaveCount(0)
        await expect(main(page)).not.toContainText(name)
        const notice = main(page).locator('.notice[role=status]')
        if (result === '拒绝') {
          await expect(notice).toContainText('空间大小不足')
          await expect(notice).toContainText(new RegExp(original + '.*重新选择'))
          await verify(0, other)
          await button(page, original).click()
          await button(page, '上传' + original).click()
          await expect(button(page, '上传到空间')).toBeDisabled()
          await expect(main(page)).not.toContainText('空间大小不足')
        } else {
          await expect(notice).toContainText(result === '断线' ? '上传结果尚未确认' : '已存入「旅行手记」')
          await verify(1, other)
          await expect(notice).toContainText(original + '列表')
          await button(notice, '重新核对').click()
          await expect(page).toHaveURL(baseURL + source)
          await expect(rows(doc)).toHaveCount(1)
          await verify(2, original)
        }
        expect(writes(report).map(r => r.path)).toEqual([path])
      })
    }
  }

  test('C3 新建进入新空间，未上传可返回我的空间，不走管理列表', async ({ page, baseURL }, info) => {
    const { report } = await start(page, baseURL, {
      space: { ...privateSpace, totalCount: 0, totalSize: 0 }, grants: edit, images: [], files: []
    })
    await page.goto('/space/create')
    await page.locator('.create-page input').fill(privateSpace.spaceName)
    await button(page, '创建空间').click()
    await expect(page).toHaveURL(baseURL + pathFor(privateSpace))
    await expect(main(page).locator('.identity')).toContainText('私有空间')
    await expect(main(page)).toContainText('上传第一份素材')
    await expect(button(page, '上传图片')).toBeVisible()
    await expect(button(page, '上传 PDF')).toBeVisible()
    await expect(button(page, '成员管理')).toHaveCount(0)
    for (const [width, height] of [[1440, 900], [824, 742], [320, 700]]) {
      await page.setViewportSize({ width, height })
      await screenshot(page, info, 'first-' + width)
    }
    await main(page).getByRole('link', { name: '返回我的空间' }).click()
    await expect(page).toHaveURL(baseURL + '/space/my')
    expect(calls(report, '/api/space/add')).toHaveLength(1)
    expect(writes(report)).toHaveLength(0)
  })

  for (const doc of [false, true]) {
    const list = doc ? docPath : photoPath
    const selector = doc ? '.doc-state' : '.recall-status'
    const retry = doc ? '/api/recall/documents/701/retry' : '/api/recall/pictures/901/retry'
    const kind = doc ? '文档' : '图片'
    test('C3 ' + kind + ' 整理中可读、授权重试、限时轮询与手动恢复', async ({ page, baseURL }) => {
      const row = { ...(doc ? files[0] : images[0]), recallStatus: 'PROCESSING' }
      const { report } = await start(page, baseURL, {
        grants: edit, images: [row], files: [row],
        intercept: ({ key, ok }) => {
          if (key === 'POST ' + retry) { row.recallStatus = 'PROCESSING'; return ok(true) }
        }
      })
      await page.clock.install({ time: new Date('2026-12-14T00:00:00Z') })
      await page.clock.pauseAt(new Date('2026-12-14T00:01:00Z'))
      await page.goto(pathFor(team, doc))
      await expect(main(page).locator(selector)).toContainText('整理中')
      const original = main(page).getByRole('link', { name: doc ? row.name : '查看图片：' + row.name, exact: true })
      await expect(original).toHaveAttribute('href', doc ? '/document/701?page=1' : '/picture/901')
      if (doc) expect(calls(report, photoPath)).toHaveLength(0)
      else expect(calls(report, docPath)).toHaveLength(0)
      await page.clock.fastForward(4999)
      expect(calls(report, list)).toHaveLength(1)
      row.recallStatus = 'FAILED'
      await page.clock.fastForward(1)
      await expect(main(page).locator(selector)).toContainText('整理失败')
      await button(page, '重试整理 ' + row.name).click()
      await expect(main(page).locator(selector)).toContainText('整理中')
      expect(calls(report, retry)).toHaveLength(1)
      expect(calls(report, list)).toHaveLength(3)
      await page.clock.fastForward(600000)
      await expect(main(page)).toContainText('自动刷新已暂停')
      await page.clock.fastForward(60000)
      expect(calls(report, list)).toHaveLength(3)
      await expect(original).toBeVisible()
      await button(page, '刷新整理状态').click()
      await expect(main(page)).not.toContainText('自动刷新已暂停')
      await expect.poll(() => calls(report, list).length).toBe(4)
      row.recallStatus = 'READY'
      await page.clock.fastForward(5000)
      await expect(main(page).locator(selector)).toHaveText(doc ? '可找回' : '可查')
      await page.clock.fastForward(60000)
      expect(calls(report, list)).toHaveLength(5)
      expect(writes(report)).toHaveLength(0)
    })
  }

  test('C3 文档加载失败不报空，重试、换页与失权后清除', async ({ page, baseURL }) => {
    const { data, report } = await start(page, baseURL, { grants: view, role: 'viewer',
      intercept: ({ key, route }) => key === 'POST ' + docPath ? fail(route, 50000, '文档暂不可用', 503) : false
    })
    await page.goto(pathFor(invited, true))
    await expect(main(page).getByRole('alert')).toContainText('文档暂不可用')
    await expect(main(page)).not.toContainText('还没有文档')
    data.intercept = ({ key, ok }) => key === 'POST ' + docPath ? ok({ records: [files[0]], total: 21 }) : false
    await button(page, '重新加载文档').click()
    await expect(main(page)).toContainText(files[0].name)
    data.intercept = ({ key, route }) => key === 'POST ' + docPath ? forbidden(route) : false
    await button(page, '下一页').click()
    await expect(main(page).getByRole('alert')).toContainText('权限已变化')
    await expect(main(page)).not.toContainText(files[0].name)
    await expect(main(page)).not.toContainText(invited.spaceName)
    expect(calls(report, docPath).map(r => JSON.parse(r.body).current)).toEqual([1, 1, 2])
    expect(writes(report)).toHaveLength(0)
  })

  test('C3 文档业务拒绝保留原反馈，空 TXT、空白 TXT 与超过 100 页 PDF 可原地重选', async ({ page, baseURL }) => {
    const { report } = await start(page, baseURL, {
      grants: edit, upload: ({ route, info }) => fail(route, 40000, info.name.endsWith('pdf') ? 'PDF 最多 100 页'
        : info.bytes ? '文档里没有可找回的文字（暂不识别图片）' : '请选择文件')
    })
    await page.goto(pathFor(privateSpace, true))
    await button(page, '上传文档').click()
    for (const [name, sample, message] of [
      ['empty.txt', Buffer.alloc(0), '请选择文件'], ['blank.txt', Buffer.from('  \n'), '文档里没有可找回的文字'],
      ['too-many.pdf', fourPages(), 'PDF 最多 100 页']
    ]) {
      await fixedFile(page, name, name.endsWith('pdf') ? 'application/pdf' : 'text/plain', sample)
      await button(page, '上传到空间').click()
      await expect(main(page).getByRole('alert')).toContainText(message)
      await expect(button(page, '重新选择')).toBeEnabled()
    }
    expect(report.uploads.map(file => file.spaceId)).toEqual([privateSpace.id, privateSpace.id, privateSpace.id])
    expect(report.uploads.slice(0, 2).map(file => file.bytes)).toEqual([0, 3])
    expect(calls(report, summaryPath)).toHaveLength(0)
  })

  test('C2 键盘打开与退出，切号期间迟到的上传复核不发写请求', async ({ page, baseURL }) => {
    const { data, report } = await start(page, baseURL, { grants: edit })
    await page.goto(pathFor(privateSpace))
    const trigger = button(page, '上传图片')
    await trigger.focus()
    await page.keyboard.press('Enter')
    await expect(button(page, '选择文件')).toBeFocused()
    await page.keyboard.press('Escape')
    await expect(trigger).toBeFocused()
    await trigger.click()
    await fixedFile(page, 'old.jpg', 'image/jpeg', await readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url)))
    const wait = waitFor()
    data.intercept = async ({ key, ok }) => {
      if (key !== 'POST ' + permissionsPath) return
      await wait.promise
      return ok(edit)
    }
    await button(page, '上传到空间').click()
    await expect(button(page, '正在核对权限…')).toBeDisabled()
    await button(page, '打开账户菜单').click()
    await page.getByRole('dialog').getByRole('button', { name: '退出登录' }).click()
    await expect(page).toHaveURL(baseURL + '/login')
    wait.release()
    await signIn(page)
    await expect(page).toHaveURL(baseURL + '/space/my')
    await navigate(page, pathFor(team))
    await expect(main(page).locator('h1')).toHaveText(team.spaceName)
    await expect(main(page).locator('.upload-panel')).toHaveCount(0)
    await expect(main(page)).not.toContainText(/old.jpg|已存入|上传结果尚未确认/)
    expect(calls(report, '/api/user/login')).toHaveLength(1)
    expect(writes(report)).toHaveLength(0)
  })

  test('C1 320 宽长名称与未知用量可阅读，图片编辑焦点及成员权限撤回', async ({ page, baseURL }, info) => {
    const name = '海岸考察组-' + 'WinterFieldNotes'.repeat(2)
    const { data, report } = await start(page, baseURL, {
      space: { ...team, spaceName: name, totalSize: null, maxCount: null },
      images: [{ ...images[0], name: '摄影现场'.repeat(12) }],
      files: [{ ...files[0], name: '海岸线考察'.repeat(12) + '乙册.pdf' }]
    })
    await page.setViewportSize({ width: 320, height: 700 })
    await page.goto(pathFor(team))
    await expect(main(page).locator('h1')).toHaveAttribute('title', name)
    await expect(main(page).locator('.usage')).toContainText('待确认')
    await expect(main(page).locator('.usage')).not.toContainText(' 0 B')
    await expect(main(page).getByRole('link', { name: /查看图片/ })).toBeVisible()
    expect(await main(page).evaluate(el => el.ownerDocument.documentElement.scrollWidth)).toBe(320)
    const editButton = main(page).getByRole('button', { name: /^编辑 / })
    await editButton.click()
    await expect(page.getByRole('dialog', { name: '编辑图片' })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(editButton).toBeFocused()
    await button(page, '文档').click()
    await expect(main(page).locator('.file-info')).toContainText('乙册.pdf')
    expect(await main(page).evaluate(el => el.ownerDocument.documentElement.scrollWidth)).toBe(320)
    await page.evaluate(() => globalThis.scrollTo(0, 0))
    await screenshot(page, info, 'long-320')
    data.intercept = ({ key, route }) => key === 'POST /api/spaceUser/list' ? forbidden(route) : false
    await button(page, '成员管理').click()
    await expect(main(page)).toContainText('权限已变化')
    await expect(main(page)).not.toContainText(name)
    await expect(page.getByRole('dialog')).toHaveCount(0)
    expect(writes(report)).toHaveLength(0)
  })

  test('C-R1 本人降权的确认期间不能关掉面板，重读后不保留旧入口', async ({ page, baseURL }) => {
    const gate = waitFor()
    const { data, report } = await start(page, baseURL, {
      role: 'admin',
      intercept: async ({ key, ok }) => {
        if (key === 'POST /api/spaceUser/list') {
          return ok([{ id: '707', userId: actor.id, spaceId: invited.id, spaceRole: 'admin' }])
        }
        if (key === 'POST /api/spaceUser/edit') {
          await gate.promise
          return ok(true)
        }
      }
    })
    await page.setViewportSize({ width: 824, height: 742 })
    await page.goto(pathFor(invited))
    await button(page, '成员管理').click()
    const dialog = page.getByRole('dialog', { name: '团队成员管理' })
    const close = button(dialog, '关闭')
    page.once('dialog', alert => alert.accept())
    await dialog.getByRole('combobox', { name: '修改角色 ' + actor.id }).selectOption('viewer')
    await expect(close).toBeDisabled()
    await expect.poll(() => calls(report, '/api/spaceUser/edit').length).toBe(1)
    const box = await close.boundingBox()
    await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2)
    await expect(dialog).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(dialog).toBeVisible()
    await page.mouse.click(4, 120)
    await expect(dialog).toBeVisible()
    await navigate(page, pathFor(invited, true))
    await expect(dialog).toBeVisible()
    data.grants = view
    data.role = 'viewer'
    gate.release()
    await expect(dialog).toHaveCount(0)
    await expect(main(page).locator('.identity')).toContainText('查看者')
    await expect(button(page, '文档')).toHaveAttribute('aria-pressed', 'true')
    await button(page, '图片').click()
    await expect(main(page).getByRole('link', { name: '查看图片：海岸行记' })).toBeVisible()
    await expect(main(page).getByRole('button', { name: /成员管理|上传|批量管理|删除/ })).toHaveCount(0)
    expect(calls(report, permissionsPath)).toHaveLength(2)
    expect(calls(report, '/api/spaceUser/edit')).toHaveLength(1)
    expect(writes(report)).toEqual([])
  })

  test('C-R1 上传核权和发送期间不并发改角色，同空间历史切换等回执', async ({ page, baseURL }) => {
    const check = waitFor(), send = waitFor()
    let reads = 0
    const { report } = await start(page, baseURL, {
      async intercept({ key, ok }) {
        if (key === 'GET /api/space/get/vo' && ++reads === 2) {
          await check.promise
          return ok(team)
        }
      },
      async upload({ ok, info }) {
        await send.promise
        return ok({ id: '805', spaceId: info.spaceId })
      }
    })
    await page.goto(pathFor(team))
    const manageMembers = button(page, '成员管理')
    await button(page, '上传图片').click()
    await fixedFile(page, 'sample.jpg', 'image/jpeg', await readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url)))
    await expect(manageMembers).toBeEnabled()
    await button(page, '上传到空间').click()
    await expect.poll(() => reads).toBe(2)
    await expect(manageMembers).toBeDisabled()
    expect(writes(report)).toEqual([])
    check.release()
    await expect.poll(() => report.uploads.length).toBe(1)
    await expect(manageMembers).toBeDisabled()
    await navigate(page, pathFor(team, true))
    await expect(button(page, '文档')).toBeDisabled()
    send.release()
    await expect(main(page)).toContainText('已存入「海岸考察组」')
    await expect(button(page, '文档')).toHaveAttribute('aria-pressed', 'true')
    await expect(manageMembers).toBeEnabled()
    await expect.poll(() => calls(report, summaryPath).length).toBe(1)
    await expect.poll(() => calls(report, docPath).length).toBe(1)
    expect(calls(report, '/api/spaceUser/edit')).toEqual([])
    expect(writes(report)).toHaveLength(1)
    expect(report.uploads[0].spaceId).toBe(team.id)
  })

  for (const doc of [false, true]) {
    test('C-R1 写出后删除旧件刷新同空间新名称，' + (doc ? '文档断线' : '图片成功'), async ({ page, baseURL }) => {
      const gate = waitFor()
      const remove = doc ? '/api/document/delete' : '/api/picture/delete'
      const label = doc ? '上传文档' : '上传图片'
      const { report } = await start(page, baseURL, {
        space: { ...privateSpace }, grants: edit,
        intercept: ({ key, ok, data }) => {
          if (key !== 'POST ' + remove) return
          data.space.spaceName = '改名的旅行手记'
          data[doc ? 'files' : 'images'].shift()
          return ok(true)
        },
        async upload({ route, ok, info }) {
          await gate.promise
          if (doc) {
            await route.abort('connectionreset')
            return true
          }
          return ok({ id: '805', spaceId: info.spaceId })
        }
      })
      await page.goto(pathFor(privateSpace, doc))
      await button(page, label).click()
      if (doc) await fixedFile(page, 'notes.pdf', 'application/pdf', fourPages())
      else await fixedFile(page, 'travel.jpg', 'image/jpeg', await readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url)))
      await button(page, '上传到空间').click()
      await expect.poll(() => report.uploads.length).toBe(1)
      page.once('dialog', alert => alert.accept())
      const deletion = button(main(page), '删除 ' + (doc ? files[0].name : images[0].name))
      await deletion.focus()
      await page.keyboard.press('Enter')
      await expect(main(page).locator('h1')).toHaveText('改名的旅行手记')
      const otherTab = button(page, doc ? '图片' : '文档')
      await expect(otherTab).toBeDisabled()
      const queries = calls(report, doc ? docPath : photoPath).length
      gate.release()
      await expect(main(page).locator('.notice')).toContainText(doc ? '上传结果尚未确认' : '已存入「改名的旅行手记」')
      await expect(otherTab).toBeEnabled()
      await expect.poll(() => calls(report, summaryPath).length).toBe(1)
      await expect.poll(() => calls(report, doc ? docPath : photoPath).length).toBe(queries + 1)
      await button(page, label).click()
      await expect(button(page, '上传到空间')).toBeDisabled()
      expect(calls(report, remove)).toHaveLength(1)
      expect(calls(report, '/api/space/get/vo')).toHaveLength(4)
      expect(writes(report)).toHaveLength(1)
      expect(report.uploads[0].spaceId).toBe(privateSpace.id)
    })
  }

  test('C-R1 图片详情和图库上传的编辑及详情分享仍挂在 body', async ({ page, baseURL }) => {
    const sample = await readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url))
    const report = await webFixture(page, baseURL, {
      user: actor, picture: { ...images[0], userId: actor.id, spaceId: null, reviewStatus: 1 },
      async respond(route, key, ok) {
        if (key === 'GET /images/mosaic/travel.jpg') {
          await route.continue()
          return true
        }
        if (key === 'GET /api/picture/image-proxy') {
          await route.fulfill({ body: sample, contentType: 'image/jpeg' })
          return true
        }
        if (key === 'POST /api/picture/upload') {
          const req = route.request()
          const body = new globalThis.Response(req.postDataBuffer(), { headers: { 'content-type': req.headers()['content-type'] } })
          const form = await body.formData()
          report.replacement = { fields: [...form.keys()].sort(), id: form.get('id') }
          return ok({ id: images[0].id })
        }
      }
    })
    await stubQr(page, report)
    await page.goto('/picture/901')
    await button(page, '分享').click()
    const share = page.locator('body > .share-overlay')
    await expect(share.locator('input')).toHaveValue(baseURL + '/picture/901')
    await button(share, '关闭分享弹窗').click()
    await expect(share).toHaveCount(0)
    const editor = page.locator('body > .modal-overlay')
    const editOriginal = button(page, '编辑图片')
    await editOriginal.click()
    await expect(editor).toBeVisible()
    await button(editor, '取消').click()
    await expect(editor).toHaveCount(0)
    await editOriginal.click()
    await expect.poll(() => canvasDrawn(editor)).toBe(true)
    await button(editor, '保存并替换').click()
    await expect(editor).toHaveCount(0)
    expect(report.replacement).toEqual({ fields: ['file', 'id'], id: '901' })
    expect(writes(report)).toHaveLength(1)
    await page.goto('/upload')
    await page.locator('input[type=file]').setInputFiles({ name: 'copy.jpg', mimeType: 'image/jpeg', buffer: sample })
    await button(page, '编辑').click()
    await expect.poll(() => canvasDrawn(editor)).toBe(true)
    await button(editor, '保存并替换').click()
    await expect(editor).toHaveCount(0)
    await expect(page.getByText('copy_edited.png', { exact: true })).toBeVisible()
    expect(writes(report)).toHaveLength(1)
    expect(report.localQrStubs).toBeGreaterThan(0)
  })

  async function stubQr(page, report) {
    report.localQrStubs = 0
    await page.route('https://api.qrserver.com/**', route => {
      report.localQrStubs++
      return route.fulfill({ contentType: 'image/svg+xml', body: '<svg xmlns="http://www.w3.org/2000/svg" />' })
    })
  }

  function canvasDrawn(editor) {
    return editor.locator('canvas').evaluate(el =>
      el.getContext('2d').getImageData(el.width / 2, el.height / 2, 1, 1).data[3] > 0)
  }

  async function traverseDialog(page, dialog, report, name, close) {
    const count = name === '编辑待上传图片' ? 10 : 3
    report.traversal = []
    for (const key of ['Tab', 'Shift+Tab']) {
      const visited = new Set()
      for (let i = 0; i < count; i++) {
        await page.keyboard.press(key)
        const focused = dialog.locator(':focus')
        await expect(focused).toBeInViewport({ ratio: 0.99 })
        const state = await focused.evaluate(el => {
          const rect = el.getBoundingClientRect()
          const x = rect.left + rect.width / 2, y = rect.top + rect.height / 2
          return {
            label: el.title || el.getAttribute('aria-label') || el.textContent.trim() || el.type,
            hit: el.contains(el.ownerDocument.elementFromPoint(x, y)),
            x: Math.round(x), y: Math.round(y)
          }
        })
        report.traversal.push({ key, ...state })
        expect(state.hit).toBe(true)
        visited.add(state.label)
        if (key === 'Tab' && state.label === 'range') {
          const zoom = Number(await focused.inputValue())
          await page.keyboard.press('ArrowRight')
          await expect(focused).toHaveValue(String(zoom + 1))
          await page.keyboard.press('ArrowLeft')
          await expect(focused).toHaveValue(String(zoom))
          await screenshot(page, test.info(), 'zoom-' + page.viewportSize().width)
        }
      }
      expect(visited.size).toBe(count)
      await expect(close).toBeFocused()
    }
  }

  async function checkDialog(page, report, overlay, name, closeName, lastName, outside) {
    const layer = page.locator(overlay)
    await expect(layer).toBeVisible()
    const focus = () => layer.evaluate(el => {
      const active = el.ownerDocument.activeElement
      return { inside: el.contains(active), label: active.getAttribute('aria-label') || active.textContent.trim().slice(0, 18) }
    })
    report.modalFocus = [await focus()]
    await page.keyboard.press('Tab')
    report.modalFocus.push(await focus())
    await page.keyboard.press('Shift+Tab')
    report.modalFocus.push(await focus())
    expect(report.modalFocus.every(item => item.inside)).toBe(true)
    const dialog = page.getByRole('dialog', { name, exact: true })
    await expect(dialog).toBeVisible()
    const close = button(dialog, closeName)
    const last = button(dialog, lastName)
    await expect(close).toBeFocused()
    await page.keyboard.press('Shift+Tab')
    await expect(last).toBeFocused()
    await page.keyboard.press('Tab')
    await expect(close).toBeFocused()
    // 即使页面脚本尝试聚焦和触发底层按钮，也不能绕过正在编辑或分享的状态。
    await outside.evaluate(el => { el.focus(); el.click() })
    await expect(close).toBeFocused()
    await expect(close).toBeInViewport()
    await expect(last).toBeInViewport()
    await traverseDialog(page, dialog, report, name, close)
    expect(writes(report)).toEqual([])
    return dialog
  }

  for (const [width, height] of [[824, 742], [320, 700]]) {
    test('C-R1 上传预览编辑隔离背景、逐层 Esc、应用后明确上传 ' + width, async ({ page, baseURL }, info) => {
      const { report } = await start(page, baseURL, { grants: edit })
      await page.setViewportSize({ width, height })
      await page.goto(pathFor(invited))
      const trigger = button(page, '上传图片')
      const panel = main(page).locator('.upload-panel')
      const editPreview = button(panel, '编辑')
      const open = async () => {
        await trigger.click()
        await fixedFile(page, 'test.jpg', 'image/jpeg', await readFile(new URL('../public/images/mosaic/travel.jpg', import.meta.url)))
        await expect(button(panel, '重新选择')).toBeFocused()
        await page.keyboard.press('Shift+Tab')
        await expect(editPreview).toBeFocused()
        await page.keyboard.press('Enter')
      }
      await open()
      const dialog = await checkDialog(page, report, '.modal-overlay', '编辑待上传图片', '关闭图片编辑器',
        '保存并替换', panel.locator('.upload-form-row button'))
      await expect(dialog.locator('canvas')).toBeVisible()
      await expect.poll(() => canvasDrawn(dialog)).toBe(true)
      await screenshot(page, info, 'r1-edit-' + width)
      await page.keyboard.press('Escape')
      await expect(dialog).toHaveCount(0)
      await expect(editPreview).toBeFocused()
      await expect(panel).toContainText('test.jpg')
      await page.keyboard.press('Escape')
      await expect(trigger).toBeFocused()
      await expect(panel).toHaveCount(0)
      await open()
      await button(dialog, '取消').click()
      await expect(editPreview).toBeFocused()
      await page.keyboard.press('Enter')
      await expect(dialog).toBeVisible()
      await page.mouse.click(4, 4)
      await expect(editPreview).toBeFocused()
      await page.keyboard.press('Enter')
      await expect.poll(() => canvasDrawn(dialog)).toBe(true)
      await dialog.getByTitle('水平翻转').click()
      await button(dialog, '保存并替换').click()
      await expect(dialog).toHaveCount(0)
      await expect(editPreview).toBeFocused()
      await expect(panel).toContainText('test_edited.png')
      expect(writes(report)).toEqual([])
      await button(panel, '上传到空间').click()
      await expect(main(page)).toContainText('已存入「工作室」')
      expect(report.uploads).toHaveLength(1)
      expect(report.uploads[0]).toMatchObject({ name: 'test_edited.png', type: 'image/png', spaceId: invited.id })
      await open()
      await expect(dialog).toBeVisible()
      await navigate(page, pathFor(privateSpace))
      await expect(main(page).locator('h1')).toHaveText(privateSpace.spaceName)
      await expect(dialog).toHaveCount(0)
      await expect(main(page).getByRole('link', { name: '返回我的空间' })).toBeFocused()
      await expect(panel).toHaveCount(0)
      await expect(main(page)).not.toContainText(/test.jpg|test_edited.png/)
      expect(writes(report)).toHaveLength(1)
    })

    test('C-R1 分享隔离删除、回焦与失权 ' + width, async ({ page, baseURL }, info) => {
      const { data, report } = await start(page, baseURL)
      await stubQr(page, report)
      let confirms = 0
      page.on('dialog', async dialog => { confirms++; await dialog.dismiss() })
      await page.setViewportSize({ width, height })
      await page.clock.install({ time: new Date('2026-12-14T00:00:00Z') })
      await page.clock.pauseAt(new Date('2026-12-14T00:01:00Z'))
      await page.goto(pathFor(team))
      const share = button(main(page), '分享 海岸行记')
      await share.focus()
      await page.keyboard.press('Enter')
      const dialog = await checkDialog(page, report, '.share-overlay', '分享图片', '关闭分享弹窗',
        '复制', main(page).locator('button[aria-label="删除 海岸行记"]'))
      await expect(dialog.locator('input')).toHaveValue(baseURL + '/picture/901')
      await expect.poll(() => report.localQrStubs).toBeGreaterThan(0)
      await screenshot(page, info, 'r1-share-' + width)
      await page.keyboard.press('Escape')
      await expect(share).toBeFocused()
      await page.keyboard.press('Enter')
      await button(dialog, '关闭分享弹窗').click()
      await expect(share).toBeFocused()
      await page.keyboard.press('Enter')
      await expect(dialog).toBeVisible()
      await page.mouse.click(4, 4)
      await expect(share).toBeFocused()
      await page.keyboard.press('Enter')
      await expect(dialog).toBeVisible()
      data.intercept = ({ key, route }) => key === 'POST ' + photoPath ? forbidden(route) : false
      await page.clock.fastForward(5000)
      await expect(main(page)).toContainText('空间或权限已变化')
      await expect(dialog).toHaveCount(0)
      await expect(button(page, '重新加载空间权限')).toBeFocused()
      await expect(main(page)).not.toContainText(/海岸行记|海岸考察组/)
      await expect(main(page).locator('img, .share-overlay')).toHaveCount(0)
      expect(confirms).toBe(0)
      expect(calls(report, '/api/picture/delete')).toEqual([])
      expect(writes(report)).toEqual([])
    })
  }

  test('C2 URL 上传的配额拒绝可原地重试，字段和目标在重试前再核', async ({ page, baseURL }) => {
    const { data, report } = await start(page, baseURL, {
      grants: edit, upload: ({ route }) => fail(route, 50001, '空间大小不足')
    })
    await page.goto(pathFor(invited))
    await button(page, '上传图片').click()
    await button(page, 'URL 上传').click()
    await page.getByLabel('图片网址').fill('https://example.invalid/picture.jpg')
    await page.getByLabel('图片名称（可选）').fill('海边')
    await button(page, '上传到空间').click()
    await expect(main(page).getByRole('alert')).toHaveText('空间大小不足')
    await expect(button(page, '上传到空间')).toBeEnabled()
    expect(report.uploads).toEqual([{ fileUrl: 'https://example.invalid/picture.jpg', picName: '海边', spaceId: invited.id }])
    data.space = { ...invited, spaceType: 0 }
    await button(page, '上传到空间').click()
    await expect(main(page)).toContainText('空间或权限已变化')
    expect(writes(report)).toHaveLength(1)
  })
}
