import test from 'node:test'
import assert from 'node:assert/strict'
import { File } from 'node:buffer'
import { reactive } from 'vue'
import { rememberCreatedSpace } from '../src/utils/spaceMaterial.js'
import {
  alerts, assertNoWrites, button, byClass, calls, click, deferred, descendants,
  flush, mount, page, row, summary, text
} from './fixtures/spaceList.mjs'

const p = { id: '9223372036854775806', spaceName: '同名', userId: '42', spaceType: 0, totalCount: 0, totalSize: 0 }
const team = { ...p, id: '9223372036854775805', spaceType: 1 }
const j = { ...team, id: '9223372036854775804', userId: '9', spaceName: '其他团队' }
const grants = ['picture:view', 'picture:upload']
const image = new File(['image'], 'local.png', { type: 'image/png' })
const pdf = new File(['pdf'], 'sample.pdf', { type: 'application/pdf' })
const api = ['listSpaceVOByPage', 'listMyTeamSpaces', 'getWorkspaceSummary', 'getSpaceVOById', 'getMySpacePermissions',
  'uploadPicture', 'uploadDocument', 'post']
const counts = f => api.map(name => calls(f, name).length)
const status = f => byClass(f.root, 'my-space-page').props['data-state']
const selector = f => descendants(f.root).find(n => n.tag === 'select')
const receipt = f => byClass(f.root, 'upload-receipt')
const receiptLinks = f => descendants(receipt(f)).filter(n => n.tag === 'a').map(n => n.props.href)
const picker = (f, kind) => descendants(f.root).find(n => n.tag === 'input' && n.props['data-kind'] === kind)
const label = kind => kind === 'picture' ? '上传图片' : '上传 PDF'

async function start(t, owned = [p], overrides = {}, created = null, userRole = 'user') {
  const store = reactive({ currentUser: { id: '42', userRole }, authReady: true, isLoggedIn: true })
  if (created) rememberCreatedSpace(store.currentUser, created.id)
  const f = await mount(t, 'views/MySpaceView.vue', {
    listSpaceVOByPage: async () => page(...owned),
    getWorkspaceSummary: async () => summary(...owned.map(s => row(s))),
    getSpaceVOById: async id => [...owned, j].find(s => s.id === id),
    getMySpacePermissions: async () => [...grants],
    ...overrides
  }, store)
  await flush()
  return f
}
async function select(f, id) {
  const input = selector(f)
  assert.ok(input, '目标选择必须可用')
  assert.ok(!input.props.disabled)
  assert.ok(input.options.some(n => n.props.value === id))
  input.value = id
  input.props.onChange({ target: input })
  await flush()
}
async function choose(f, kind = 'picture') {
  const control = button(f.root, label(kind))
  const input = picker(f, kind)
  assert.ok(input)
  const action = click(control)
  assert.equal(input.clicks, 1, '点击同步打开文件选择器')
  await action
  return input
}
async function deliver(input, file) {
  input.files = [file]
  input.props.onChange({ target: input })
  await flush()
}
async function pick(f, kind = 'picture') {
  await deliver(await choose(f, kind), kind === 'picture' ? image : pdf)
}
function submit(f) {
  const send = button(f.root, '上传到空间')
  assert.ok(!send.props.disabled)
  const action = click(send)
  send.props.onClick()
  return action
}
test('P2-D D02/D03 两个同名可写空间无默认，创建提示仅限该次登录，显式选择优先', async t => {
  const blank = await start(t, [p, team])
  assert.equal(status(blank), 'choose-target')
  assert.doesNotMatch(text(blank.root), /上传图片|上传 PDF/)
  assert.ok(selector(blank))
  const options = selector(blank).options.map(text)
  assert.ok(options.some(s => s.includes(p.id) && s.includes('私有')))
  assert.ok(options.some(s => s.includes(team.id) && s.includes('创建')))
  await blank.router.push('/space/my?spaceId=' + p.id)
  await flush()
  assert.equal(status(blank), 'choose-target')
  const f = await start(t, [p, team], {}, team)
  assert.equal(selector(f).value, team.id)
  assert.ok(text(byClass(f.root, 'first-upload')).includes('空间 ID ' + team.id))
  assert.match(text(f.root), /有查看权限的成员和平台管理员可见/)
  const old = await choose(f, 'pdf')
  await select(f, p.id)
  assert.match(text(f.root), /空间所有者和平台管理员可见/)
  await deliver(old, pdf)
  await click(button(f.root, '重新加载已创建空间'))
  assert.equal(selector(f).value, p.id)
  assert.deepEqual(counts(f), [2, 1, 2, 0, 0, 0, 0, 0])
  f.store.currentUser = { id: '42' }
  await flush()
  assert.equal(status(f), 'choose-target')
  assert.equal(selector(f).value, '')
  assertNoWrites(f)
})

