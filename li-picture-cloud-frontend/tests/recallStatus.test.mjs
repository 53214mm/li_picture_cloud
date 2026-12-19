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

import { RECALL_POLL_LIMIT_MS, nextRecallPoll } from '../src/utils/recallStatus.js'

test('有整理中的图片时继续刷新，最多 10 分钟', () => {
  const now = 1_000_000
  assert.equal(nextRecallPoll([{ recallStatus: 'READY' }], 0, now), 0)
  assert.equal(nextRecallPoll([], 0, now), 0)
  assert.equal(nextRecallPoll([{ recallStatus: 'PROCESSING' }], 0, now), now + RECALL_POLL_LIMIT_MS)
  assert.equal(nextRecallPoll([{ recallStatus: 'PROCESSING' }], now + 5, now), now + 5)
  assert.equal(nextRecallPoll([{ recallStatus: 'PROCESSING' }], now, now), -1)
})

test('结束或无效记录不启动新一轮刷新', () => {
  assert.equal(nextRecallPoll([null, { recallStatus: 'FAILED' }], 42, 30), 0)
  assert.equal(nextRecallPoll([{ recallStatus: 'PROCESSING' }], 42, 43), -1)
  assert.equal(nextRecallPoll(undefined, 42, 30), 0)
})
