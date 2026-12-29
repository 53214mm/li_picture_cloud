import assert from 'node:assert/strict'
import test from 'node:test'
import { mountPage, flush } from './desktopHarness.mjs'

const root = 'D:\\示例资料'
const snapshot = { root, ready: 41, pending: 3, failed: 0, sourceStatus: 'ACTIVE' }
const source = { id: '8', status: 'ACTIVE', readyCount: 23, folderPath: root }
const device = { id: '2', name: '书房机', status: 'ACTIVE', source }
const remote = { ...device, id: '9012345678901234567', name: '旧电脑' }
const removeFolder = '移除文件夹并清除记录'
const confirmFolder = '确认移除文件夹'
const confirmDevice = '确认移除设备'
const response = (...items) => ({ status: 200, data: { code: 0, data: items } })

async function devices(t, { item = remote, local = false, status = null, get, del, handle } = {}) {
  let reads = 0
  const writes = []
  const page = await mountPage(t, {
    key: 'devices', browser: !local, source: status, handle,
    respond(config) {
      if (config.method === 'get') return get ? get(++reads) : response(item)
      writes.push(config.url)
      return del ? del() : { status: 204, data: '' }
    }
  })
  const open = () => page.click('移除设备 ' + item.name)
  return { ...page, open, writes }
}

test('folder removal uses the platform count and the complete local root, cancelling does not write', async t => {
  const page = await mountPage(t, { source: snapshot, respond: () => response(device) })
  await page.click(removeFolder)
  for (const part of [root, '当前已整理 23 张', '未完成的整理任务也会停止', '本机原文件保留',
    '平台删除识别文字、描述和检索记录', '收藏和备注', '备份从创建时起按保留期过期。'])
    assert.ok(page.root.content.includes(part), part)
  assert.doesNotMatch(page.root.content, /影响 41 张|30 天/)
  assert.ok(page.find(confirmFolder))
  await page.click('取消')
  assert.deepEqual(page.requests, ['get'])
  assert.deepEqual(page.messages, ['hello'])
  assert.ok(page.find(removeFolder))
})

test('folder removal clears the source immediately but not the binding or the original file', async t => {
  let removed = false
  const page = await mountPage(t, {
    source: snapshot,
    respond: () => response({ ...device, source: removed ? null : source }),
    handle(type, payload) {
      assert.deepEqual(payload, {})
      if (type === 'removeSource') removed = true
      return { data: {} }
    }
  })
  const epoch = page.link.previewEpoch
  await page.click(removeFolder)
  await page.click(confirmFolder)
  await flush()
  assert.deepEqual(page.messages, ['hello', 'removeSource'])
  assert.ok(page.link.previewEpoch > epoch)
  assert.equal(page.link.status, null)
  assert.equal(page.link.paired, true)
  assert.ok(page.find('选择文件夹'))
  assert.ok(!page.root.content.includes(root))
  assert.deepEqual(page.requests, ['get', 'get', 'get'])
})

for (const missing of [null, { ...source, readyCount: null }, { ...source, folderPath: '别处' },
  { ...source, id: undefined }, { ...source, folderPath: null }]) {
  test('unknown or mismatched folder never enables removal ' + JSON.stringify([missing?.id, missing?.readyCount, !!missing?.folderPath, missing?.folderPath === root]), async t => {
    const page = await mountPage(t, { source: snapshot, respond: () => response({ ...device, source: missing }) })
    await page.click(removeFolder)
    assert.match(page.root.content, /影响张数待核对/)
    assert.doesNotMatch(page.root.content, /影响 0 张|没有已授权的文件夹/)
    await page.click('重新核对')
    assert.ok(!page.find(confirmFolder))
    assert.deepEqual(page.requests, ['get', 'get'])
    assert.deepEqual(page.messages, ['hello'])
  })
}

test('changed folder id or count during confirmation needs fresh consent, even at the same path', async t => {
  let live = source
  const page = await mountPage(t, { source: snapshot, respond: () => response({ ...device, source: live }) })
  await page.click(removeFolder)
  live = { ...source, id: '9' }
  await page.click(confirmFolder)
  assert.ok(!page.find(confirmFolder))
  await page.click('重新核对')
  live = { ...live, readyCount: 22 }
  await page.click(confirmFolder)
  assert.ok(!page.find(confirmFolder))
  await page.click('重新核对')
  assert.match(page.root.content, /当前已整理 22 张/)
  assert.deepEqual(page.messages, ['hello'])
})

