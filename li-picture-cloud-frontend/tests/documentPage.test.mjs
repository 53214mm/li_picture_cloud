import test from 'node:test'
import assert from 'node:assert/strict'
import { clampPage, pageLink, pdfStatusLabel, pdfStatusTitle } from '../src/utils/documentPage.js'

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

test('仅在可找回的页数少于总页数时显示进度，兼容缺少页数的接口', () => {
  assert.equal(pdfStatusLabel('READY', 4, 5), '可找回（4/5 页）')
  assert.equal(pdfStatusLabel('READY', 5, 5), '可找回')
  assert.equal(pdfStatusLabel('READY', null, 5), '可找回')
  assert.equal(pdfStatusLabel('READY', undefined, 5), '可找回')
  assert.equal(pdfStatusLabel('PROCESSING', 2, 3), '整理中')
  assert.equal(pdfStatusLabel('FAILED', 0, 3), '整理失败')
  assert.equal(pdfStatusLabel(null, 0, 3), '未整理')
})

test('部分成功的文档提示缺失页数，未完成、完整和页数未知时不提示', () => {
  assert.equal(pdfStatusTitle('READY', 4, 5), '有 1 页没能识别，按这些页的内容可能找不到')
  assert.equal(pdfStatusTitle('READY', 2, 5), '有 3 页没能识别，按这些页的内容可能找不到')
  assert.equal(pdfStatusTitle('READY', 5, 5), undefined)
  assert.equal(pdfStatusTitle('READY', null, 5), undefined)
  assert.equal(pdfStatusTitle('PROCESSING', 1, 3), undefined)
  assert.equal(pdfStatusTitle('FAILED', 0, 3), undefined)
})
