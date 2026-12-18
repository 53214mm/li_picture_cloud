import test from 'node:test'
import assert from 'node:assert/strict'
import * as recallGroups from '../src/utils/recallGroups.js'
const { groupByDay, countText } = recallGroups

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

test('续看的同日图片只在新段内按时间排序', () => {
  const card = (batch, hour) => ({
    batch, assetId: hour, capturedAt: Date.UTC(2026, 11, 8, hour)
  })
  const parts = recallGroups.groupByBatchAndDay([card(1, 5), card(1, 10), card(2, 1), card(2, 8)],
    { now: new Date('2026-12-09') })
  assert.deepEqual(parts.map(part => part.title), ['', '继续看 · 又找到 2 张'])
  assert.deepEqual(parts.map(part => part.groups[0].label), ['12月8日', '12月8日'])
  assert.deepEqual(parts.map(part => part.groups[0].items.map(item => item.assetId)), [[10, 5], [8, 1]])
})

test('计数文案：结果里有 PDF 时改用"条结果"，纯图片不变', () => {
  const img = { kind: 'IMAGE' }
  const pdf = { kind: 'PDF' }
  assert.equal(countText({ shown: 2, total: 2, items: [pdf, pdf] }), '共 2 条结果，已显示 2 条')
  assert.equal(countText({ shown: 3, total: 5, items: [img, pdf, img] }), '共 5 条结果，已显示 3 条')
  assert.equal(countText({ shown: 1, total: null, items: [pdf] }), '已显示 1 条结果')
  assert.equal(countText({ shown: 2, total: 2, items: [img, img] }), '共 2 张，已显示 2 张')
  assert.equal(countText({ shown: 0, total: 0, items: [] }), '')
})

test('结果为 0 时不出计数行，不论类型和总数是否已知', () => {
  assert.equal(countText({ shown: 0, total: 0, items: [] }), '')
  assert.equal(countText({ shown: 0, total: 0 }), '')
  assert.equal(countText({ shown: 0, total: null, items: [] }), '')
  assert.equal(countText({ shown: 0, total: 5, items: [] }), '')
})

test('续看的段标题：段里有 PDF 时用"条结果"', () => {
  const card = (batch, hour, kind) => ({ batch, kind, assetId: hour, capturedAt: Date.UTC(2026, 11, 8, hour) })
  const parts = recallGroups.groupByBatchAndDay(
    [card(1, 5, 'IMAGE'), card(2, 1, 'PDF'), card(2, 2, 'IMAGE'), card(3, 3, 'IMAGE')],
    { now: new Date('2026-12-09') })
  assert.deepEqual(parts.map(part => part.title), ['', '继续看 · 又找到 2 条结果', '继续看 · 又找到 1 张'])
})

test('文本文档及图文混排按条计数', () => {
  const doc = { kind: 'TEXT' }
  assert.equal(countText({ shown: 1, total: null, items: [doc] }), '已显示 1 条结果')
  assert.equal(countText({ shown: 2, total: 3, items: [{ kind: 'IMAGE' }, doc] }), '共 3 条结果，已显示 2 条')
})
