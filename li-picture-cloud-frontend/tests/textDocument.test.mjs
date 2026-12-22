import test from 'node:test'
import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { URL } from 'node:url'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import {
  UNSUPPORTED_DOCUMENT, blockLink, checkDocumentFile, clampBlock, documentFormatOf, documentLink,
  formatLabel, hitSpans, isTextDocument, pieces, primaryBlockLink, sectionLink
} from '../src/utils/textDocument.js'

test('只按扩展名识别四种格式', () => {
  assert.equal(documentFormatOf('报告.DOCX'), 'DOCX')
  assert.equal(documentFormatOf('笔记.md'), 'MD')
  assert.equal(documentFormatOf('a.txt'), 'TXT')
  assert.equal(documentFormatOf('a.pdf'), 'PDF')
  for (const name of ['a.doc', 'a.ppt', 'a.pptx', 'a.markdown', '', undefined]) assert.equal(documentFormatOf(name), null)
})

test('上传前的提示与后端文案一致', () => {
  assert.equal(checkDocumentFile({ name: 'a.pptx', size: 1 }), UNSUPPORTED_DOCUMENT)
  assert.equal(checkDocumentFile({ name: 'a.pdf', size: 20 * 1024 * 1024 + 1 }), 'PDF 不能超过 20MB')
  assert.equal(checkDocumentFile({ name: 'a.docx', size: 20 * 1024 * 1024 + 1 }), '文件不能超过 20MB')
  assert.equal(checkDocumentFile({ name: 'a.md', size: 10 }), '')
})

test('格式名称', () => {
  assert.equal(formatLabel('DOCX'), 'Word 文档')
  assert.equal(formatLabel('MD'), 'Markdown 文档')
  assert.equal(formatLabel('TXT'), '文本文件')
  assert.equal(formatLabel('PDF'), 'PDF 文档')
  assert.equal(isTextDocument('PDF'), false)
  assert.equal(isTextDocument('TXT'), true)
  assert.equal(isTextDocument(undefined), false)
})

test('块号越界或非法时不定位', () => {
  assert.equal(clampBlock('3', 10), 3)
  assert.equal(clampBlock('0', 10), null)
  assert.equal(clampBlock('11', 10), null)
  assert.equal(clampBlock('2.5', 10), null)
  assert.equal(clampBlock('', 10), null)
  assert.equal(clampBlock(undefined, 10), null)
})

test('阅读链接只带块号和命中位置，不带查询原文；段首命中也带 at=0', () => {
  assert.deepEqual(blockLink('9', 31, 7, 6), { path: '/document/9/read', query: { block: '31', at: '7', len: '6' } })
  assert.deepEqual(blockLink('9', 31, 0, 6), { path: '/document/9/read', query: { block: '31', at: '0', len: '6' } })
  assert.deepEqual(blockLink('9', 2, -3, 6), { path: '/document/9/read', query: { block: '2', at: '-3', len: '6' } })
  assert.deepEqual(blockLink('9', 31), { path: '/document/9/read', query: { block: '31' } })
  assert.deepEqual(blockLink('9'), { path: '/document/9/read', query: {} })
  assert.deepEqual(sectionLink('9', { blockNo: 4, offset: 0, length: 0, exact: false }), { path: '/document/9/read', query: { block: '4' } })
  assert.deepEqual(primaryBlockLink({ documentId: '9', sections: [{ blockNo: 4, offset: 2, length: 4, exact: true }, { blockNo: 8 }] }),
    { path: '/document/9/read', query: { block: '4', at: '2', len: '4' } })
  assert.equal(primaryBlockLink({ documentId: '9', sections: [] }), null)
  assert.deepEqual(documentLink({ id: '9', format: 'TXT' }), { path: '/document/9/read', query: {} })
  assert.deepEqual(documentLink({ id: '9', format: 'PDF' }), { path: '/document/9', query: { page: '1' } })
  assert.deepEqual(documentLink({ id: '9' }), { path: '/document/9', query: { page: '1' } })
})

test('命中区间：段首、段中、越界和相关段落', () => {
  const blocks = [{ no: 1, text: '上午检查。完成青松七号校准' }, { no: 2, text: 'code 1\ncode 2' }]
  assert.deepEqual(hitSpans(blocks, '1', '7', '6'), { block: 1, spans: [{ no: 1, start: 7, end: 13 }] })
  assert.deepEqual(hitSpans(blocks, '1', '0', '2'), { block: 1, spans: [{ no: 1, start: 0, end: 2 }] })
  assert.deepEqual(hitSpans(blocks, '2', '7', '99'), { block: 2, spans: [{ no: 2, start: 7, end: 13 }] })
  assert.deepEqual(hitSpans(blocks, '1', '99', '2'), { block: 1, spans: [] })
  assert.deepEqual(hitSpans(blocks, '1'), { block: 1, spans: [] })
  assert.deepEqual(hitSpans(blocks, '1', 'x', '2'), { block: 1, spans: [] })
  assert.equal(hitSpans(blocks, '3', '0', '2'), null)
})