test('P2-D D03/D04 显式目标丢失保持重选，恢复也不自动改投', async t => {
  const f = await start(t, [p, team])
  await select(f, team.id)
  f.handlers.listSpaceVOByPage = async () => page(p)
  f.handlers.getWorkspaceSummary = async () => summary(row(p))
  await click(button(f.root, '重新加载已创建空间'))
  assert.equal(status(f), 'reselect')
  assert.doesNotMatch(text(f.root), /上传图片/)
  f.handlers.listSpaceVOByPage = async () => page(p, team)
  f.handlers.getWorkspaceSummary = async () => summary(row(p), row(team))
  await click(button(f.root, '重新加载已创建空间'))
  assert.equal(status(f), 'reselect')
  await select(f, p.id)
  assert.equal(status(f), 'first-upload')
  assertNoWrites(f)
})

for (const [role, platform, grant, expected] of [
  ['editor', 'user', true, 'first-upload'], ['viewer', 'user', false, 'read-only'],
  ['viewer', 'user', true, 'unknown'], ['editor', 'user', false, 'unknown'],
  ['viewer', 'admin', true, 'first-upload'], ['viewer', 'admin', false, 'unknown'],
  [null, 'admin', true, 'unknown']
]) {
  test(`P2-D D04 受邀 ${role}/${platform}/${grant} → ${expected}，首选后另核权限`, async t => {
    const f = await start(t, [], {
      listMyTeamSpaces: async () => [{ space: j, userId: '42', spaceId: j.id, spaceRole: role }],
      getWorkspaceSummary: async () => summary(row(j, 'joined', grant)),
      getMySpacePermissions: async () => ['picture:view']
    }, null, platform)
    assert.equal(status(f), expected)
    assert.equal(calls(f, 'getSpaceVOById').length, 0)
    if (expected === 'first-upload') {
      await pick(f)
      await flush()
      assert.deepEqual(calls(f, 'getMySpacePermissions')[0].args, [j.id])
      assert.equal(status(f), 'reselect')
      assert.doesNotMatch(text(f.root), /上传到空间/)
    } else assert.doesNotMatch(text(f.root), /上传图片|上传 PDF/)
    assertNoWrites(f)
  })
}

test('P2-D D09 取消、空文件、超限、非 PDF 和类型不符先拒绝，旧输入晚到不取用', async t => {
  const f = await start(t)
  const input = await choose(f)
  input.props.onCancel({ target: input })
  await flush()
  const next = await choose(f)
  await deliver(input, image)
  await deliver(next, new File([], 'a.png', { type: 'image/png' }))
  assert.match(alerts(f.root).join(), /空/)
  for (const [kind, file, message] of [
    ['picture', { type: 'image/png', size: 2097153 }, /2 MiB/],
    ['picture', pdf, /JPEG/], ['pdf', image, /PDF/],
    ['pdf', { name: 'test.pdf', size: 20971521 }, /20/],
    ['pdf', { name: 'test.pdf', type: 'image/png', size: 10 }, /不符/]
  ]) {
    await deliver(await choose(f, kind), file)
    assert.match(alerts(f.root).join(), message)
  }
  assert.deepEqual(counts(f), [1, 1, 1, 0, 0, 0, 0, 0])
})

test('P2-D D09 两次选件、核权中取消、同号重登、切目标均作废旧回包', async t => {
  const delayed = deferred()
  const f = await start(t, [p, team], { getMySpacePermissions: () => delayed.promise }, p)
  await pick(f)
  await select(f, team.id)
  await pick(f, 'pdf')
  await click(button(f.root, '取消选择'))
  await pick(f)
  f.handlers.getMySpacePermissions = async () => grants
  await pick(f, 'pdf')
  assert.doesNotMatch(text(f.root), /local.png|URL 上传/)
  assert.match(text(f.root), /sample.pdf/)
  delayed.reject({ status: 403 })
  await flush()
  assert.match(text(f.root), /sample.pdf/)
  assert.equal(selector(f).value, team.id)
  assert.deepEqual(counts(f), [1, 1, 1, 4, 4, 0, 0, 0])
  f.store.currentUser = { id: '42' }
  await flush()
  assert.doesNotMatch(text(f.root), /sample.pdf|上传到空间/)
  assertNoWrites(f)
})

