<template>
  <dialog ref="dialog" data-recall-cancel :aria-labelledby="titleId" @cancel.prevent="emit('close')">
    <header>
      <strong :id="titleId">{{ item.fileName || '本机截图' }}</strong>
      <button v-if="src" type="button" @click="actual = !actual">{{ actual ? '适应窗口' : '原始尺寸' }}</button>
      <button type="button" autofocus @click="emit('close')">关闭</button>
    </header>
    <div v-if="src" class="canvas" :class="{ actual }" :tabindex="actual ? 0 : -1">
      <img :src="src" :alt="item.fileName || '原图'" @error="unavailable" />
    </div>
    <p v-else role="status">{{ failed ? '来源暂不可用' : '正在读取原图…' }}</p>
  </dialog>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref, useId } from 'vue'
import { useUserStore } from '@/stores/user'
import { requestPreview } from '@/integrations/desktop'

defineOptions({ name: 'DesktopRecallViewer' })
const props = defineProps({ item: { type: Object, required: true } })
const emit = defineEmits(['close'])
const user = useUserStore()
const dialog = ref(null)
const src = ref('')
const actual = ref(false)
const failed = ref(false)
const titleId = useId()
const controller = new AbortController()

function unavailable() {
  failed.value = true
  src.value = ''
  controller.abort()
}

onMounted(async () => {
  dialog.value.showModal()
  const signal = controller.signal
  const url = await requestPreview(props.item, { userId: user.currentUser?.id, signal, original: true })
  if (signal.aborted) return
  if (url) src.value = url
  else unavailable()
})

onBeforeUnmount(() => {
  controller.abort()
  dialog.value.close()
})
</script>

<style scoped>
dialog {
  box-sizing: border-box; width: min(1200px, 96vw); height: 92dvh; max-width: none; max-height: none;
  position: fixed; inset: 0; padding: 0; margin: auto; border-radius: 14px 14px 0 0; border: 1px solid #dce2eb;
  background: #f2f4f7; color: #203044;
}
dialog[open] { display: grid; grid-template-rows: auto minmax(0, 1fr); }
dialog::backdrop { background: #12223399; }
header {
  display: flex; gap: .5rem; align-items: center; padding: .75rem; background: white;
  border-bottom: 1px solid #dce2eb; min-width: 0;
}
strong { flex: 1; min-width: 0; text-overflow: ellipsis; overflow: hidden; white-space: nowrap; }
button {
  color: #284c7b; background: #fff; font: inherit; padding: .45rem .7rem; min-height: 42px;
  cursor: pointer; border: 1px solid #aebed3; border-radius: 8px;
}
button:focus-visible { outline: 3px solid #365f94; outline-offset: 2px; }
p { margin: auto; }
.canvas { min-width: 0; min-height: 0; overflow: auto; }
img { display: block; width: 100%; height: 100%; object-fit: contain; }
.actual img { width: auto; height: auto; max-width: none; max-height: none; margin-inline: auto; }
</style>
