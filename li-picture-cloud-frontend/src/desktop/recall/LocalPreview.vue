<template>
  <div class="preview" :style="{ aspectRatio: ratio }">
    <span v-if="!available" role="status">{{ loading ? '正在读取预览…' : '来源暂不可用' }}</span>
    <button v-if="!loading || retried" ref="trigger" type="button"
            :class="available ? 'thumbnail' : 'retry'" :aria-label="action + ' ' + name"
            :aria-disabled="loading || undefined" @click="activate">
      <img v-if="available" :src="src" :alt="name" @error="failed = true" />
      <span>{{ action }}</span>
    </button>
  </div>
  <Viewer v-if="opened" :item="item" @close="close" />
</template>

<script setup>
import { computed, nextTick, ref, shallowRef, triggerRef, watch } from 'vue'
import { usePreview } from '@/composables/usePreview'
import Viewer from './Viewer.vue'

const props = defineProps({ item: { type: Object, required: true } })
// Refresh only this card. Keeping the same button preserves keyboard focus without stealing it back.
const item = shallowRef(props.item)
const { state, src } = usePreview(item)
const retried = ref(false)
const failed = ref(false)
const loading = computed(() => state.value === 'loading')
const available = computed(() => state.value === 'ready' && !!src.value && !failed.value)
const action = computed(() => available.value ? '查看原图' : loading.value ? '正在重试' : '重试预览')
watch(() => props.item, value => {
  failed.value = false
  item.value = value
}, { flush: 'sync' })

function activate() {
  if (loading.value) return
  if (available.value) {
    opened.value = true
    return
  }
  retried.value = true
  failed.value = false
  triggerRef(item)
}
const opened = ref(false)
const trigger = ref(null)
const name = computed(() => props.item.fileName || '本机截图')
const ratio = computed(() => {
  const { width, height } = props.item
  return width > 0 && height > 0 ? Number(width) + ' / ' + Number(height) : '4 / 3'
})

function close() {
  opened.value = false
  nextTick(() => trigger.value?.focus({ preventScroll: true }))
}
</script>

<style scoped>
.preview {
  display: grid; place-items: center; width: 100%; min-height: 7rem; max-height: min(62dvh, 32rem);
  border-radius: 10px; background: #f1f3f5; color: #354459; position: relative;
}
button { cursor: pointer; font: inherit; }
button:focus-visible { outline: 3px solid #365f94; outline-offset: 3px; }
.thumbnail {
  position: absolute; inset: 0; width: 100%; height: 100%; border: 0; background: none; padding: 0;
  display: grid; grid-template-rows: minmax(0, 1fr) auto;
}
.thumbnail img { display: block; width: 100%; height: 100%; object-fit: contain; }
.thumbnail span {
  padding: .45rem .65rem; color: #294f80; font-size: .875rem;
}
.preview { align-content: center; gap: .5rem; }
.retry {
  background: white; color: #294f80; border: 1px solid #b0bfd1; border-radius: .5rem;
  min-height: 40px; padding: .4rem .8rem;
}
</style>