for (const stillThere of [true, false]) {
  test('uncertain folder removal verifies both sides once, still present ' + stillThere, async t => {
    let sent = false
    const page = await mountPage(t, {
      source: snapshot,
      respond: () => response({ ...device, source: !sent || stillThere ? source : null }),
      handle(type) {
        if (type === 'removeSource') {
          sent = true
          return { error: 'TIMEOUT' }
        }
        return { data: {} }
      }
    })
    await page.click(removeFolder)
    await page.click(confirmFolder)
    await flush()
    assert.deepEqual(page.messages, ['hello', 'removeSource', 'recheck'])
    assert.equal(!!page.find(confirmFolder), stillThere)
    assert.equal(!!page.find('选择文件夹'), !stillThere)
    if (stillThere) assert.match(page.root.content, /仍在/)
  })
}

test('removed device is never a folder fallback; a definite rejection keeps the folder dialog', async t => {
  const page = await mountPage(t, { source: snapshot, respond: () => response(device), handle: () => ({ error: 'FORBIDDEN' }) })
  await page.click(removeFolder)
  await page.click(confirmFolder)
  assert.match(page.root.content, /这次没能移除，授权仍在。/)
  assert.ok(page.find(confirmFolder))
  assert.deepEqual(page.messages, ['hello', 'removeSource'])
})

test('remote removal re-reads on open and submit and deletes only the exact id once', async t => {
  const waiting = Promise.withResolvers()
  const page = await devices(t, { del: () => waiting.promise })
  await page.open()
  assert.match(page.root.content, /设备离线时，重连后才会清除本机预览/)
  assert.match(page.root.content, /当前已整理 23 张/)
  assert.ok(!page.root.content.includes(root))
  const send = page.find(confirmDevice).props.onClick
  send()
  send()
  await flush()
  assert.deepEqual(page.requests, ['get', 'get', 'get', 'delete'])
  assert.deepEqual(page.writes, ['/devices/' + remote.id])
  waiting.resolve({ status: 204, data: '' })
  await flush()
  assert.ok(!page.find('移除设备 旧电脑'))
  assert.match(page.root.content, /还没有绑定的设备/)
  assert.deepEqual(page.messages, [])
})

test('explicitly empty device requires two new empty reads, shows no invented zero', async t => {
  const empty = { ...remote, source: null }
  const page = await devices(t, { item: empty })
  await page.open()
  assert.match(page.root.content, /这台设备没有已授权的文件夹/)
  assert.doesNotMatch(page.root.content, /影响 0 张/)
  await page.click(confirmDevice)
  assert.deepEqual(page.requests, ['get', 'get', 'get', 'delete'])
  assert.equal(page.writes.length, 1)
  assert.deepEqual(page.messages, [])
})

test('local authorised state contradicting an empty server row prevents device removal', async t => {
  const page = await devices(t, { item: { ...device, source: null }, local: true, status: snapshot })
  await page.open()
  assert.match(page.root.content, /影响张数待核对/)
  assert.ok(!page.find(confirmDevice))
  assert.deepEqual(page.writes, [])
})

for (const [name, item] of Object.entries({
  'new grant': remote,
  'missing source field': { ...remote, source: undefined },
  inactive: { ...remote, source: null, status: 'REVOKED' },
  'missing count': { ...remote, source: { ...source, readyCount: null } },
  'different device': { ...remote, id: '101' }
})) {
  test('a final read cannot silently remove an empty device after ' + name, async t => {
    const empty = { ...remote, source: null }
    const page = await devices(t, { item: empty, get: n => response(n < 3 ? empty : item) })
    await page.open()
    assert.ok(page.find(confirmDevice))
    await page.click(confirmDevice)
    assert.ok(!page.find(confirmDevice))
    assert.deepEqual(page.writes, [])
  })
}

test('source with unknown count offers a fresh lookup, genuine zero is a count', async t => {
  let count = null
  const page = await devices(t, { get: () => response({ ...remote, source: { ...source, readyCount: count } }) })
  await page.open()
  assert.ok(!page.find(confirmDevice))
  assert.match(page.root.content, /影响张数待核对/)
  count = 0
  await page.click('重新核对')
  assert.match(page.root.content, /当前已整理 0 张/)
  await page.click(confirmDevice)
  assert.equal(page.writes.length, 1)
})

