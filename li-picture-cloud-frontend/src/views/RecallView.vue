<template>
  <div class="recall-page container">
    <h1>让绫页找图</h1>
    <p id="query-hint">说一句你记得的样子，比如“黑底的报错，提到了数据库连接”。</p>
    <form @submit.prevent="submit">
      <label class="query-label" for="recall-query">你记得什么？</label>
      <div class="query-row">
        <input id="recall-query" ref="input" v-model="query" maxlength="200"
               aria-describedby="query-hint" autocomplete="off" />
        <button class="btn btn-primary" :disabled="!query.trim()">找图</button>
      </div>
    </form>
    <div v-if="state.searchId" class="view-tabs" role="tablist" aria-label="找图方式">
      <button v-for="tab in tabs" :id="'tab-' + tab.value" :key="tab.value" role="tab"
              :aria-selected="state.view === tab.value" aria-controls="recall-results"
              @click="switchView(tab.value)">{{ tab.label }}</button>
    </div>
    <section id="recall-results" :key="desktopResults?.key ?? sessionKey" role="tabpanel" :aria-labelledby="state.view ? 'tab-' + state.view : undefined"
             aria-live="polite" aria-atomic="false">
      <component :is="recallParts.Hint" v-if="canUseLocal && recallParts.Hint" :platform-hint="state.scopeHint" />
      <p v-if="accessChanged" role="status">授权有变化，请重新查找。</p>
      <p v-if="state.scopeHint">{{ state.scopeHint }}</p>
      <p v-if="state.phase === 'error'" role="alert">{{ state.errorText }}</p>
      <p v-else-if="state.view === 'many' && !part.done">绫页还在找…</p>
      <p v-else-if="state.phase === 'searching'">绫页正在找…</p>
      <p v-if="state.view === 'many' && countLabel">{{ countLabel }}</p>
      <component :is="recallParts.Kept" v-if="desktopResults && recallParts.Kept" :items="kept"
                 :search-id="state.searchId" :query="state.query" @removed="desktopResults.removed" />
      <h2 v-if="part.phase === 'empty' && !kept.length">没有找到</h2>
      <p v-if="part.note && !(part.note === '没有找到' && (part.phase === 'empty' || kept.length))">{{ part.note }}</p>
      <div v-for="batch in batches" :key="batch.batch" class="recall-batch">
        <h2 v-if="batch.title" class="batch-title">{{ batch.title }}</h2>
        <div v-for="group in batch.groups" :key="`${batch.batch}-${group.key}`">
          <h2 v-if="group.label">{{ group.label }}</h2>
          <div class="results">
            <article v-for="item in group.items" :key="item.assetId" class="result">
              <template v-if="item.kind === 'PDF'">
                <div class="result-head">
                  <div>
                    <small>PDF 文档</small>
                    <h2>{{ item.fileName }}</h2>
                  </div>
                  <RouterLink v-if="primaryPageLink(item)" :to="primaryPageLink(item)" class="btn btn-outline btn-sm"
                              :aria-label="`查看《${item.fileName}》第 ${item.pages[0].pageNo} 页`">查看</RouterLink>
                </div>
                <ul class="pdf-pages">
                  <li v-for="page in item.pages" :key="page.pageNo">
                    <RouterLink :to="pageLink(item.documentId,page.pageNo)">第 {{ page.pageNo }} 页</RouterLink>
                    <q>{{ page.evidence }}</q>
                  </li>
                </ul>
                <small v-if="item.morePages">另有 {{ item.morePages }} 页也出现了这些词</small>
              </template>
              <template v-else-if="item.kind === 'TEXT'">
                <div class="result-head">
                  <div>
                    <small>{{ formatLabel(item.format) }}</small>
                    <h2>{{ item.fileName }}</h2>
                  </div>
                  <RouterLink v-if="primaryBlockLink(item)" :to="primaryBlockLink(item)" class="btn btn-outline btn-sm"
                              :aria-label="`查看《${item.fileName}》的${item.sections[0].exact ? '命中段落' : '相关段落'}`">查看</RouterLink>
                </div>
                <ul class="pdf-pages">
                  <li v-for="section in item.sections" :key="section.blockNo">
                    <RouterLink :to="sectionLink(item.documentId, section)" class="text-hit">
                      <strong v-if="section.heading">{{ section.heading }}</strong>
                      <q>{{ section.evidence }}</q>
                      <small v-if="!section.exact">相关段落</small>
                    </RouterLink>
                  </li>
                </ul>
                <small v-if="item.morePages" class="text-more">{{ item.sections[0]?.exact ? `另已定位 ${item.morePages} 处` : `另有 ${item.morePages} 段可能相关` }}</small>
              </template>
              <template v-else-if="item.kind === 'IMAGE' && item.origin === 'DEVICE' && pickRecallApi">
                <component :is="recallParts.Image" v-if="desktopResults && recallParts.Image" :item="item" />
                <template v-else>
                  <h2>{{ item.fileName || '本机截图' }}</h2>
                  <p>回来源电脑查看</p>
                </template>
              </template>
              <RecallImage v-else-if="item.kind === 'IMAGE'" :item="item" />
              <small>
                <template v-if="item.origin === 'DEVICE'">本机截图 · {{ item.deviceName || '来源电脑' }}</template>
                <template v-else>{{ item.origin === 'CLOUD' ? '云空间' : '来源未知' }}</template>
                · {{ formatDate(item.capturedAt) }}
              </small>
              <p v-if="item.reason">绫页：{{ item.reason }}</p>
              <component :is="recallParts.Actions" v-if="desktopResults && recallParts.Actions && item.kind === 'IMAGE'"
                         :item="item" :search-id="state.searchId" :query="state.query" />
            </article>
          </div>
        </div>
      </div>
      <button v-if="state.view === 'many' && part.hasMore" class="btn btn-outline more" @click="loadMore">继续看</button>
    </section>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { storeToRefs } from 'pinia'
