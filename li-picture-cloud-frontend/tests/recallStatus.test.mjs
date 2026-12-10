import { readFileSync } from 'node:fs'
import { URL } from 'node:url'
import test from 'node:test'
import assert from 'node:assert/strict'
import { recallStatusView } from '../src/utils/recallStatus.js'

test('三种状态各有文案，失败时可以重试', () => {
  assert.deepEqual(recallStatusView('PROCESSING'), { label: '整理中', tone: 'pending', canRetry: false })
  assert.deepEqual(recallStatusView('READY'), { label: '可查', tone: 'ok', canRetry: false })
  assert.deepEqual(recallStatusView('FAILED'), { label: '整理失败', tone: 'error', canRetry: true })
})

test('没有状态（公共图库或找图未开启）时不显示', () => {
  assert.equal(recallStatusView(null), null)
  assert.equal(recallStatusView(undefined), null)
  assert.equal(recallStatusView('UNKNOWN'), null)
})

test('卡片遮罩上的重试按钮用浅色实心底，任何图片上都看得清', () => {
  const source = readFileSync(new URL('../src/components/PictureList.vue', import.meta.url), 'utf8')
  assert.match(source, /\.recall-status \.btn\s*\{[^}]*background:\s*var\(--white\)[^}]*color:\s*var\(--black\)/)
  assert.match(source, /\.recall-status \.btn:hover\s*\{/)
  assert.match(source, /\.recall-status \.btn:focus-visible\s*\{[^}]*outline/)
})