test('source or count changing on final read does not remove a populated device', async t => {
  let live = remote
  const page = await devices(t, { get: () => response(live) })
  await page.open()
  for (const updated of [{ ...source, id: '9' }, { ...source, id: '9', readyCount: 22 }, null]) {
    live = { ...remote, source: updated }
    await page.click(confirmDevice)
    assert.ok(!page.find(confirmDevice))
    assert.deepEqual(page.writes, [])
    await page.click('重新核对')
  }
  assert.match(page.root.content, /这台设备没有已授权的文件夹/)
})

test('missing or changed account closes confirmation before an in-flight final read returns', async t => {
  const last = Promise.withResolvers()
  const page = await devices(t, { get: n => n === 3 ? last.promise : response(remote) })
  await page.open()
  await page.click(confirmDevice)
  page.user.currentUser = { id: '1', userName: '同号重登' }
  last.resolve(response(remote))
  await flush()
  assert.ok(!page.find(confirmDevice))
  assert.equal(page.writes.length, 0)
})

test('cancel during the first read prevents it from re-opening the dialog', async t => {
  const loading = Promise.withResolvers()
  const page = await devices(t, { get: n => n === 2 ? loading.promise : response(remote) })
  await page.open()
  await page.click('取消')
  loading.resolve(response(remote))
  await flush()
  assert.ok(!page.find(confirmDevice))
  assert.equal(page.writes.length, 0)
})

for (const state of ['rejected', 'notFound', 'lostPresent', 'lostGone', 'lostAgain']) {
  test('delete response ' + state + ' never replays and checks membership as required', async t => {
    let sent = false
    const page = await devices(t, {
      get() {
        if (!sent) return response(remote)
        if (state === 'lostAgain') throw Error()
        return state === 'lostPresent' ? response(remote) : response()
      },
      del() {
        sent = true
        if (state === 'rejected') throw { response: { status: 403 } }
        if (state === 'notFound') throw { response: { status: 404 } }
        throw Error()
      }
    })
    await page.open()
    await page.click(confirmDevice)
    await flush()
    assert.equal(page.writes.length, 1)
    assert.equal(page.requests.filter(x => x === 'get').length, state === 'rejected' ? 3 : 4)
    assert.equal(!!page.find(confirmDevice), ['rejected', 'lostPresent'].includes(state))
    if (state === 'lostAgain') assert.ok(page.find('重新核对'))
    if (state === 'rejected') assert.match(page.root.content, /这次没能移除，授权仍在。/)
    if (['notFound', 'lostGone'].includes(state)) assert.ok(!page.find('移除设备 旧电脑'))
    assert.deepEqual(page.messages, [])
  })
}

test('replacement before Vue mounts the dialog cannot attach the old approval to the new path', async t => {
  const newer = 'D:\\新目录'
  const page = await mountPage(t, { source: snapshot,
    respond: () => response({ ...device, source: { ...source, folderPath: newer } }) })
  page.find(removeFolder).props.onClick()
  page.push('statusChanged', { ...snapshot, root: newer })
  await flush()
  assert.ok(!page.find(confirmFolder))
  assert.ok(!page.root.content.includes(root))
  assert.ok(page.root.content.includes(newer))
  assert.deepEqual(page.messages, ['hello'])
})

test('a local source without a readable root still contradicts an empty device row', async t => {
  const page = await devices(t, { item: { ...device, source: null }, local: true,
    status: { ...snapshot, root: null, sourceStatus: 'UNAVAILABLE' } })
  await page.open()
  assert.ok(!page.find(confirmDevice))
  assert.match(page.root.content, /影响张数待核对/)
  assert.equal(page.writes.length, 0)
})

test('a folder status change during a sent device delete still requires a device recheck', async t => {
  const waiting = Promise.withResolvers()
  const page = await devices(t, { item: device, local: true, status: snapshot, del: () => waiting.promise })
  await page.open()
  await page.click(confirmDevice)
  assert.equal(page.writes.length, 1)
  page.push('statusChanged', {})
  await flush()
  waiting.resolve({ status: 204, data: '' })
  await flush()
  assert.deepEqual(page.messages, ['hello', 'recheck'])
  assert.equal(page.link.revoking, true)
  assert.ok(!page.find('移除设备 书房机'))
})

