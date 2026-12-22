<template>
  <section class="space-documents" aria-label="空间文档">
    <p v-if="loading" role="status">正在读取文档…</p>
    <div v-if="error" class="read-error" role="alert">
      <p>{{ error }}<span v-if="rows.length"> 正在显示上次成功加载的文档。</span></p>
      <button class="btn btn-outline btn-sm" :disabled="loading" @click="refresh(requested)">重新加载文档</button>
    </div>
    <p v-if="pollMessage" class="poll-message" role="status">
      {{ pollMessage }}
      <button class="btn btn-outline btn-sm" @click="refresh(page)">刷新整理状态</button>
    </p>
    <p v-if="actionError" role="alert">{{ actionError }}</p>
    <div v-if="!loading && loaded && !rows.length && !error" class="empty-documents">
      <slot name="empty">
        <p v-if="can('picture:upload')">还没有上传文档。可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT。</p>
        <p v-else>这里还没有文档。可联系空间管理员或编辑者上传。</p>
      </slot>
    </div>
    <ul v-if="rows.length" class="documents">
      <li v-for="doc in rows" :key="doc.id">
        <span class="file-mark" :class="{ text: isTextDocument(doc.format) }" aria-hidden="true">{{ doc.format }}</span>
        <div class="file-info">
          <RouterLink :to="documentLink(doc)" :title="doc.name">{{ doc.name }}</RouterLink>
          <small>{{ metadata(doc) }}</small>
          <small v-if="doc.recallStatus === 'FAILED' && doc.failReason" class="fail-reason">{{ failureReason(doc.failReason) }}</small>
        </div>
        <span class="doc-state" :class="doc.recallStatus" :title="pdfStatusTitle(doc.recallStatus, doc.readyPages, doc.pageCount)">
          {{ pdfStatusLabel(doc.recallStatus, doc.readyPages, doc.pageCount) }}
        </span>
        <div class="doc-actions">
          <RouterLink :to="documentLink(doc)" class="btn btn-sm read" :aria-label="'阅读 ' + doc.name">阅读</RouterLink>
          <button v-if="doc.recallStatus === 'FAILED' && can('picture:edit')" class="btn btn-outline btn-sm"
                  :aria-label="'重试整理 ' + doc.name" :disabled="busy || loading" @click="change(doc, false)">重试</button>
          <button v-if="can('picture:delete')" class="btn btn-sm remove" :aria-label="'删除 ' + doc.name"
                  :disabled="busy || loading" @click="change(doc, true)">删除</button>
        </div>
      </li>
    </ul>
    <nav v-if="total > 20" aria-label="文档分页">
      <button class="btn btn-outline btn-sm" :disabled="page <= 1 || loading || busy" @click="refresh(page - 1)">上一页</button>
      第 {{ page }} / {{ Math.ceil(total / 20) }} 页
      <button class="btn btn-outline btn-sm" :disabled="page * 20 >= total || loading || busy" @click="refresh(page + 1)">下一页</button>
    </nav>
  </section>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { listDocuments, deleteDocument, retryDocumentRecall } from '@/api/document'
import { hasPermission } from '@/utils/spaceAccess'
import { isAccessDenied, spaceUnavailable, readUsage } from '@/utils/spaceMaterial'
import { createSpacePolling } from '@/utils/spacePolling'
import { pdfStatusLabel, pdfStatusTitle } from '@/utils/documentPage'
import { documentLink, formatLabel, isTextDocument } from '@/utils/textDocument'
import { formatDate, formatSize } from '@/constants/space'
import { exactEntityId } from '@/utils/entityId'

const props = defineProps({ spaceId: { type: [Number, String], required: true }, permissions: { type: Array, required: true } })
const emit = defineEmits(['changed', 'accessDenied', 'count'])
const page = ref(1), requested = ref(1), total = ref(0), rows = ref([]), error = ref('')
const busy = ref(false), loading = ref(false), loaded = ref(false)
const pollMessage = ref(''), actionError = ref('')
const can = permission => hasPermission(props.permissions, permission)
let active = true, sequence = 0
const polling = createSpacePolling(() => refresh(page.value, true), () => {
  pollMessage.value = '自动刷新已暂停，文档仍可阅读。'
})

function metadata(doc) {
  const type = isTextDocument(doc.format) ? formatLabel(doc.format) : 'PDF · ' + doc.pageCount + ' 页'
  return [type, readUsage(doc.fileSize) != null && formatSize(doc.fileSize), doc.createTime && formatDate(doc.createTime)].filter(Boolean).join(' · ')
}

