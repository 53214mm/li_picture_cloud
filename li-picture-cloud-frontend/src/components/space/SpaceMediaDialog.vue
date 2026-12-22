<template>
  <Teleport to="body">
    <dialog ref="dialog" class="space-media-dialog" :aria-label="label"
            @cancel.prevent.stop="emit('close')" @keydown="trapTab" @focusin="revealControl">
      <slot />
    </dialog>
  </Teleport>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

const props = defineProps({
  open: { type: Boolean, required: true },
  label: { type: String, required: true }
})
const emit = defineEmits(['close'])
const dialog = ref(null)
let opener, previousOverflow

function controls() {
  return [...dialog.value.querySelectorAll('button:enabled,input:enabled,select:enabled,textarea:enabled,a[href],[tabindex="0"]')]
    .filter(el => el.tabIndex >= 0 && el.getClientRects().length)
}

function revealControl(event) {
  // 窄屏工具栏可横向滚动。原生 Tab 对只露出一部分的按钮不一定会滚动。
  if (event.target.matches(':focus-visible')) {
    event.target.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  }
}

function trapTab(event) {
  if (event.key !== 'Tab') return
  const items = controls()
  const edge = event.shiftKey ? items[0] : items.at(-1)
  if (document.activeElement !== edge) return
  event.preventDefault()
  const next = event.shiftKey ? items.at(-1) : items[0]
  next?.focus()
}

function syncDialog() {
  const node = dialog.value
  if (node.open === props.open) return
  if (props.open) {
    opener = document.activeElement
    previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    node.showModal()
    controls()[0]?.focus()
  } else {
    node.close()
    document.body.style.overflow = previousOverflow
    if (opener?.isConnected && opener.getClientRects().length) opener.focus()
    opener = null
  }
}

onMounted(syncDialog)
watch(() => props.open, syncDialog, { flush: 'post' })
onBeforeUnmount(() => {
  // 目标失效时由父页选择新的焦点。随节点一起移除顶层，避免 close() 回焦旧入口。
  if (dialog.value.open) document.body.style.overflow = previousOverflow
})
</script>

<style scoped>
.space-media-dialog {
  position: fixed; inset: 0; width: 100%; height: 100dvh; max-width: none; max-height: none;
  margin: 0; padding: 0; border: 0; color: inherit; background: transparent;
}
.space-media-dialog::backdrop { background: transparent; }
.space-media-dialog :deep(:focus-visible) { scroll-margin-inline: 6px; }
</style>