test('HTTP 408 during deletion is uncertain and never replayed', async t => {
  let removed = false
  const page = await devices(t, { get: () => removed ? response() : response(remote),
    del: () => { removed = true; throw { response: { status: 408 } } } })
  await page.open()
  await page.find(confirmDevice).props.onClick()
  await flush()
  assert.equal(page.writes.length, 1)
  assert.equal(page.requests.filter(x => x === 'get').length, 4)
  assert.ok(!page.find('移除设备 旧电脑'))
})

const withCount = readyCount => ({ ...remote, source: { ...source, readyCount } })
const unverified = '暂时无法核实授权或影响张数，请重新核对。'
const changed = '授权或影响张数已变化，请重新核对后再确认。'

test('empty device confirmation describes unbinding the named device only', async t => {
  const page = await devices(t, { item: { ...remote, source: null } })
  await page.open()
  for (const text of ['移除设备？', '这台设备没有已授权的文件夹', '将解除『旧电脑』与当前账号的绑定',
    '本机原文件保留', '其他设备和独立上传的云副本不受影响', '设备离线时，重连后才会清除本机预览'])
    assert.ok(page.root.content.includes(text), text)
  assert.doesNotMatch(page.root.content, /该来源|清除记录|平台删除|收藏|备注|备份|影响 0 张|未完成的整理/)
  await page.click('取消')
  assert.deepEqual(page.writes, [])
})

test('a real source with zero ready images still discloses all deletion effects', async t => {
  const page = await devices(t, { item: withCount(0) })
  await page.open()
  for (const text of ['移除设备并清除记录？', '当前已整理 0 张', '未完成的整理任务也会停止',
    '平台删除识别文字、描述和检索记录', '收藏和备注', '备份从创建时起按保留期过期。'])
    assert.ok(page.root.content.includes(text), text)
  assert.doesNotMatch(page.root.content, /没有已授权的文件夹/)
  await page.click('取消')
  assert.deepEqual(page.writes, [])
})

for (const [name, last, updated] of [
  ['read failure', () => Promise.reject(new Error('offline'))],
  ['missing count', () => response(withCount(null))],
  ['missing source field', () => response({ ...remote, source: undefined })],
  ['source id replaced', () => response({ ...remote, source: { ...source, id: '18', readyCount: 34 } }), true],
  ['count 34 to 35', () => response(liveDevice(35, 'UNAVAILABLE')), true]
]) {
  test('final verification distinguishes ' + name + ' and demands a second confirmation', async t => {
    const page = await devices(t, { get: n => n === 3 ? last() : response(withCount(n > 3 ? 35 : 34)) })
    await page.open()
    assert.match(page.root.content, /当前已整理 34 张/)
    await page.find(confirmDevice).props.onClick()
    await flush()
    assert.ok(page.root.content.includes(updated ? changed : unverified), page.root.content)
    assert.ok(!page.root.content.includes(updated ? unverified : changed))
    assert.ok(!page.find(confirmDevice))
    assert.deepEqual(page.writes, [])
    await page.click('重新核对')
    assert.match(page.root.content, /当前已整理 35 张/)
    assert.deepEqual(page.writes, [])
    await page.click(confirmDevice)
    assert.deepEqual(page.writes, ['/devices/' + remote.id])
  })
}

test('an unavailable folder count at final check does not imply a change or remove anything', async t => {
  let reads = 0
  const page = await mountPage(t, {
    source: snapshot, respond: () => response(++reads === 2 ? { ...device, source: { ...source, readyCount: null } } : device)
  })
  await page.click(removeFolder)
  await page.click(confirmFolder)
  assert.ok(page.root.content.includes(unverified))
  assert.ok(!page.find(confirmFolder))
  await page.click('重新核对')
  assert.ok(page.find(confirmFolder))
  assert.deepEqual(page.messages, ['hello'])
})

test('an unknown list count becoming known on opening is not evidence of a change', async t => {
  const page = await devices(t, { get: n => response(withCount(n === 1 ? null : 34)) })
  await page.open()
  assert.ok(!page.root.content.includes(changed))
  assert.deepEqual(page.writes, [])
})