for (const at of ['select', 'submit']) {
  for (const issue of ['rename', 'owner', 'type', 'view', 'write', 'denied']) {
    test(`P2-D D09 ${at} 复核 ${issue} 不写且要求重选`, async t => {
      const f = await start(t, [p, team], {}, team)
      if (at === 'submit') await pick(f)
      if (issue === 'rename') f.handlers.getSpaceVOById = async () => ({ ...team, spaceName: '改名' })
      if (issue === 'owner') f.handlers.getSpaceVOById = async () => ({ ...team, userId: '55' })
      if (issue === 'type') f.handlers.getSpaceVOById = async () => ({ ...team, spaceType: 0 })
      if (issue === 'view') f.handlers.getMySpacePermissions = async () => ['picture:upload']
      if (issue === 'write') f.handlers.getMySpacePermissions = async () => ['picture:view']
      if (issue === 'denied') f.handlers.getMySpacePermissions = async () => { throw { code: 40300 } }
      if (at === 'submit') await submit(f)
      else await pick(f)
      await flush()
      assert.equal(status(f), 'reselect')
      assert.match(text(f.root), /重新选择/)
      assert.doesNotMatch(text(f.root), /local.png|上传到空间/)
      assert.deepEqual(counts(f).slice(0, 3), [2, 2, 2])
      assertNoWrites(f)
    })
  }
}

for (const kind of ['picture', 'pdf']) {
  const upload = kind === 'picture' ? 'uploadPicture' : 'uploadDocument'
  const tab = kind === 'picture' ? 'pictures' : 'documents'
  for (const outcome of ['saved', 'mismatch', 'offline', 'refused', 'revoked', 'failedRefresh']) {
    test(`P2-D D10/D11 ${kind} ${outcome} 写入一次，锁原目标与原分区，回执和汇总分离`, async t => {
      const write = deferred()
      const f = await start(t, [p, team], { [upload]: () => write.promise }, team)
      await pick(f, kind)
      assert.doesNotMatch(text(f.root), /URL 上传|选择文件/)
      assert.deepEqual(counts(f), [1, 1, 1, 1, 1, 0, 0, 0])
      const action = submit(f)
      await flush()
      assert.equal(selector(f).props.disabled, true)
      assert.equal(button(f.root, '重新加载加入的团队').props.disabled, true)
      assert.equal(button(f.root, '重新加载已创建空间').props.disabled, true)
      assert.equal(button(f.root, '上传图片').props.disabled, true)
      button(f.root, '重新加载加入的团队').props.onClick()
      await click(button(f.root, '私有'))
      assert.deepEqual(counts(f), [1, 1, 1, 2, 2, Number(kind === 'picture'), Number(kind === 'pdf'), 0])
      assert.deepEqual(calls(f, 'getSpaceVOById').map(c => c.args), [[team.id], [team.id]])
      assert.deepEqual(calls(f, 'getMySpacePermissions').map(c => c.args), [[team.id], [team.id]])
      const [file, id] = calls(f, upload)[0].args
      if (kind === 'picture') {
        assert.equal(file.get('spaceId'), team.id)
        assert.equal(file.get('file').name, image.name)
      } else {
        assert.equal(id, team.id)
        assert.equal(file.name, pdf.name)
      }
      if (outcome === 'failedRefresh') {
        f.handlers.listSpaceVOByPage = async () => { throw new Error('空间暂不可读') }
        f.handlers.getWorkspaceSummary = async () => { throw new Error('汇总暂不可读') }
      }
      if (outcome === 'revoked') f.handlers.getWorkspaceSummary = async () => summary(row(p))
      if (outcome === 'saved') {
        f.handlers.listSpaceVOByPage = async () => page(p, { ...team, spaceName: '新名称', totalCount: 1 })
        f.handlers.getWorkspaceSummary = async () => summary(row(p), row(team, 'owned', true, { originals: 1, preparing: 1 }))
      }
      if (outcome === 'offline') write.reject(new Error('网络中断'))
      else if (outcome === 'refused') write.reject({ code: 50001, message: '空间大小不足' })
      else write.resolve({ spaceId: outcome === 'mismatch' ? p.id : team.id, id: '821' })
      await action
      await flush()
      if (outcome === 'refused') {
        assert.match(alerts(f.root).join(), /空间大小不足/)
        assert.ok(!receipt(f))
        assert.equal(selector(f).value, team.id)
        assert.deepEqual(counts(f).slice(0, 3), [1, 1, 1])
      } else {
        assert.deepEqual(counts(f).slice(0, 3), [2, 2, 2])
        assert.ok(receipt(f))
        assert.doesNotMatch(text(f.root), /上传图片|上传 PDF|上传第一份素材/)
        if (outcome === 'revoked') {
          assert.deepEqual(receiptLinks(f), [])
          assert.doesNotMatch(text(receipt(f)), /同名|922337/)
        } else {
          assert.deepEqual(receiptLinks(f), ['/space/' + team.id + '?tab=' + tab])
          assert.match(text(receipt(f)), kind === 'picture' ? /核对图片/ : /核对文档/)
          assert.match(text(receipt(f)), outcome === 'mismatch' || outcome === 'offline' ? /结果.*确认/ : /已存入/)
          if (outcome === 'mismatch' || outcome === 'offline') {
            assert.equal(status(f), 'verify-upload')
            assert.ok(text(receipt(f)).includes(team.id))
            assert.ok(!text(receipt(f)).includes(p.id))
          }
          if (outcome === 'saved') assert.match(text(receipt(f)), /新名称.*整理/)
          if (outcome === 'failedRefresh') assert.doesNotMatch(text(receipt(f)), /已整理/)
        }
        assert.equal(calls(f, upload).length, 1)
      }
      f.store.currentUser = { id: '42' }
      await flush()
      assert.ok(!receipt(f))
    })
  }
}

