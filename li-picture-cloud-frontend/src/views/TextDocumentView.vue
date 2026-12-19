<template>
  <main class="reader container">
    <p v-if="error" role="alert">打不开这份文档：没有权限或文档已删除</p>
    <p v-else-if="!doc" role="status">正在打开文档…</p>
    <template v-else>
      <h1>{{ doc.name }}</h1>
      <div class="controls">
        <span>{{ formatLabel(doc.format) }} · 共 {{ doc.blocks.length }} 段</span>
        <button v-if="hit" type="button" class="btn btn-outline btn-sm" @click="reveal">
          {{ hit.spans.length ? '回到命中处' : '回到相关段落' }}
        </button>
      </div>
      <article class="text-document" data-testid="text-document">
        <template v-for="block in doc.blocks" :key="block.no">
          <component :is="headingTag(block.level)" v-if="block.type === 'h'" :id="'b' + block.no"
                     tabindex="-1" :class="{ hit: isTarget(block.no) }">{{ block.text }}</component>
          <pre v-else-if="block.type === 'code'" :id="'b' + block.no" tabindex="-1"
               :class="{ hit: isTarget(block.no), joined: block.joined }"><template
            v-for="(piece, i) in pieces(block.text, hit?.spans, block.no)" :key="i"><mark
            v-if="piece.mark">{{ piece.text }}</mark><template v-else>{{ piece.text }}</template></template></pre>
          <p v-else :id="'b' + block.no" tabindex="-1" :class="{ hit: isTarget(block.no), joined: block.joined }"><template
            v-for="(piece, i) in pieces(block.text, hit?.spans, block.no)" :key="i"><mark
            v-if="piece.mark">{{ piece.text }}</mark><template v-else>{{ piece.text }}</template></template></p>
        </template>
      </article>
    </template>
  </main>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getDocument, getDocumentContent } from '@/api/document'
import { useUserStore } from '@/stores/user'
import { pageLink } from '@/utils/documentPage'
import { formatLabel, hitSpans, pieces } from '@/utils/textDocument'

// 需求038 D-10：只用文本插值，原文里的 HTML、脚本、Markdown 语法都按文字显示；命中处用 <mark> 包住，仍是插值。
const route = useRoute(), router = useRouter(), user = useUserStore()
const doc = ref(null), error = ref(false)
const hit = computed(() => doc.value ? hitSpans(doc.value.blocks, route.query.block, route.query.at, route.query.len) : null)
const headingTag = level => 'h' + Math.min(6, Math.max(2, Number(level) + 1))   // 页面 h1 是文件名
let generation = 0

function isTarget(no) {
  if (!hit.value) return false
  return hit.value.spans.length ? hit.value.spans.some(span => span.no === no) : hit.value.block === no
}

/** 精确命中：把第一个 <mark> 滚到可视区中部；相关段落：把块的开头滚到顶部。 */
function reveal() {
  if (!hit.value) return
  const block = document.getElementById('b' + hit.value.block)
  if (!block) return
  const mark = hit.value.spans.length ? block.querySelector('mark') : null
  if (mark) mark.scrollIntoView({ block: 'center' })
  else block.scrollIntoView({ block: 'start' })
  block.focus({ preventScroll: true })
}

watch([() => route.params.id, () => user.currentUser?.id], async ([id]) => {
  const version = ++generation
  doc.value = null
  error.value = false
  try {
    const meta = await getDocument(id)
    if (version !== generation) return
    if (!meta.format || meta.format === 'PDF') { await router.replace(pageLink(id, 1)); return }
    const content = await getDocumentContent(id)
    if (version !== generation) return
    doc.value = content
    await nextTick()
    reveal()
  } catch {
    if (version === generation) { error.value = true; doc.value = null }
  }
}, { immediate: true })
watch(() => [route.query.block, route.query.at, route.query.len], async () => { await nextTick(); reveal() })
onBeforeUnmount(() => { ++generation })
</script>

<style scoped>
.reader { max-width: 760px; padding-block: 1.5rem 4rem; overflow-wrap: anywhere; }
.controls { display: flex; align-items: center; gap: .8rem; flex-wrap: wrap; margin: 1rem 0; }
.text-document { line-height: 1.85; }
.text-document p { margin-block: 1em; }
.text-document :is(h2, h3, h4, h5, h6) { margin-block: 1.5em .6em; }
.text-document p, .text-document pre { white-space: pre-wrap; overflow-wrap: anywhere; }
.text-document pre { padding: .75rem; border-radius: .5rem; background: var(--gray-100); font-size: .9em; }
.text-document [tabindex="-1"] { scroll-margin-top: 5rem; }
.text-document p:has(+ p.joined), .text-document pre:has(+ pre.joined) { margin-bottom: 0; }
.text-document .joined { margin-top: 0; }
.text-document .hit { outline: 2px solid var(--gray-600); outline-offset: 4px; }
.text-document [tabindex="-1"]:focus { outline: 2px solid currentColor; }
.text-document mark { background: #fff1b8; color: #1f2328; }
</style>
