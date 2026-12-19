<template>
  <component :is="detail ? RouterLink : 'div'" v-bind="detail ? { to: detail } : {}">
    <img v-if="state === 'ready' && src && !failed" :key="src" :src="src" :alt="item.fileName || '找回的图片'"
         :style="{ aspectRatio: item.width > 0 && item.height > 0 ? item.width + '/' + item.height : 'auto' }"
         @error="failed = true" />
    <h2>{{ item.fileName || (item.origin === 'DEVICE' ? '本机截图' : '查看图片') }}</h2>
  </component>
  <p v-if="item.origin === 'DEVICE' && (state === 'source' || failed)">回来源电脑查看</p>
</template>

<script setup>
import { computed, ref, toRef, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { usePreview } from '@/composables/usePreview'

const props = defineProps({ item: { type: Object, required: true } })
const { state, src } = usePreview(toRef(props, 'item'))
const failed = ref(false)
watch(src, () => { failed.value = false }, { flush: 'sync' })
const detail = computed(() => props.item.origin === 'CLOUD' && props.item.pictureId
  ? '/picture/' + props.item.pictureId : '')
</script>

<style scoped>
h2 { font-size: 1.1rem; }
img { width: 100%; max-height: 22rem; object-fit: contain; }
</style>
