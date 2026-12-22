import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { URL } from 'node:url'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createSSRApp } from 'vue'
import { renderToString } from 'vue/server-renderer'

const moduleUrl = code => 'data:text/javascript;charset=utf-8,' + encodeURIComponent(code)
const file = new URL('../src/components/space/SpaceDocumentPanel.vue', import.meta.url)
const { descriptor } = parse(await readFile(file, 'utf8'), { filename: file.pathname })

// 渲染真实面板。用合成列表替代网络，在服务端渲染前完成首次加载。
async function panel(records) {
  const api = moduleUrl(`
    export async function listDocuments() { return { records: ${JSON.stringify(records)}, total: ${records.length} } }
    export const uploadDocument = null, deleteDocument = null, retryDocumentRecall = null
  `)
  const script = compileScript(descriptor, { id: 'document-panel', inlineTemplate: true }).content
    .replace('onMounted(refresh)', 'onServerPrefetch(refresh)')
    .replace(/from (['"])([^'"]+)\1/g, (_, quote, name) => {
      if (name === 'vue') return 'from ' + JSON.stringify(import.meta.resolve('vue'))
      if (name === '@/api/document') return 'from ' + JSON.stringify(api)
      return 'from ' + JSON.stringify(new URL('../../' + name.slice(2) + '.js', file).href)
    })
  const prefetch = 'import { onServerPrefetch } from ' + JSON.stringify(import.meta.resolve('vue')) + ';'
  const { default: component } = await import(moduleUrl(prefetch + script))
  return permissions => {
    const app = createSSRApp(component, { spaceId: 1, permissions: ['picture:view', ...permissions] })
    app.component('RouterLink', { template: '<a><slot /></a>' })
    return renderToString(app)
  }
}

test('空空间仅对能上传的成员介绍可上传的格式', async () => {
  const render = await panel([])
  for (const permissions of [[], ['picture:edit']]) {
    const html = await render(permissions)
    assert.match(html, /这里还没有文档。可联系空间管理员或编辑者上传。/)
    assert.doesNotMatch(html, /可以上传|type="file"/)
  }
  const html = await render(['picture:upload'])
  assert.match(html, /可以上传 PDF/)
  // 原生选择器由详情的固定目标面板统一提供，C2 挂载该面板和真实文件另验。
  assert.doesNotMatch(html, /type="file"/)
})

test('PDF 和文本保留失败原因，重试提示与重试按钮只给能编辑的成员', async () => {
  const reasons = ['读取文档内容时出错', '写入找回索引时出错', '整理时出错']
  const fixed = ['文档里没有可用于找回的正文', '页面图像无法识别']
  const messages = [...reasons.map(text => text + '，可以稍后重试'), ...fixed]
  const render = await panel(messages.map((failReason, i) => ({
    id: i + 1, name: '样本', format: i % 2 ? 'PDF' : 'TXT', recallStatus: 'FAILED', failReason
  })))
  for (const permissions of [[], ['picture:upload'], ['picture:edit']]) {
    const html = await render(permissions)
    const canEdit = permissions.includes('picture:edit')
    for (const text of [...reasons, ...fixed]) assert.ok(html.includes(text))
    assert.equal((html.match(/可以稍后重试/g) || []).length, canEdit ? 3 : 0)
    assert.equal((html.match(/>重试<\/button>/g) || []).length, canEdit ? 5 : 0)
    assert.equal((html.match(/请联系空间管理员或编辑者处理/g) || []).length, canEdit ? 0 : 3)
    for (const text of fixed) assert.ok(html.includes(text + '</small>'))
  }
})