const limits = { picture: /JPEG.*PNG.*WebP.*2\s*MiB/, pdf: /PDF.*20\s*MiB.*100\s*页/ }
function description(f, kind) {
  return button(f.root, label(kind)).props['aria-describedby'].split(/\s+/).map(id => {
    const nodes = descendants(f.root).filter(n => n.props.id === id)
    assert.equal(nodes.length, 1, id)
    return text(nodes[0])
  }).join(' ')
}

for (const kind of ['picture', 'pdf']) {
  const other = kind === 'picture' ? 'pdf' : 'picture'
  test('P2-D R1 D09 ' + kind + ' 草稿换选另一类及取消时，仍说明真实限制、可见范围与同名编号', async t => {
    const twin = { ...j, id: '9223372036854775803' }
    const f = await start(t, [], {
      listMyTeamSpaces: async () => [j, twin].map(space => ({ space, userId: '42', spaceId: space.id, spaceRole: 'editor' })),
      getWorkspaceSummary: async () => summary(row(j, 'joined'), row(twin, 'joined'))
    })
    await select(f, j.id)
    function inspect(current) {
      for (const option of [other, kind]) {
        const desc = description(f, option)
        assert.match(desc, limits[option])
        assert.match(desc, /其他团队.*有查看权限的成员和平台管理员可见/)
        assert.ok(desc.includes(j.id) && !desc.includes(twin.id))
      }
      const panel = byClass(f.root, 'upload-panel')
      if (current) {
        assert.match(text(panel), limits[current])
        assert.doesNotMatch(text(panel), limits[current === 'picture' ? 'pdf' : 'picture'])
        assert.equal(button(f.root, '取消上传').focused, true)
      } else assert.ok(!panel)
      assertNoWrites(f)
    }
    inspect()
    await pick(f, kind)
    inspect(kind)
    await pick(f, other)
    inspect(other)
    await click(button(f.root, '取消上传'))
    inspect()
    assert.equal(button(f.root, label(other)).focused, true)
    const pending = await choose(f, kind)
    pending.props.onCancel({ target: pending })
    await flush()
    inspect()
    assert.equal(button(f.root, label(kind)).focused, true)
    assert.deepEqual(counts(f), [1, 1, 1, 2, 2, 0, 0, 0])
  })

  for (const removed of [true, false]) for (const outcome of ['saved', 'unknown']) {
    const access = removed ? '撤回' : '保留'
    test('P2-D R1 D11 ' + kind + ' ' + outcome + ' 后' + access + '团队访问，回执保留原结果', async t => {
      const write = deferred()
      const upload = kind === 'picture' ? 'uploadPicture' : 'uploadDocument'
      const tab = kind === 'picture' ? 'pictures' : 'documents'
      let member = true
      const f = await start(t, [p], {
        listMyTeamSpaces: async () => member ? [{ space: j, spaceId: j.id, userId: '42', spaceRole: 'editor' }] : [],
        getWorkspaceSummary: async () => member ? summary(row(p), row(j, 'joined')) : summary(row(p)),
        [upload]: () => write.promise
      })
      await select(f, j.id)
      await pick(f, kind)
      const sent = submit(f)
      await flush()
      assert.equal(calls(f, upload).length, 1)
      const [file, destination] = calls(f, upload)[0].args
      assert.equal(kind === 'pdf' ? destination : file.get('spaceId'), j.id)
      member = !removed
      if (outcome === 'saved') write.resolve({ id: '821', spaceId: j.id })
      else write.reject(new Error('网络中断'))
      await sent
      await flush()
      assert.deepEqual(counts(f), [2, 2, 2, 2, 2, Number(kind === 'picture'), Number(kind === 'pdf'), 0])
      function verify() {
        const note = text(receipt(f))
        assert.match(note, outcome === 'saved' ? /已存入/ : /结果尚未确认.*(请勿|避免)重复上传/)
        assert.doesNotMatch(note, outcome === 'saved' ? /未确认/ : /已存入/)
        assert.doesNotMatch(text(f.root), /上传第一份素材|重新选择上传空间/)
        assert.ok(!selector(f) && !byClass(f.root, 'first-upload'))
        if (removed) {
          assert.match(note, /访问权限已变化/)
          assert.doesNotMatch(note, /其他团队|922337|local\.png|sample\.pdf|图片|文档|PDF|821/)
          assert.deepEqual(receiptLinks(f), [])
          assert.ok(button(f.root, '开始另一笔上传'))
        } else {
          assert.ok(note.includes(j.spaceName))
          assert.deepEqual(receiptLinks(f), ['/space/' + j.id + '?tab=' + tab])
        }
      }
      verify()
      if (removed) {
        member = true
        await click(button(f.root, '重新加载加入的团队'))
        verify()
        assert.deepEqual(counts(f).slice(0, 3), [2, 3, 3])
        if (outcome === 'unknown') {
          const before = counts(f)
          await click(button(f.root, '开始另一笔上传'))
          assert.ok(!receipt(f))
          assert.equal(selector(f).value, '')
          assert.equal(selector(f).focused, true)
          assert.doesNotMatch(text(f.root), /原目标|重新选择上传空间/)
          assert.deepEqual(counts(f), before)
          await select(f, p.id)
          await pick(f, other)
          assert.match(text(byClass(f.root, 'upload-panel')), /同名/)
          assert.equal(calls(f, upload).length, 1)
        }
      }
      f.store.currentUser = { id: kind === 'picture' ? '42' : '64' }
      await flush()
      assert.ok(!receipt(f))
      assert.doesNotMatch(text(f.root), /开始另一笔上传|local\.png|sample\.pdf/)
      assert.equal(calls(f, 'uploadPicture').length + calls(f, 'uploadDocument').length, 1)
    })
  }
}

