<template>
  <DesktopDialog :title="action + '并清除记录？'" :trigger="target.trigger"
                 :busy="state.busy" @cancel="cancel">
    <div class="dt-location">
      <small>{{ folder ? '将移除的文件夹' : '将移除的设备' }}</small>
      <strong dir="auto">{{ folder ? target.root : target.name }}</strong>
    </div>
    <p class="dt-impact" role="status">
      <template v-if="state.reading">正在核对影响张数…</template>
      <template v-else-if="!state.impact">影响张数待核对</template>
      <template v-else-if="state.impact.id === null">这台设备没有已授权的文件夹。</template>
      <template v-else>影响 {{ state.impact.count.toLocaleString('zh-CN') }} 张已整理图片，未完成的整理任务也会停止。</template>
    </p>
    <ul class="dt-facts">
      <li><strong>本机原文件保留。</strong>其他设备和独立上传的云副本不受影响。</li>
      <li>平台删除识别文字、描述和检索记录。该来源的收藏和备注也会清除。</li>
      <li v-if="folder">撤销文件夹授权并清除相应预览。这台电脑仍保留绑定。</li>
      <li v-else>撤销这台电脑的授权并清除相应预览。设备离线时，重连后才会清除本机预览。</li>
    </ul>
    <p class="dt-muted">备份从创建时起按保留期过期。</p>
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
  target, link, session: useDesktopSession(), cancel, success: (items, reload) => emit('success', items, reload)
})
</script>

<style scoped>
.dt-page .dt-impact { color: var(--dt-alert); font-weight: 600; }
.dt-facts { padding-left: 1.3em; margin: 13px 0; }
.dt-facts li + li { margin-top: 7px; }
.dt-page .dt-callout { margin: 14px 0 0; }
</style>
