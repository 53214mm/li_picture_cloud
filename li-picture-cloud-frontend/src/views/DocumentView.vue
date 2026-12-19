<template>
  <main class="reader container">
    <p v-if="error" role="alert">打不开这份文档：没有权限或文档已删除</p>
    <p v-else-if="!name" role="status">正在打开 PDF…</p>
    <template v-else>
      <h1>{{ name }}</h1>
      <div class="controls">
        <button class="btn btn-outline btn-sm" :disabled="current<=1" @click="go(current-1)">上一页</button>
        <span>第 {{ current }} 页 / 共 {{ total }} 页</span>
        <button class="btn btn-outline btn-sm" :disabled="current>=total" @click="go(current+1)">下一页</button>
        <label>跳到第 <input v-model="input" type="number" min="1" :max="total" @keyup.enter="go(input)"> 页</label>
      </div>
      <canvas ref="canvas" data-testid="pdf-page" :data-page="painted" :aria-label="'第 '+current+' 页'"></canvas>
    </template>
  </main>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { blockLink } from '@/utils/textDocument'
import { getDocument, documentFileUrl } from '@/api/document'
import { useUserStore } from '@/stores/user'
import { clampPage } from '@/utils/documentPage'

const route=useRoute(), router=useRouter(), user=useUserStore()
const name=ref(''), total=ref(0), input=ref(''), error=ref(false), canvas=ref(null), painted=ref(null)
const current=computed(() => clampPage(route.query.page,total.value))
let pdf, loadingTask, renderTask, generation=0, paintGeneration=0
function clear() {
  renderTask?.cancel()
  renderTask=null
  loadingTask?.destroy().catch(() => {})
  loadingTask=null
  pdf=null
  painted.value=null
}
function go(n) {
  return router.replace({ path:route.path, query:{...route.query,page:String(clampPage(n,total.value))} })
}
async function paint() {
  const version=++paintGeneration
  const previous=renderTask
  previous?.cancel()
  if (previous) await previous.promise.catch(() => {})
  if (version!==paintGeneration || !pdf || !canvas.value) return
  const n=current.value
  input.value=String(n)
  if (route.query.page!==String(n)) { await go(n); return }
  painted.value=null
  try {
    const page=await pdf.getPage(n)
    if (version!==paintGeneration || !canvas.value) return
    const c=canvas.value
    const viewport=page.getViewport({scale:c.parentElement.clientWidth/page.getViewport({scale:1}).width})
    const ratio=Math.min(window.devicePixelRatio || 1, 2)
    c.width=Math.ceil(viewport.width*ratio)
    c.height=Math.ceil(viewport.height*ratio)
    renderTask=page.render({canvas:c, viewport, transform:[ratio,0,0,ratio,0,0]})
    await renderTask.promise
    if (version===paintGeneration) painted.value=n
  } catch(e) {
    if (version===paintGeneration && e.name!=='RenderingCancelledException') { error.value=true; name.value='' }
  }
}
watch([() => route.params.id, () => user.currentUser?.id], async ([id]) => {
  const version=++generation
  ++paintGeneration
  clear()
  error.value=false
  name.value=''
  total.value=0
  try {
    const meta=await getDocument(id)
    if (meta.format && meta.format !== 'PDF') { if (version===generation) await router.replace(blockLink(id)); return }
    const [lib,worker]=await Promise.all([import('pdfjs-dist'),import('pdfjs-dist/build/pdf.worker.min.mjs?url')])
    if (version!==generation) return
    lib.GlobalWorkerOptions.workerSrc=worker.default
    loadingTask=lib.getDocument({url:documentFileUrl(id),withCredentials:true,disableRange:true,disableStream:true,
      cMapUrl:import.meta.env.BASE_URL+'pdf-assets/cmaps/', cMapPacked:true, useSystemFonts:true,
      standardFontDataUrl:import.meta.env.BASE_URL+'pdf-assets/standard_fonts/',
      wasmUrl:import.meta.env.BASE_URL+'pdf-assets/wasm/'})
    const result=await loadingTask.promise
    if (version!==generation) return
    pdf=result
    total.value=pdf.numPages
    name.value=meta.name
    await nextTick()
    await paint()
  } catch {
    if (version===generation) { error.value=true; name.value=''; clear() }
  }
},{immediate:true})
watch(() => route.query.page,paint)
onBeforeUnmount(() => { ++generation; ++paintGeneration; clear() })
</script>
<style scoped>
.reader { max-width: 900px; padding-block: 1.5rem; }
.controls { display: flex; align-items: center; gap: .8rem; flex-wrap: wrap; margin: 1rem 0; }
.controls input { width: 4.5rem; }
canvas { width: 100%; height: auto; display: block; background: white; }
canvas:not([data-page]) { visibility: hidden; }
</style>
