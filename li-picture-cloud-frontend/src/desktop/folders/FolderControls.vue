<template>
  <FolderProgress :link="link" :form="form">
    <p v-if="notice" class="dt-callout" role="status">{{ notice }}</p>
    <div class="dt-actions" :data-recall-wait="busy ? '' : null">
      <button v-if="canPause" ref="pauseButton" class="dt-button" type="button"
              :disabled="busy || form.busy" @click="confirming = true">
        <DeviceIcon name="pause" />暂停整理
      </button>
      <button v-if="paused" class="dt-button dt-primary" type="button"
              :disabled="busy || form.busy" @click="toggle(false)">
        <DeviceIcon name="play" />恢复整理
      </button>
      <RouterLink class="dt-button" :class="{ 'dt-primary': !paused }" to="/recall">
        <DeviceIcon name="search" />绫页找回
      </RouterLink>
    </div>
    <DesktopDialog v-if="confirming" title="暂停自动整理？" :trigger="pauseButton" :busy="busy"
                   @cancel="confirming = false">
      <p>关闭自动整理（暂停）时，本机删除仍会同步给平台，不发送任何图片。</p>
      <p class="dt-muted">已整理的素材、收藏和备注仍可查。新图片会进入待处理，恢复后接着整理。</p>
      <template #actions>
        <button type="button" class="dt-button dt-primary" :disabled="busy" @click="toggle(true)">确认暂停</button>
      </template>
    </DesktopDialog>
  </FolderProgress>
  <section class="dt-paper dt-edge dt-remove-folder">
    <div>
      <h2>移除文件夹</h2>
      <p class="dt-muted">撤销授权，并清除这个来源的记录。本机原文件保留。</p>
    </div>
    <button ref="removeButton" type="button" class="dt-button dt-danger"
            :disabled="busy || form.busy || !link.status?.root" @click="openRemoval">移除文件夹并清除记录</button>
  </section>
  <RemovalDialog v-if="target" :target="target" @cancel="target = null" @success="target = null" />
</template>

<script setup>
import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import FolderProgress from './FolderProgress.vue'
import DesktopDialog from '../DesktopDialog.vue'
import DeviceIcon from '../DeviceIcon.vue'
import RemovalDialog from '../RemovalDialog.vue'
import { uncertain } from '../messages.js'

const { link, form } = defineProps({ link: { type: Object, required: true }, form: { type: Object, required: true } })
const pauseButton = ref(null)
const removeButton = ref(null)
const target = shallowRef(null)
const confirming = ref(false)
const busy = ref(false)
const notice = ref('')
const canPause = computed(() => link.status?.sourceStatus === 'ACTIVE')
const paused = computed(() => link.status?.sourceStatus === 'PAUSED')
let version = 0

function openRemoval() {
  if (target.value || busy.value || form.busy || confirming.value || !link.paired || !link.status?.root) return
  target.value = { kind: 'folder', id: link.deviceId, root: link.status.root, trigger: removeButton.value }
}

function reset() {
  version++
  confirming.value = false
  notice.value = ''
  busy.value = false
}

watch([() => link.identity, () => link.status?.root], () => {
  reset()
  target.value = null
}, { flush: 'sync' })
watch(() => link.status?.sourceStatus, () => {
  if (!busy.value) reset()
}, { flush: 'sync' })
onScopeDispose(reset)

async function toggle(pause) {
  if (busy.value || form.busy || !link.ready || !link.paired || !link.status?.root) return
  if (pause ? !confirming.value || !canPause.value : !paused.value) return
  const current = version
  const target = pause ? 'PAUSED' : 'ACTIVE'
  busy.value = true
  notice.value = ''
  try {
    await link.request(pause ? 'pause' : 'resume')
    if (current === version && link.status?.sourceStatus !== target) await link.refresh()
  } catch (error) {
    if (current !== version) return
    if (uncertain(error) || error.code === 'SOURCE_NOT_ACTIVE') await form.recheck()
    else notice.value = pause ? '未能暂停整理，请稍后再试。' : '未能恢复整理，请稍后再试。'
  }
  if (current !== version) return
  if (!notice.value && link.status?.sourceStatus !== target)
    notice.value = '未确认' + (pause ? '暂停' : '恢复') + '结果，请重新检查当前状态。'
  busy.value = false
  confirming.value = false
}
</script>

<style scoped>
.dt-remove-folder { gap: 20px; }
.dt-remove-folder h2 { font-size: 17px; }
</style>
