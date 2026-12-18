<template>
  <section aria-label="空间文档">
    <label v-if="can('picture:upload')" class="btn btn-outline btn-sm">
      上传文档
      <input type="file" :accept="DOCUMENT_ACCEPT" :disabled="busy" @change="upload">
    </label>
    <span v-if="busy" role="status">正在上传 {{ progress }}%</span>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="loading && !loaded">正在读取文档…</p>
    <p v-else-if="loaded && !rows.length && !error">
      <template v-if="can('picture:upload')">还没有上传文档。可以上传 PDF、Word（.docx）、Markdown（.md）或 TXT，绫页整理好后就能按内容找回。</template>
      <template v-else>这里还没有文档。可联系空间管理员或编辑者上传。</template>
    </p>
    <ul v-else class="documents">
      <li v-for="doc in rows" :key="doc.id">
        <div>
          <RouterLink :to="documentLink(doc)">{{ doc.name }}</RouterLink>
          <small>{{ isTextDocument(doc.format) ? formatLabel(doc.format) : doc.pageCount + ' 页' }} · {{ formatSize(doc.fileSize) }} · {{ formatDate(doc.createTime) }}</small>
        </div>
        <span :title="pdfStatusTitle(doc.recallStatus, doc.readyPages, doc.pageCount)">
          {{ pdfStatusLabel(doc.recallStatus, doc.readyPages, doc.pageCount) }}
        </span>
        <small v-if="doc.recallStatus==='FAILED' && doc.failReason" class="fail-reason">{{ failureReason(doc.failReason) }}</small>
        <button v-if="doc.recallStatus==='FAILED' && can('picture:edit')" class="btn btn-outline btn-sm" @click="change(doc,false)">重试</button>
        <button v-if="can('picture:delete')" class="btn btn-outline btn-sm" @click="change(doc,true)">删除</button>
      </li>
    </ul>
    <nav v-if="total > 20" aria-label="文档分页">
      <button :disabled="page<=1" @click="turn(-1)">上一页</button>
      第 {{ page }} 页
      <button :disabled="page*20>=total" @click="turn(1)">下一页</button>
    </nav>
  </section>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { listDocuments, uploadDocument, deleteDocument, retryDocumentRecall } from '@/api/document'
import { hasPermission } from '@/utils/spaceAccess'
import { pdfStatusLabel, pdfStatusTitle } from '@/utils/documentPage'
import { DOCUMENT_ACCEPT, checkDocumentFile, documentLink, formatLabel, isTextDocument } from '@/utils/textDocument'
import { formatDate, formatSize } from '@/constants/space'

const props = defineProps({ spaceId: { type: [Number,String], required: true }, permissions: { type: Array, required: true } })
const emit = defineEmits(['changed','accessDenied'])
const page = ref(1), total = ref(0), rows = ref([]), error = ref('')
const busy = ref(false), progress = ref(0), loading = ref(false), loaded = ref(false)
const can = permission => hasPermission(props.permissions,permission)
let active = true, sequence = 0, timer, deadline = 0

// 保留服务端的失败原因，只对没有编辑权的成员省去固定的重试建议。
function failureReason(message) {
  return can('picture:edit') ? message : message.replace(/，可以稍后重试$/, '。请联系空间管理员或编辑者处理。')
}

function showRequestError(e) {
  if (!active) return
  error.value = e.message
  if ([40100,40101,40300].includes(e.code) || [401,403].includes(e.status)) {
    ++sequence
    clearTimeout(timer)
    rows.value = []
    total.value = 0
    loaded.value = false
    loading.value = false
    emit('accessDenied')
  }
}

async function refresh() {
  if (!active) return
  clearTimeout(timer)
  const version = ++sequence
  loading.value = true
  try {
    const result = await listDocuments(props.spaceId,page.value,20)
    if (!active || version !== sequence) return
    rows.value = result.records
    total.value = Number(result.total)
    loaded.value = true
    error.value = ''
    if (rows.value.some(d => d.recallStatus === 'PROCESSING')) {
      if (!deadline) deadline = Date.now()+600000
      if (Date.now()<deadline) timer=setTimeout(refresh,5000)
    } else deadline = 0
  } catch (e) {
    if (version===sequence) showRequestError(e)
  } finally {
    if (active && version===sequence) loading.value = false
  }
}
function turn(delta) { page.value += delta; deadline = 0; refresh() }
async function upload(event) {
  const file = event.target.files[0]
  event.target.value = ''
  if (!file) return
  const problem = checkDocumentFile(file)
  if (problem) { error.value = problem; return }
  busy.value=true
  progress.value=0
  try {
    await uploadDocument(file,props.spaceId,e => { if (e.total) progress.value=Math.round(e.loaded*100/e.total) })
    if (!active) return
    page.value=1
    deadline=0
    await refresh()
    emit('changed')
  } catch(e) { showRequestError(e) }
  finally { busy.value=false }
}
async function change(doc,remove) {
  if (remove && !window.confirm('删除“'+doc.name+'”？')) return
  try {
    if (remove) await deleteDocument(doc.id)
    else await retryDocumentRecall(doc.id)
    if (!active) return
    if (remove && rows.value.length===1 && page.value>1) page.value--
    deadline=0
    await refresh()
    if (remove) emit('changed')
  } catch(e) { showRequestError(e) }
}
onMounted(refresh)
onBeforeUnmount(() => { active=false; clearTimeout(timer) })
</script>
<style scoped>
section { margin-top: 1rem; }
label { position: relative; overflow: hidden; }
label input { position: absolute; inset: 0; opacity: 0; width: 100%; cursor: pointer; }
label:focus-within { outline: 2px solid currentColor; }
.documents { list-style: none; padding: 0; }
.documents li, nav { display: flex; align-items: center; gap: .7rem; flex-wrap: wrap; padding: .8rem 0; }
.documents li { border-bottom: 1px solid var(--gray-200); }
.documents li div { flex: 1 1 16rem; overflow-wrap: anywhere; }
small { display: block; margin-top: .25rem; }
.fail-reason { display: block; color: var(--gray-700); }
</style>
