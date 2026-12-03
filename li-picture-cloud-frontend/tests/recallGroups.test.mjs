import test from 'node:test'
import assert from 'node:assert/strict'
import { groupByDay, countText } from '../src/utils/recallGroups.js'

test('按上海时区的日期从近到远分组，组内也从近到远', () => {
  const items = [
    { assetId: 1, capturedAt: '2026-11-26T02:00:00Z' },
    { assetId: 2, capturedAt: '2026-11-27T15:30:00Z' },   // 上海时间 11-27 23:30
    { assetId: 3, capturedAt: '2026-11-26T09:00:00Z' },
    { assetId: 4, capturedAt: '2026-11-27T16:30:00Z' }    // 上海时间 11-28 00:30
  ]
  const groups = groupByDay(items, { now: new Date('2026-12-02T04:00:00Z') })
  assert.deepEqual(groups.map(g => g.label), ['11月28日', '11月27日', '11月26日'])
  assert.deepEqual(groups.at(-1).items.map(i => i.assetId), [3, 1])
})

test('跨年时标签带年份', () => {
  const groups = groupByDay([{ assetId: 1, capturedAt: '2025-12-30T04:00:00Z' }], { now: new Date('2026-12-02T04:00:00Z') })
  assert.equal(groups[0].label, '2025年12月30日')
})

test('计数文案：总数确定前只显示已显示数', () => {
  assert.equal(countText({ shown: 12, total: null }), '已显示 12 张')
  assert.equal(countText({ shown: 12, total: 26 }), '共 26 张，已显示 12 张')
})

test('毫秒时间戳和 ISO 使用同一上海自然日', () => {
  const groups = groupByDay([{ assetId: 1, capturedAt: Date.parse('2026-11-27T16:30:00Z') },
    { assetId: 2, capturedAt: '2026-11-28T00:00:00Z' }], { now: new Date('2026-12-03') })
  assert.deepEqual(groups.map(g => g.label), ['11月28日'])
  assert.deepEqual(groups[0].items.map(i => i.assetId), [2,1])
})