import { RouterLink, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { consumeWorkspaceRecall } from '@/utils/workspaceRecallIntent'
import { exactEntityId } from '@/utils/entityId'
import { pickRecallApi, recallParts, resultsEpoch } from '@/integrations/desktop'
import { useDesktopSession } from '@/integrations/desktopSession'
import RecallImage from '@/components/recall/RecallImage.vue'
import { createRecallSearch, getRecallSearch } from '@/api/recall'
import { createRecallSearchController } from '@/composables/useRecallSearch'
import { countText, groupByBatchAndDay } from '@/utils/recallGroups'
import { formatLabel, primaryBlockLink, sectionLink } from '@/utils/textDocument'
import { pageLink, primaryPageLink } from '@/utils/documentPage'
import { formatDate } from '@/utils/date'

const query = ref('')
const input = ref(null)
const tabs = [{ value: 'one', label: '找一张' }, { value: 'many', label: '看同类' }]
const { sessionKey, canUseLocal } = storeToRefs(useDesktopSession())
const accessChanged = ref(false)
const desktopQuery = shallowRef(null)
// 仅在创建时选一次。未绑定走网页，查询中途就绪也不升级，已发的桌面请求失败不补发。
const { state, search, switchView, loadMore, reset, dispose, dropKept } = createRecallSearchController({ api: {
  create(text) {
    const api = canUseLocal.value && pickRecallApi?.()
    if (typeof api?.create !== 'function' || typeof api.get !== 'function') return createRecallSearch(text)
    desktopQuery.value = api
    return api.create(text)
  },
  async get(...args) {
    if (desktopQuery.value) return desktopQuery.value.get(...args)
    const page = await getRecallSearch(...args)
    return page.kept ? { ...page, kept: undefined } : page
  }
} })
function invalidateResults() {
  if (!state.query) return
  desktopQuery.value = null
  reset()
  accessChanged.value = true
}
watch(sessionKey, () => {
  query.value = ''
  accessChanged.value = false
  desktopQuery.value = null
  reset()
}, { flush: 'sync' })
watch(resultsEpoch, invalidateResults, { flush: 'sync' })
watch(canUseLocal, ready => {
  if (!ready && desktopQuery.value) invalidateResults()
}, { flush: 'sync' })
const part = computed(() => state.view === 'many' ? state.many : state.one)
// 重建时仍保留原 searchId，但必须卸载旧组件及其弹窗，旧回调不能作用于重建后的同一素材。
const desktopResults = computed(() => {
  if (!canUseLocal.value || !desktopQuery.value || !state.searchId || state.rechecking) return null
  const current = {
    key: Symbol(),
    removed(id) { if (desktopResults.value === current) dropKept(id) }
  }
  return current
})
const kept = computed(() => desktopResults.value && recallParts.Kept ? state.kept : [])
// 去重只影响当前画面。计数、分批和游标仍取原始普通结果。
const shown = computed(() => {
  if (!kept.value.length) return part.value.items
  const ids = new Set(kept.value.map(item => exactEntityId(item.assetId)).filter(Boolean))
  return part.value.items.filter(item => !ids.has(exactEntityId(item.assetId)))
})
const countLabel = computed(() => countText({
  shown: part.value.items.length,
  total: part.value.total,
  items: part.value.items
}))
const batches = computed(() => state.view === 'many' ? groupByBatchAndDay(shown.value)
  : [{ batch: 1, title: '', groups: [{ key: 'one', label: '', items: shown.value }] }])
function submit() {
  const text = query.value.trim()
  if (!text) return
  accessChanged.value = false
  desktopQuery.value = null
  search(text)
}
const router = useRouter(), user = useUserStore()
onMounted(() => {
  input.value?.focus()
  const intent = consumeWorkspaceRecall(router, sessionKey.value, user.currentUser)
  if (intent) {
    query.value = intent
    submit()
  }
})
onBeforeUnmount(dispose)
</script>

<style scoped>
.recall-page { max-width: 960px; margin: 0 auto; padding-block: 2rem 4rem; }
.query-label { display: block; font-weight: 600; margin: 1.5rem 0 .4rem; }
.query-row { display: flex; gap: .65rem; }
.query-row input { flex: 1; min-width: 0; padding: .7rem 1rem; border: 1px solid #a5aab2; border-radius: .5rem; color: inherit; background: transparent; font: inherit; }
.view-tabs { display: flex; margin-block: 1.5rem 1rem; border-bottom: 1px solid var(--gray-200); }
.view-tabs button { font: inherit; padding: .6rem 1.1rem; color: inherit; background: transparent; border: 0; border-bottom: 2px solid transparent; cursor: pointer; }
.view-tabs button[aria-selected="true"] { font-weight: 700; border-bottom-color: currentColor; }
.batch-title { margin-block: 2rem 1rem; padding-top: 1rem; border-top: 1px solid var(--gray-200); }
.more { margin-top: 1.5rem; }
.results { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 15rem), 1fr)); gap: 1.2rem; margin-top: 1.5rem; }
.result { padding: 1rem; border: 1px solid #a5aab266; border-radius: .75rem; overflow-wrap: anywhere; }
.result h2 { font-size: 1.1rem; }
.result-head { display: flex; justify-content: space-between; align-items: flex-start; gap: .75rem; }
.result-head > div { min-width: 0; }
.result-head .btn { flex: none; }
.pdf-pages { padding-inline-start: 1.2rem; }
.pdf-pages q { display: block; margin: .3rem 0 .8rem; }
.text-more { display: block; }
.text-hit { display: flex; flex-direction: column; gap: .2rem; padding-block: .4rem; color: var(--gray-800); }
.text-hit:hover, .text-hit:focus-visible { text-decoration: underline; }
.pdf-pages .text-hit q { margin: 0; line-height: 1.6; }
</style>
