import test from 'node:test'
import assert from 'node:assert/strict'
import { clampPage, pageLink, pdfStatusLabel } from '../src/utils/documentPage.js'

test('页码截到 1..总页数，非法值回到第 1 页', () => {
  assert.equal(clampPage('4', 7), 4)
  assert.equal(clampPage('0', 7), 1)
  assert.equal(clampPage('99', 7), 7)
  assert.equal(clampPage('abc', 7), 1)
  assert.equal(clampPage('2.5', 7), 1)
  assert.equal(clampPage(undefined, 7), 1)
  assert.equal(clampPage('3', 0), 1)
})

test('命中页链接带上文档编号和页码', () => {
  assert.deepEqual(pageLink(123, 4), { path: '/document/123', query: { page: '4' } })
})

test('文档状态文案', () => {
  assert.equal(pdfStatusLabel('PROCESSING'), '整理中')
  assert.equal(pdfStatusLabel('READY'), '可找回')
  assert.equal(pdfStatusLabel('FAILED'), '整理失败')
  assert.equal(pdfStatusLabel(null), '未整理')
})
