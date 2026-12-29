import test from 'node:test'
import assert from 'node:assert/strict'
import http from '../src/api/request.js'
import { listDevices, removeDevice, approvePairing } from '../src/desktop/devicesApi.js'

test('local confirmation can compare a root without exposing any returned path', async () => {
  const item = { id: '2', name: '示例', status: 'ACTIVE',
    source: { id: '3', status: 'ACTIVE', readyCount: 11, folderPath: 'D:/示例甲/' } }
  http.defaults.adapter = async () => ({ status: 200, data: { code: 0, data: [item, { ...item, id: '5' }] } })
  const [match, other] = await listDevices({ id: '2', root: 'D:\\示例甲' })
  assert.equal(match.source.matchesRoot, true)
  assert.equal(other.source.matchesRoot, undefined)
  assert.doesNotMatch(JSON.stringify([match, other]), /示例甲/)
  const [mismatch] = await listDevices({ id: '2', root: 'D:\\示例乙' })
  assert.equal(mismatch.source.matchesRoot, false)
  delete item.source.folderPath
  const [missing] = await listDevices({ id: '2', root: 'D:\\示例甲' })
  assert.equal(missing.source.matchesRoot, false)
})

test('maps long values without rounding ids, never retains another computer’s folder', async () => {
  http.defaults.adapter = async config => {
    assert.equal(config.url, '/devices')
    assert.equal(config.method, 'get')
    const source = { id: '4', status: 'ACTIVE', folderPath: 'private', readyCount: '11' }
    const device = { id: '991234567890123456', name: '测试', status: 'ACTIVE', lastSeenAt: null }
    return { status: 200, data: { code: 0, data: [{ ...device, source }, ...[null, '', -1, 'x', false, '0']
      .map((readyCount, i) => ({ ...device, id: i + 2, source: { ...source, readyCount } }))] } }
  }
  const list = await listDevices()
  assert.equal(list[0].id, '991234567890123456')
  assert.deepEqual(list[0].source, { id: '4', status: 'ACTIVE', readyCount: 11 })
  assert.deepEqual(list.slice(1).map(d => d.source.readyCount), [null, null, null, null, null, 0])
})

test('the existing response interceptor rejects 204; remove alone treats it as success', async () => {
  http.defaults.adapter = async config => {
    assert.equal(config.method, 'delete')
    assert.equal(config.url, '/devices/42')
    assert.equal(config.timeout, 60000)
    return { status: 204, data: '' }
  }
  await removeDevice('42')
})

test('404 and transport failure are distinguishable without retrying, even after a timeout', async () => {
  let attempts = 0
  http.defaults.adapter = async () => {
    attempts++
    if (attempts === 1) throw { response: { status: 404, data: { code: 40400 } } }
    throw Error('private')
  }
  await assert.rejects(listDevices(), { status: 404 })
  await assert.rejects(removeDevice('42'), { code: 'REQUEST_FAILED' })
  assert.equal(attempts, 2)
})

test('only valid ids and server codes form route segments; approve sends no extra information', async () => {
  let attempts = 0
  http.defaults.adapter = async config => {
    attempts++
    assert.equal(config.method, 'post')
    assert.equal(config.data, undefined)
    assert.ok(/^\/device\/pairings\/[A-Z2-9]{8}\/approve$/.test(config.url))
    return { status: 200, data: { code: 0, data: {} } }
  }
  await assert.rejects(removeDevice('../1'))
  await assert.rejects(removeDevice('9223372036854775808'))
  await assert.rejects(removeDevice(Number.MAX_SAFE_INTEGER + 1))
  await assert.rejects(approvePairing('../'))
  await approvePairing('A'.repeat(8))
  assert.equal(attempts, 1)
})
