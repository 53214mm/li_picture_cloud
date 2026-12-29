<template>
  <DesktopDialog ref="dialog" :title="action + (hasSource ? '并清除记录？' : '？')" :trigger="target.trigger"
                 :busy="state.busy" @cancel="cancel">
    <div class="dt-location">
      <small>{{ folder ? '将移除的文件夹' : '将移除的设备' }}</small>
      <strong dir="auto">{{ folder ? target.root : target.name }}</strong>
    </div>
    <p class="dt-impact" role="status">
      <template v-if="state.reading">正在核对影响张数…</template>
      <template v-else-if="!state.impact">影响张数待核对</template>
      <template v-else-if="!hasSource">这台设备没有已授权的文件夹。将解除『{{ target.name }}』与当前账号的绑定。</template>
      <template v-else-if="state.impact.growth">当前已整理 {{ state.impact.count.toLocaleString('zh-CN') }} 张。移除前张数可能增加，届时会清除该来源的全部整理记录。</template>
      <template v-else>影响 {{ state.impact.count.toLocaleString('zh-CN') }} 张已整理图片，未完成的整理任务也会停止。</template>
    </p>
    <ul class="dt-facts">
      <li><strong>本机原文件保留。</strong><template v-if="state.impact?.growth">未完成的整理任务也会停止。</template>其他设备和独立上传的云副本不受影响。</li>
      <li v-if="hasSource">平台删除识别文字、描述和检索记录。该来源的收藏和备注也会清除。</li>
      <li v-if="folder">撤销文件夹授权并清除相应预览。这台电脑仍保留绑定。</li>
      <li v-else><template v-if="hasSource">撤销这台电脑的授权并清除相应预览。</template>设备离线时，重连后才会清除本机预览。</li>
    </ul>
    <p v-if="hasSource" class="dt-muted">备份从创建时起按保留期过期。</p>
    <p v-if="state.message" class="dt-callout dt-waiting" role="alert">{{ state.message }}</p>
    <template #actions>
      <button v-if="state.impact" type="button" class="dt-button dt-danger-fill"
              :disabled="state.busy" @click="state.confirm">{{ state.busy ? '正在核实并移除…' : '确认' + action }}</button>
      <button v-else class="dt-button dt-primary" type="button" :disabled="state.reading || state.busy"
              @click="state.check()">重新核对</button>
    </template>
  </DesktopDialog>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useDesktopSession } from '@/integrations/desktopSession'
import { link } from './entry.js'
import { useRemoval } from './removal.js'
import DesktopDialog from './DesktopDialog.vue'

const { target } = defineProps({ target: { type: Object, required: true } })
const emit = defineEmits(['cancel', 'success'])
const folder = target.kind === 'folder'
const action = folder ? '移除文件夹' : '移除设备'
const cancel = () => emit('cancel')
const state = useRemoval({
  target, link, session: useDesktopSession(), cancel, success: (...args) => emit('success', ...args)
})
const hasSource = computed(() => folder || state.impact?.id != null)
const dialog = ref(null)

// A completed check can replace the focused button. Never move focus to a destructive action.
watch(() => state.reading || state.busy, pending => {
  if (!pending) dialog.value?.$el.querySelector('[data-cancel]')?.focus()
}, { flush: 'post' })
</script>

<style scoped>
.dt-page .dt-impact { color: var(--dt-alert); font-weight: 600; }
.dt-facts { padding-left: 1.3em; margin: 13px 0; }
.dt-facts li + li { margin-top: 7px; }
.dt-page .dt-callout { margin: 14px 0 0; }
</style>
