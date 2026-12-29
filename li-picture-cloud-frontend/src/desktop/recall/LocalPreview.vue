<template>
  <div class="preview" :style="{ aspectRatio: ratio }">
    <button v-if="state === 'ready' && src && !failed" ref="trigger" type="button"
            class="thumbnail" :aria-label="'查看原图 ' + name" @click="opened = true">
      <img :src="src" :alt="name" @error="failed = true" />
      <span>查看原图</span>
    </button>
    <span v-else-if="state === 'loading'" role="status">正在读取预览…</span>
    <div v-else class="unavailable">
      <span role="status">来源暂不可用</span>
      <button type="button" @click="emit('retry')">重试预览</button>
    </div>
  </div>
  <Viewer v-if="opened" :item="item" @close="close" />
</template>

<script setup>
import { computed, nextTick, ref, toRef } from 'vue'
import { usePreview } from '@/composables/usePreview'
import Viewer from './Viewer.vue'

const props = defineProps({ item: { type: Object, required: true } })
const emit = defineEmits(['retry'])
const { state, src } = usePreview(toRef(props, 'item'))
const failed = ref(false)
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
.unavailable { display: grid; gap: .5rem; justify-items: center; }
.unavailable button {
  background: white; color: #294f80; border: 1px solid #b0bfd1; border-radius: .5rem;
  min-height: 40px; padding: .4rem .8rem;
}
</style>
