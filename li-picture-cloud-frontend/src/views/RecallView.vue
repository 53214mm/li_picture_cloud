<template>
  <main class="recall-page container">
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
    <section aria-live="polite" aria-atomic="false">
      <p v-if="state.scopeHint">{{ state.scopeHint }}</p>
      <p v-if="state.phase === 'searching'">绫页正在找…</p>
      <p v-if="state.phase === 'error'" role="alert">{{ state.errorText }}</p>
      <h2 v-if="state.phase === 'empty'">没有找到</h2>
      <p v-if="state.note && !(state.phase === 'empty' && state.note === '没有找到')">{{ state.note }}</p>
      <div v-if="state.items.length" class="results">
        <article v-for="item in state.items" :key="item.assetId" class="result">
          <component :is="item.pictureId ? RouterLink : 'div'"
                     v-bind="item.pictureId ? { to: '/picture/' + item.pictureId } : {}">
            <img v-if="item.thumbnailUrl" :src="item.thumbnailUrl" :alt="item.fileName || '找回的图片'"
                 :style="{ aspectRatio: item.width > 0 && item.height > 0 ? item.width + '/' + item.height : 'auto' }" />
            <h2>{{ item.fileName || (item.pictureId ? '查看图片' : '本机截图') }}</h2>
          </component>
          <small>{{ item.origin === 'CLOUD' ? '云空间' : '本机截图' }} · {{ formatDate(item.capturedAt) }}</small>
          <p>绫页：{{ item.reason }}</p>
        </article>
      </div>
    </section>
  </main>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { createRecallSearch, getRecallSearch } from '@/api/recall'
import { createRecallSearchController } from '@/composables/useRecallSearch'
import { formatDate } from '@/utils/date'

const query = ref('')
const input = ref(null)
const { state, search, dispose } = createRecallSearchController({ api: { create: createRecallSearch, get: getRecallSearch } })
function submit() { if (query.value.trim()) search(query.value.trim()) }
onMounted(() => input.value?.focus())
onBeforeUnmount(dispose)
</script>

<style scoped>
.recall-page { max-width: 960px; margin: 0 auto; padding-block: 2rem 4rem; }
.query-label { display: block; font-weight: 600; margin: 1.5rem 0 .4rem; }
.query-row { display: flex; gap: .65rem; }
.query-row input { flex: 1; min-width: 0; padding: .7rem 1rem; border: 1px solid #a5aab2; border-radius: .5rem; color: inherit; background: transparent; font: inherit; }
.results { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 15rem), 1fr)); gap: 1.2rem; margin-top: 1.5rem; }
.result { padding: 1rem; border: 1px solid #a5aab266; border-radius: .75rem; overflow-wrap: anywhere; }
.result h2 { font-size: 1.1rem; }
.result img { width: 100%; max-height: 22rem; object-fit: contain; }
</style>
