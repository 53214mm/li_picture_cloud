<template>
  <dialog ref="dialog" class="desktop-dialog" :data-recall-cancel="busy ? null : ''"
          :aria-labelledby="titleId" @cancel.prevent="cancel">
    <h2 :id="titleId">{{ title }}</h2>
    <slot />
    <div class="dt-actions">
      <button type="button" class="dt-button" data-cancel :disabled="busy" @click="cancel">取消</button>
      <slot name="actions" />
    </div>
  </dialog>
</template>

<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, useId } from 'vue'

const props = defineProps({
  title: { type: String, required: true },
  busy: Boolean,
  initial: { type: String, default: '[data-cancel]' },
  trigger: Object,
  fallback: { type: String, default: '.dt-page h1' }
})
const emit = defineEmits(['cancel'])
const dialog = ref(null)
const titleId = useId()
let previous

function cancel() {
  if (!props.busy) emit('cancel')
}

onMounted(() => {
  previous = props.trigger || globalThis.document?.activeElement
  dialog.value.showModal()
  dialog.value.querySelector(props.initial)?.focus()
})
onBeforeUnmount(() => {
  dialog.value.close()
  nextTick(() => {
    const target = previous?.isConnected && !previous.disabled ? previous : globalThis.document?.querySelector(props.fallback)
    target?.focus()
  })
})
</script>

<style scoped>
.desktop-dialog {
  position: fixed; inset: 0; margin: auto; width: min(466px, calc(100% - 32px));
  max-height: calc(100dvh - 40px); padding: clamp(18px, 4vw, 26px); overflow: auto;
  border: 1px solid #dcdedc; border-radius: 18px; background: #fffefa; color: #202f3a;
  box-shadow: 0 18px 60px #13283938; font: inherit; overflow-wrap: anywhere;
}
.desktop-dialog::backdrop { background: rgb(18 34 51 / 38%); }
.desktop-dialog h2 { margin: 0 0 12px; font-size: 21px; }
</style>