test('device removed elsewhere must disappear while viewing its list', async t => {
  let gone = false
  const page = await devices(t, { item: device, local: true, status: snapshot, get: () => gone ? response() : response(device) })
  await page.open()
  gone = true
  Object.assign(page.hello, { deviceId: null, boundUserId: null, source: null })
  page.push('deviceRevoked')
  await flush()
  assert.ok(!page.find('移除设备 书房机'))
  assert.ok(!page.find(confirmDevice))
  assert.deepEqual(page.writes, [])
})

test('local device deletion locks previews immediately, a recheck receipt is not revocation', async t => {
  const page = await devices(t, { item: device, local: true, status: snapshot })
  const epoch = page.link.previewEpoch
  await page.open()
  await page.click(confirmDevice)
  await flush()
  assert.equal(page.writes.length, 1)
  assert.ok(page.link.previewEpoch > epoch)
  assert.equal(page.link.status, null)
  assert.equal(page.link.revoking, true)
  assert.deepEqual(page.messages, ['hello', 'recheck'])
  assert.ok(!page.find('移除设备 书房机'))
  Object.assign(page.hello, { deviceId: null, boundUserId: null, source: null })
  page.push('deviceRevoked')
  await flush()
  assert.equal(page.link.revoking, false)
})

for (const [name, body] of [
  ['empty', ''], ['html', '<html></html>'], ['wrong message', { code: 40400, message: 'NOT_READY' }],
  ['wrong code', { code: 0, message: 'NOT_FOUND' }], ['status 200 envelope', { code: 0 }]
]) {
  test('unproven delete response ' + name + ' never revokes a still active device', async t => {
    const page = await devices(t, { item: device, local: true, status: snapshot, del() {
      if (name === 'status 200 envelope') return { status: 200, data: body }
      throw { response: { status: 404, data: body } }
    } })
    const before = page.link.resultsEpoch.value
    await page.open()
    await page.find(confirmDevice).props.onClick()
    await flush()
    assert.ok(page.find('移除设备 书房机'))
    assert.equal(page.writes.length, 1)
    assert.equal(page.requests.filter(x => x === 'get').length, 4)
    assert.equal(page.link.paired, true)
    assert.equal(page.link.revoking, false)
    assert.equal(page.link.resultsEpoch.value, before)
    assert.deepEqual(page.messages, ['hello', 'recheck'])
    assert.doesNotMatch(page.root.content, /已移除设备/)
  })
}

test('a disabled DELETE and a disabled verification GET leave only the recheck action', async t => {
  let sent = false
  const disabled = { response: { status: 404, data: '' } }
  const page = await devices(t, { get() { if (sent) throw disabled; return response(remote) },
    del() { sent = true; throw disabled } })
  await page.open()
  await page.find(confirmDevice).props.onClick()
  await flush()
  assert.doesNotMatch(page.root.content, /已移除设备/)
  assert.ok(page.find('重新核对'))
  assert.ok(!page.find(confirmDevice))
  assert.equal(page.writes.length, 1)
  assert.deepEqual(page.messages, [])
})

test('a business NOT_FOUND is definite, always refreshes and never sends a second delete', async t => {
  const page = await devices(t, {
    get: n => n <= 3 ? response(remote) : response(),
    del() { throw { response: { status: 404, data: { code: 40400, message: 'NOT_FOUND' } } } }
  })
  await page.open()
  await page.find(confirmDevice).props.onClick()
  await flush()
  assert.match(page.root.content, /已移除设备/)
  assert.equal(page.writes.length, 1)
  assert.equal(page.requests.filter(x => x === 'get').length, 4)
  assert.ok(!page.find('移除设备 旧电脑'))
})

test('a missing list status needs another check before offering the same count', async t => {
  const page = await devices(t, { get: n => response(liveDevice(34, n === 1 ? 'UNKNOWN' : 'ACTIVE')) })
  await page.open()
  assert.ok(!page.find(confirmDevice))
  await page.click('重新核对')
  assert.ok(page.find(confirmDevice))
  assert.deepEqual(page.writes, [])
})

const liveDevice = (n, status = 'ACTIVE', row = remote) =>
  ({ ...row, source: { ...source, readyCount: n, status } })

test('continuous growth from list to first and final verification needs one explicit confirmation', async t => {
  const page = await devices(t, { get: n => response(liveDevice(32 + n)) })
  await page.open()
  assert.match(page.root.content, /当前已整理 34 张。移除前张数可能增加，届时会清除该来源的全部整理记录。/)
  assert.deepEqual(page.writes, [])
  await page.click(confirmDevice)
  assert.deepEqual(page.writes, ['/devices/' + remote.id])
})

