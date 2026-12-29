import test from 'node:test'
import assert from 'node:assert/strict'
import { effectScope, shallowReactive } from 'vue'
import { folderStage, estimates, useFolderSetup } from '../src/desktop/folders/setup.js'

const choice = { path: '示例路径', imageCount: 1000, estSeconds: 7000, estCost: 1.2, capped: false }
const device = { id: '2', status: 'ACTIVE', name: '测试机', source: null }
const active = { ...device, source: { id: '3', readyCount: 0 } }
const flush = async () => { await Promise.resolve(); await Promise.resolve() }

test('recognizes all five stages and never offers selection on an unresolved device', () => {
  const link = { ready: true, paired: false }
  assert.equal(folderStage(link), 'bind')
  link.paired = true
  for (const value of [null, active, undefined]) assert.equal(folderStage(link, value), 'checking')
  assert.equal(folderStage(link, device), 'choose')
  assert.equal(folderStage(link, device, choice), 'confirm')
  link.status = { sourceStatus: 'ACTIVE' }
  assert.equal(folderStage(link, active, choice), 'progress')
})

test('estimates use the host figures, distinguish missing from zero and mark all capped values', () => {
  assert.deepEqual(estimates(choice), { count: '1,000 张', duration: '约 1 小时 57 分', cost: '约 ¥1.20', complete: true })
  assert.deepEqual(estimates({}), { count: '待统计', duration: '待估算', cost: '待估算', complete: false })
  assert.deepEqual(estimates({ imageCount: 0, estSeconds: 0, estCost: 0 }),
    { count: '0 张', duration: '约 0 分钟', cost: '约 ¥0.00', complete: true })
  assert.deepEqual(estimates({ imageCount: 200000, estSeconds: 1400000, estCost: 240, capped: true }),
    { count: '至少 20 万张', duration: '至少 388 小时 53 分', cost: '至少 ¥240.00', complete: true })
})

async function setup(t, opts = {}) {
  const sent = []
  const current = opts.current || [device]
  const link = shallowReactive({
    ready: true, paired: true, identity: Symbol(), deviceId: '2', deviceName: '测试机', status: null, notice: '',
    async request(type, payload) {
      sent.push({ type, payload })
      if (type === 'pickFolder') return opts.pick ? opts.pick() : choice
      if (type === 'enableSource') return opts.enable ? opts.enable() : { sourceId: '3' }
      return {}
    },
    async refresh() { sent.push({ type: 'hello' }) }
  })
  const scope = effectScope()
  const form = scope.run(() => useFolderSetup(link, async () => {
    sent.push({ type: 'devices' })
    return opts.list ? opts.list() : current
  }))
  t.after(() => scope.stop())
  await flush()
  return { form, link, sent, current, scope }
}

test('a positive image count below the host rounding precision never looks free', () => {
  for (const imageCount of [1, 2, 3, 4]) {
    assert.equal(estimates({ ...choice, imageCount, estCost: 0 }).cost, '预计不足 ¥0.01')
  }
})

test('cancelling consent sends absolutely no messages, resets autostart and discards the path', async t => {
  const { form, sent } = await setup(t)
  await form.pick()
  assert.equal(form.stage, 'confirm')
  assert.equal(form.autostart, true)
  form.autostart = false
  const before = sent.length
  form.cancel()
  await form.enable()
  assert.equal(sent.length, before)
  assert.equal(form.stage, 'choose')
  assert.equal(form.estimate, null)
  await form.pick()
  assert.equal(form.autostart, true)
})

test('a dismissed native picker and incomplete estimates never lead to authorization', async t => {
  for (const value of [{ cancelled: true }, { path: 'sample' }]) {
    const { form, sent } = await setup(t, { pick: () => value })
    await form.pick()
    await form.enable()
    assert.equal(form.stage, value.path ? 'confirm' : 'choose')
    assert.equal(sent.length, 2)
  }
})

test('only one chooser and one approval in flight, exact path and both checkbox choices', async t => {
  for (const value of [true, false]) {
    const { form, sent, current, link } = await setup(t)
    await Promise.all([form.pick(), form.pick()])
    form.autostart = value
    current[0] = active
    await Promise.all([form.enable(), form.enable()])
    assert.deepEqual(sent.filter(s => s.type === 'pickFolder').length, 1)
    assert.deepEqual(sent.filter(s => s.type === 'enableSource'),
      [{ type: 'enableSource', payload: { path: choice.path, autostart: value } }])
    assert.equal(form.stage, 'checking')
    link.status = { sourceStatus: 'ACTIVE' }
    assert.equal(form.stage, 'progress')
  }
})

test('AUTOSTART_FAILED is a partial success, not an invitation to enable twice', async t => {
  const { form, link, sent, current } = await setup(t, { enable: () => Promise.reject({ code: 'AUTOSTART_FAILED' }) })
  await form.pick()
  current[0] = active
  await form.enable()
  assert.equal(form.stage, 'checking')
  link.status = { sourceStatus: 'ACTIVE' }
  assert.equal(form.stage, 'progress')
  assert.equal(link.notice, '已开启整理，但没能设置自动启动，可在托盘菜单里重试。')
  assert.equal(sent.filter(s => s.type === 'enableSource').length, 1)
})

test('a lost response asks for verification first without retrying, even when recheck fails', async t => {
  for (const code of ['TIMEOUT', 'INTERNAL', 'INVALID_RESPONSE', 'REQUEST_FAILED']) {
    const { form, link, sent } = await setup(t, { enable: () => Promise.reject({ code }) })
    await form.pick()
    const request = link.request
    link.request = async type => {
      const result = await request(type)
      if (type === 'recheck' && code === 'TIMEOUT') throw Error()
      return result
    }
    await form.enable()
    assert.equal(sent[3].type, 'recheck')
    assert.equal(form.estimate, null)
    await form.enable()
    assert.equal(sent.filter(s => s.type === 'enableSource').length, 1)
  }
})

test('confirmed enable cannot reopen the chooser during a stale device read', async t => {
  const { form, link } = await setup(t)
  await form.pick()
  await form.enable()
  assert.equal(form.stage, 'checking')
  link.status = { sourceStatus: 'ACTIVE' }
  assert.equal(form.stage, 'progress')
})

test('an uncertain write switches to the verified state, not a permanent pending notice', async t => {
  const { form, link } = await setup(t, { enable: () => Promise.reject({ code: 'TIMEOUT' }) })
  await form.pick()
  await form.enable()
  link.status = { sourceStatus: 'ACTIVE' }
  assert.equal(form.stage, 'progress')
  assert.doesNotMatch(link.notice, /正在核实/)
})

test('a late directory, lost access or unmount clears user data and cannot authorize', async t => {
  for (const change of [({ link }) => { link.identity = Symbol() }, ({ scope }) => scope.stop(),
    ({ link }) => { link.status = { sourceStatus: 'PAUSED' } }]) {
    const picker = Promise.withResolvers()
    const context = await setup(t, { pick: () => picker.promise })
    const task = context.form.pick()
    change(context)
    picker.resolve(choice)
    await task
    assert.equal(context.form.estimate, null)
    await context.form.enable()
    assert.ok(!context.sent.some(s => s.type === 'enableSource'))
  }
})

test('device lookup failing or a server-only source never implies there is an empty slot', async t => {
  for (const value of [[active], [], [{ ...device, status: 'REVOKED' }], null]) {
    const { form, sent } = await setup(t, { list: () => value ?? Promise.reject({ status: 404 }) })
    assert.equal(form.stage, 'checking')
    await form.pick()
    assert.equal(sent.length, 1)
  }
})