test('命中区间：跨硬切边界时高亮两块并滚到前一块', () => {
  const blocks = [{ no: 1, text: '山山山青松七' }, { no: 2, text: '号校准后', joined: true }, { no: 3, text: '另一段' }]
  assert.deepEqual(hitSpans(blocks, '2', '-3', '6'), { block: 1, spans: [{ no: 1, start: 3, end: 6 }, { no: 2, start: 0, end: 3 }] })
  assert.deepEqual(hitSpans(blocks, '3', '-1', '2'), { block: 3, spans: [] })          // 不是续块，不跨块
  assert.deepEqual(hitSpans(blocks, '2', '-99', '2'), { block: 2, spans: [] })
})

test('高亮片段不拆开代理对', () => {
  assert.deepEqual(hitSpans([{ no: 1, text: 'a😀b' }], '1', '2', '1'), { block: 1, spans: [{ no: 1, start: 1, end: 3 }] })
  assert.deepEqual(pieces('a😀b', [{ no: 1, start: 1, end: 3 }], 1), [{ text: 'a', mark: false }, { text: '😀', mark: true }, { text: 'b', mark: false }])
  assert.deepEqual(pieces('原文', [], 1), [{ text: '原文', mark: false }])
  assert.deepEqual(pieces('原文', [{ no: 2, start: 0, end: 1 }], 1), [{ text: '原文', mark: false }])
})

const source = path => readFile(new URL(`../src/${path}`, import.meta.url), 'utf8')

test('文档列表显示失败原因，重试仍只给有编辑权限的人', async () => {
  const panel = await source('components/space/SpaceDocumentPanel.vue')
  assert.match(panel, /doc\.failReason/)
  assert.match(panel, /doc\.recallStatus === 'FAILED' && can\('picture:edit'\)/)
})

test('阅读链接拒绝空值、重复参数、非十进制整数以及没有跨界的负偏移', () => {
  const blocks = [{ no: 1, text: '前一块' }, { no: 2, text: '后一块', joined: true }]
  for (const n of [['1'], '0x1', '1e0', ' 1', true]) assert.equal(clampBlock(n, 2), null)
  for (const at of [null, ['1'], '0x1', '1e0', ' ', '-2']) {
    assert.deepEqual(hitSpans(blocks, '2', at, '2'), { block: 2, spans: [] })
  }
})

test('阅读视图只用文本插值渲染原文，块元素 id 与块号一致', async () => {
  const view = await source('views/TextDocumentView.vue')
  assert.equal(view.includes('v-html'), false)
  assert.equal(view.includes('innerHTML'), false)
  assert.equal((view.match(/:id="'b' \+ block\.no"/g) || []).length, 3)     // 标题、代码、段落三种块
})

test('文本文档有独立阅读路由，结果卡有文本分支', async () => {
  assert.match(await source('router/index.js'), /path: '\/document\/:id\/read'/)
  const recall = await source('views/RecallView.vue')
  assert.match(recall, /item\.kind === 'TEXT'/)
  assert.match(recall, /sectionLink\(item\.documentId, section\)/)
})

test('文档卡查看链接以第一条为准，额外数量独占一行，零余数不占行', async () => {
  const view = await source('views/RecallView.vue')
  const branch = view.match(/<template v-else-if="item\.kind === 'TEXT'">([\s\S]*?)<\/template>/)[1]
  for (const exact of [true, false]) {
    const first = { blockNo: 2, exact, offset: -3, length: 6 }
    for (const morePages of [0, 2]) {
      const item = { documentId: '9', fileName: '样本', sections: [first, { blockNo: 3, exact: !exact }], morePages }
      const app = createSSRApp({
        template: branch,
        setup: () => ({ item, formatLabel, primaryBlockLink, sectionLink })
      })
      app.component('RouterLink', { props: ['to'], template: '<a :href="to.path"><slot /></a>' })
      const html = await renderToString(app)
      assert.ok(html.includes('aria-label="查看《样本》的' + (exact ? '命中段落' : '相关段落') + '"'))
      assert.equal(html.includes('class="text-more"'), morePages > 0)
      if (morePages) assert.ok(html.includes(exact ? '另已定位 2 处' : '另有 2 段可能相关'))
    }
  }
  assert.match(view, /\.text-more\s*\{\s*display:\s*block/)
})
