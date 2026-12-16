import test from 'node:test'
import assert from 'node:assert/strict'
import { usageCountLabel } from '../src/utils/spaceUsage.js'

test('我的空间数量包含图片和 PDF', () => {
  assert.equal(usageCountLabel('space'), '素材数量')
})

test('公共图库和全部空间按图片统计', () => {
  assert.equal(usageCountLabel('public'), '图片数量')
  assert.equal(usageCountLabel('all'), '图片数量')
})
