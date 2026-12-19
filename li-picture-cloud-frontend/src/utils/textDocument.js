import { pageLink } from './documentPage.js'

export const MAX_DOCUMENT_BYTES = 20 * 1024 * 1024
export const DOCUMENT_ACCEPT = '.pdf,.docx,.md,.txt,application/pdf,'
  + 'application/vnd.openxmlformats-officedocument.wordprocessingml.document,text/markdown,text/plain'
export const UNSUPPORTED_DOCUMENT = '暂不支持这种格式，可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT 文件'

const EXTENSIONS = [['.pdf', 'PDF'], ['.docx', 'DOCX'], ['.md', 'MD'], ['.txt', 'TXT']]
const LABELS = { PDF: 'PDF 文档', DOCX: 'Word 文档', MD: 'Markdown 文档', TXT: '文本文件' }

export function documentFormatOf(name) {
  const lower = String(name ?? '').toLowerCase()
  const hit = EXTENSIONS.find(([extension]) => lower.endsWith(extension))
  return hit ? hit[1] : null
}

export function checkDocumentFile(file) {
  const format = documentFormatOf(file?.name)
  if (!format) return UNSUPPORTED_DOCUMENT
  if (file.size > MAX_DOCUMENT_BYTES) return format === 'PDF' ? 'PDF 不能超过 20MB' : '文件不能超过 20MB'
  return ''
}

export const formatLabel = format => LABELS[format] || '文档'
export const isTextDocument = format => Boolean(format) && format !== 'PDF'

function integerParam(value) {
  if (typeof value === 'number') return value
  return typeof value === 'string' && /^-?\d+$/.test(value) ? Number(value) : NaN
}

/** 块号必须是 1～total 的整数，否则不定位（需求038 D-10）。 */
export function clampBlock(value, total) {
  const n = integerParam(value)
  return Number.isSafeInteger(n) && n >= 1 && n <= total ? n : null
}

/** 阅读链接只带块号和命中位置，不带查询原文。精确命中带 at（可为 0 或负数）和 len；相关段落只带 block。 */
export function blockLink(id, blockNo, offset, length) {
  const query = {}
  if (Number.isSafeInteger(blockNo) && blockNo > 0) {
    query.block = String(blockNo)
    if (Number.isSafeInteger(offset) && Number.isSafeInteger(length) && length > 0) {
      query.at = String(offset)
      query.len = String(length)
    }
  }
  return { path: `/document/${id}/read`, query }
}

export function sectionLink(documentId, section) {
  return section?.exact
    ? blockLink(documentId, section.blockNo, section.offset, section.length)
    : blockLink(documentId, section?.blockNo)
}

export function primaryBlockLink(item) {
  const section = item?.sections?.[0]
  if (!item?.documentId || !section?.blockNo) return null
  return sectionLink(item.documentId, section)
}

export function documentLink(doc) {
  return isTextDocument(doc?.format) ? blockLink(doc.id) : pageLink(doc.id, 1)
}

const isLow = ch => ch !== undefined && /[\uDC00-\uDFFF]/.test(ch)
function span(no, text, start, end) {
  if (start > 0 && isLow(text[start])) start--
  if (end < text.length && isLow(text[end])) end++
  return { no, start, end }
}

/**
 * 把地址里的 block、at、len 换算成要高亮的区间（需求038 D-08、D-10）。
 * 返回 { block, spans }：block 是要滚到的块号；spans 为空表示相关段落，只定位到块、不高亮。
 * at 为负表示短语从上一块（同一原文段落的前一部分）末尾开始，高亮跨两块。块号无效返回 null，区间无效只定位块。
 */
export function hitSpans(blocks, block, at, len) {
  if (!Array.isArray(blocks)) return null
  const no = clampBlock(block, blocks.length)
  if (!no) return null
  const offset = integerParam(at)
  const length = integerParam(len)
  const text = blocks[no - 1].text
  if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(length) || length <= 0) return { block: no, spans: [] }
  if (offset >= 0) {
    if (offset >= text.length) return { block: no, spans: [] }
    return { block: no, spans: [span(no, text, offset, Math.min(text.length, offset + length))] }
  }
  const previous = blocks[no - 2]
  if (length + offset <= 0 || !blocks[no - 1].joined || !previous || previous.text.length + offset < 0) return { block: no, spans: [] }
  const spans = [span(no - 1, previous.text, previous.text.length + offset, previous.text.length)]
  const rest = Math.min(text.length, length + offset)
  if (rest > 0) spans.push(span(no, text, 0, rest))
  return { block: no - 1, spans }
}

/** 按高亮区间把块原文拆成片段，模板逐段用文本插值输出，mark 为 true 的放进 <mark>。 */
export function pieces(text, spans, no) {
  const own = (spans || []).find(s => s.no === no)
  if (!own || own.start >= own.end) return [{ text, mark: false }]
  return [
    { text: text.slice(0, own.start), mark: false },
    { text: text.slice(own.start, own.end), mark: true },
    { text: text.slice(own.end), mark: false }
  ].filter(piece => piece.text)
}