test('P2-D D10 同号重登的旧上传不显示也不能解新锁，卸载后无重读', async t => {
  const old = deferred(), next = deferred()
  const f = await start(t, [p, team], { uploadPicture: () => old.promise, uploadDocument: () => next.promise }, team)
  await pick(f)
  const first = submit(f)
  await flush()
  f.store.currentUser = { id: '42' }
  await flush()
  await select(f, p.id)
  await pick(f, 'pdf')
  const second = submit(f)
  await flush()
  old.resolve({ id: '11', spaceId: team.id })
  await first
  assert.equal(selector(f).props.disabled, true)
  assert.ok(!receipt(f))
  f.unmount()
  next.reject(new Error('网络中断'))
  await second
  assert.deepEqual(counts(f), [2, 2, 2, 4, 4, 1, 1, 0])
})

test('P2-D D09 图片扩展与类型冲突、空 PDF 不进入权限或上传请求', async t => {
  const f = await start(t)
  for (const [kind, file] of [
    ['picture', new File(['x'], 'wrong.txt', { type: 'image/jpeg' })],
    ['picture', new File(['x'], 'wrong.webp', { type: 'image/png' })],
    ['pdf', new File([], 'empty.pdf', { type: 'application/pdf' })]
  ]) {
    await deliver(await choose(f, kind), file)
    assert.equal(alerts(f.root).length, 1)
    assert.doesNotMatch(text(f.root), /上传到空间/)
  }
  assert.deepEqual(counts(f), [1, 1, 1, 0, 0, 0, 0, 0])
})

test('P2-D D09/D10 确认后核权中切换目标，旧核权成功无写入，新文件照常确认', async t => {
  const f = await start(t, [p, team], { uploadDocument: async () => ({ id: '729', spaceId: team.id }) }, p)
  await pick(f)
  const hold = deferred()
  f.handlers.getMySpacePermissions = () => hold.promise
  const first = submit(f)
  await flush()
  await select(f, team.id)
  f.handlers.getMySpacePermissions = async () => grants
  await pick(f, 'pdf')
  hold.resolve(grants)
  await first
  assertNoWrites(f)
  assert.match(text(f.root), /sample.pdf/)
  await submit(f)
  assert.deepEqual(receiptLinks(f), ['/space/' + team.id + '?tab=documents'])
  assert.deepEqual(counts(f).slice(5), [0, 1, 0])
})