test('an active folder can grow between confirmation and writing', async t => {
  let n = 33
  const page = await mountPage(t, {
    source: snapshot, respond: () => response(liveDevice(++n, 'ACTIVE', device)),
    handle(type) { if (type === 'removeSource') return {} }
  })
  await page.click(removeFolder)
  assert.match(page.root.content, /当前已整理 34 张。移除前张数可能增加/)
  await page.click(confirmFolder)
  assert.deepEqual(page.messages, ['hello', 'removeSource'])
})

for (const phase of ['open', 'confirm']) {
  for (const [why, before, after] of [
    ['decrease', liveDevice(34), liveDevice(33)],
    ['was offline', liveDevice(34, 'UNAVAILABLE'), liveDevice(35)],
    ['now paused', liveDevice(34), liveDevice(35, 'PAUSED')],
    ['unverified', liveDevice(34, phase === 'open' ? 'UNKNOWN' : 'ACTIVE'), liveDevice(35, phase === 'open' ? 'ACTIVE' : 'UNKNOWN')],
    ['unreadable', liveDevice(34), liveDevice(-1)],
    ['replaced', liveDevice(34), { ...remote, source: { ...source, id: '11', readyCount: 35 } }]
  ]) {
    test('growth exception rejected on ' + phase + ': ' + why, async t => {
      const page = await devices(t, { get: n => response(n <= (phase === 'open' ? 1 : 2) ? before : after) })
      await page.open()
      if (phase === 'confirm') await page.click(confirmDevice)
      assert.ok(!page.find(confirmDevice))
      assert.ok(page.find('重新核对'))
      assert.deepEqual(page.writes, [])
    })
  }
  for (const status of ['PAUSED', 'UNAVAILABLE']) {
    test('local ' + status + ' blocks server growth on ' + phase, async t => {
      const page = await devices(t, {
        item: device, local: true, status: { ...snapshot, sourceStatus: status },
        get: n => response(liveDevice(n <= (phase === 'open' ? 1 : 2) ? 34 : 35, 'ACTIVE', device))
      })
      await page.open()
      assert.doesNotMatch(page.root.content, /移除前张数可能增加/)
      if (phase === 'confirm') await page.click(confirmDevice)
      assert.ok(!page.find(confirmDevice))
      assert.deepEqual(page.writes, [])
    })
  }
}

for (const phase of ['open', 'check', 'confirm']) {
  for (const local of [false, true]) {
    for (const result of ['missing', 'revoked']) {
      test([phase, local ? 'local' : 'other', result, 'retires only the target without deleting'].join(' '), async t => {
        const item = local ? device : remote
        const keep = { ...remote, id: '3', name: '另一台电脑', source: null }
        const page = await devices(t, {
          item, local, status: local ? snapshot : null,
          get: n => {
            if (n === 1 || (n === 2 && phase === 'confirm')) return response(item)
            if (n === 2 && phase === 'check') throw new Error('unavailable')
            return result === 'missing' ? response(keep) : response({ ...item, status: 'REVOKED' }, keep)
          }
        })
        await page.open()
        if (phase === 'check') await page.click('重新核对')
        if (phase === 'confirm') await page.click(confirmDevice)
        assert.ok(!page.find('取消'))
        assert.ok(!page.find('移除设备 ' + item.name))
        assert.ok(page.find('移除设备 ' + keep.name))
        assert.ok(page.root.content.includes('设备『' + item.name + '』已移除。'))
        assert.deepEqual(page.writes, [])
        assert.deepEqual(page.messages, local ? ['hello', 'recheck'] : [])
      })
    }
  }
}

for (const [label, payload] of [
  ['incomplete list', { items: [], hasMore: true }],
  ['conflicting target', [remote, { ...remote, status: 'REVOKED' }]],
  ['duplicate elsewhere', [device, device]],
  ['unknown status', [{ ...device, status: 'UNKNOWN' }]]
]) {
  test(label + ' cannot prove a target is gone', async t => {
    const page = await devices(t, { get: n => n === 1 ? response(remote) : { status: 200, data: { code: 0, data: payload } } })
    await page.open()
    assert.ok(page.find('重新核对'))
    assert.doesNotMatch(page.root.content, /已移除/)
    assert.deepEqual(page.writes, [])
  })
}