function failureReason(message) {
  return can('picture:edit') ? message : message.replace(/，可以稍后重试$/, '。请联系空间管理员或编辑者处理。')
}

function revoke() {
  polling.stop()
  sequence++
  rows.value = []
  emit('accessDenied')
}

async function refresh(nextPage = 1, silent = false) {
  if (!active || !can('picture:view')) return
  const version = ++sequence
  if (!silent) {
    polling.stop()
    requested.value = nextPage
    loading.value = true
    error.value = pollMessage.value = ''
  }
  try {
    const result = await listDocuments(props.spaceId, nextPage, 20)
    if (!active || version !== sequence) return
    if (!Array.isArray(result?.records) || readUsage(result.total) == null) throw new Error('无法确认文档列表，请重新加载。')
    if (result.records.some(doc => doc.spaceId != null && exactEntityId(doc.spaceId) !== exactEntityId(props.spaceId))) return revoke()
    rows.value = result.records
    total.value = readUsage(result.total)
    page.value = nextPage
    loaded.value = true
    pollMessage.value = ''
    emit('count', total.value)
  } catch (e) {
    if (!active || version !== sequence) return
    if (spaceUnavailable(e)) return revoke()
    if (silent) pollMessage.value = '文档状态暂时未更新。'
    else error.value = e.message || '文档加载失败。'
  } finally {
    if (active && version === sequence) {
      loading.value = false
      if (!error.value) polling.update(rows.value)
    }
  }
}

async function change(doc, remove) {
  if (busy.value || loading.value || !can(remove ? 'picture:delete' : 'picture:edit')) return
  if (remove && !window.confirm('从这个空间删除文档「' + doc.name + '」？')) return
  busy.value = true
  polling.stop()
  sequence++
  actionError.value = ''
  try {
    if (remove) await deleteDocument(doc.id)
    else await retryDocumentRecall(doc.id)
    if (!active) return
    await refresh(remove && rows.value.length === 1 && page.value > 1 ? page.value - 1 : page.value)
    if (active && remove) emit('changed')
  } catch (e) {
    if (!active) return
    if (isAccessDenied(e)) return revoke()
    actionError.value = e.message || '操作失败，请稍后重试。'
    polling.update(rows.value)
  } finally {
    busy.value = false
  }
}

onMounted(refresh)
onBeforeUnmount(() => { active = false; polling.stop() })
</script>

<style scoped>
.space-documents { margin-top: 22px; }
.documents, .empty-documents { background: var(--lp-surface); border: 1px solid var(--lp-border); border-radius: 18px; }
.documents { list-style: none; padding: 0; }
.empty-documents { text-align: center; padding: 44px 16px; }
.documents li, nav, .doc-actions, .poll-message { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
.documents li { padding: 18px 20px; gap: 18px; }
.documents li + li { border-top: 1px solid var(--lp-border); }
.file-mark { width: 46px; height: 56px; flex: none; border-radius: 5px 11px 5px 5px; display: grid; place-items: end center; padding-bottom: 6px; color: white; font-size: .75rem; font-weight: 650; background: linear-gradient(225deg, #89b9bc 10px, #16656d 11px); }
.file-mark.text { background: linear-gradient(225deg, #e2b08c 10px, #914a24 11px); }
.file-info { flex: 1 1 12rem; min-width: 0; overflow-wrap: anywhere; }
.file-info a { font-weight: 650; font-size: 1rem; }
.file-info a:hover { color: var(--lp-accent); text-decoration: underline; }
small { display: block; font-size: .8125rem; color: var(--lp-text-secondary); margin-top: 5px; }
.doc-state { font-size: .875rem; color: var(--lp-text-secondary); }
.READY { color: var(--lp-success); }
.PROCESSING { color: var(--lp-warning); }
.FAILED, .fail-reason, .doc-actions .remove { color: var(--lp-danger); }
.doc-actions { gap: 8px; }
.doc-actions .read { color: var(--lp-accent); background: var(--lp-accent-soft); }
.doc-actions .read:hover { color: var(--lp-accent-strong); }
.doc-actions .remove:hover { background: var(--lp-warning-soft); }
nav { justify-content: center; margin-top: 20px; font-variant-numeric: tabular-nums; }
.read-error, .poll-message { margin-bottom: 16px; overflow-wrap: anywhere; }
@media (max-width: 720px) {
  .documents li { display: grid; grid-template-columns: auto 1fr; gap: 8px 12px; padding: 16px; }
  .file-mark { grid-row: span 2; }
  .doc-actions { grid-column: 1 / -1; }
  .doc-actions .btn, nav .btn { min-height: 44px; }
}
</style>
