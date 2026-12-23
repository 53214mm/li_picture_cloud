<template>
  <section v-if="target" class="upload-panel" aria-label="上传到指定空间" @keydown.esc="!editing && cancel()">
    <div class="target-line">
      <p id="file-target">上传到「<strong>{{ target.spaceName }}</strong>」<span>{{ visibility }}</span></p>
      <button ref="cancelButton" class="btn btn-outline btn-sm" :disabled="sending" @click="cancel">取消上传</button>
    </div>
    <div v-if="picture && !fileOnly" class="modes" role="group" aria-label="图片来源">
      <button v-for="(label, key) in sources" :key="key" class="btn btn-sm"
              :aria-pressed="mode === key" :disabled="busy" @click="switchSource(key)">{{ label }}</button>
    </div>
    <p id="file-limits" class="limits">{{ limits }}<span v-if="remaining">{{ remaining }}</span></p>
    <div v-if="mode === 'file'" class="upload-drop-zone">
      <input v-if="!fileOnly" ref="picker" :key="generation" type="file" :accept="accept" hidden
             :disabled="busy" @change="onFileChange" @cancel="onPickerCancel">
      <img v-if="preview" :src="preview" alt="待上传图片预览">
      <span v-if="file" class="filename">{{ file.name }} · {{ formatSize(file.size) }}</span>
      <button v-if="preview" class="btn btn-outline btn-sm" :disabled="busy" @click="editing = true">编辑</button>
      <button v-if="!fileOnly" ref="chooseButton" class="btn btn-outline" :disabled="busy" aria-describedby="file-target file-limits"
              @click="choose">{{ file ? '重新选择' : '选择文件' }}</button>
    </div>
    <label v-else class="url-row">图片网址
      <input v-model.trim="url" class="input" type="url" placeholder="https://example.com/image.jpg" :disabled="busy">
    </label>
    <div class="upload-form-row">
      <label v-if="picture">图片名称（可选）
        <input v-model="name" class="input" maxlength="128" aria-label="图片名称（可选）" :disabled="busy">
      </label>
      <button class="btn btn-primary" :disabled="editing || busy || !(mode === 'file' ? file : url)" @click="submit">
        {{ sending ? '正在上传…' : busy ? '正在核对权限…' : '上传到空间' }}
      </button>
      <span v-if="sending && progress != null" role="status">已传输 {{ progress }}%</span>
    </div>
    <p v-if="error" class="upload-error" role="alert">{{ error }}</p>
    <SpaceMediaDialog v-if="preview" :open="editing" label="编辑待上传图片" @close="editing = false">
      <ImageEditModal v-if="editing" embedded :visible="true" :image-src="preview"
                      @close="editing = false" @save="saveEdit" />
    </SpaceMediaDialog>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useUserStore } from '@/stores/user'
import { getSpaceVOById } from '@/api/space'
import { getMySpacePermissions } from '@/api/spaceUser'
import { uploadPicture } from '@/api/picture'
import { uploadDocument } from '@/api/document'
import request from '@/api/request'
import ImageEditModal from '@/components/ImageEditModal.vue'
import SpaceMediaDialog from '@/components/space/SpaceMediaDialog.vue'
import { formatSize } from '@/constants/space'
import { DOCUMENT_ACCEPT } from '@/utils/textDocument'
import { exactEntityId } from '@/utils/entityId'
import { captureTarget, matchesTarget, sameUploadRecipient, checkSpaceFile, spaceUnavailable, isUncertainUpload, readUsage, spaceAudience } from '@/utils/spaceMaterial'

const props = defineProps({
  space: { type: Object, required: true },
  permissions: { type: Array, required: true },
  kind: { type: String, required: true },
  fileOnly: { type: Boolean, default: false }
})
const emit = defineEmits(['cancel', 'accessDenied', 'settled', 'sending'])
const user = useUserStore()
const target = computed(() => captureTarget(props.space, user.currentUser, props.permissions, props.kind))
const picture = computed(() => props.kind === 'picture')
const visibility = computed(() => spaceAudience(props.space.spaceType))
const remaining = computed(() => {
  const { totalSize, maxSize, totalCount, maxCount } = props.space
  if ([totalSize, maxSize, totalCount, maxCount].some(value => readUsage(value) == null)) return ''
  return '剩余 ' + formatSize(Math.max(maxSize - totalSize, 0)) + '，还可存 ' + Math.max(maxCount - totalCount, 0) + ' 项。'
})
const sources = { file: '文件上传', url: 'URL 上传' }
const accept = computed(() => picture.value ? 'image/jpeg,image/jpg,image/png,image/webp,.jpg,.jpeg,.jpe,.jfif,.png,.webp'
  : props.kind === 'pdf' ? '.pdf,application/pdf' : DOCUMENT_ACCEPT)
const limits = computed(() => {
  if (picture.value) return mode.value === 'file' ? 'JPEG、PNG 或 WebP，每张不超过 2 MiB。' : '请填写可访问的图片网址。'
  return (props.kind === 'pdf' ? 'PDF' : 'PDF、Word（.docx）、Markdown（.md）或 TXT') + '，每份不超过 20 MiB，PDF 最多 100 页。'
})

const picker = shallowRef(null), chooseButton = ref(null)
const generation = ref(0), mode = ref('file'), file = ref(null), preview = ref('')
const name = ref(''), url = ref(''), error = ref(''), editing = ref(false)
const busy = ref(false), sending = ref(false), progress = ref(null)

function resetFile() {
  generation.value++
  refusal = ''
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = ''
  file.value = null
  editing.value = false
  error.value = ''
  progress.value = null
}

function discard() {
  resetFile()
  mode.value = 'file'
  url.value = name.value = ''
  busy.value = sending.value = false
}

watch(target, (next, old) => {
  if (sameUploadRecipient(old, next) && (sending.value || old.spaceName === next.spaceName)) return
  const wasSending = sending.value
  discard()
  if (wasSending) emit('sending', false)
}, { flush: 'sync' })
// 父视图切换归属时同步作废，不能等 Vue 下一次渲染卸载子组件。
const cancelButton = ref(null)
let mounted = false
// 首页在选件后才取得真实授权。每次选择单独挂载，只接受该次已核实的文件。
function acceptFile(selected, recipient) {
  if (!mounted || !props.fileOnly || busy.value || generation.value !== 0 ||
      !matchesTarget(recipient, props.space, user.currentUser, props.permissions, props.kind)) return false
  selectFile(selected)
  return !!file.value
}
defineExpose({ discard, acceptFile, editing, busy, get refusal() { return refusal } })
onBeforeUnmount(() => { mounted = false; discard() })
onMounted(() => {
  mounted = true
  const first = props.fileOnly ? cancelButton : chooseButton
  first.value?.focus?.()
})

function cancel() {
  if (sending.value) return
  discard()
  emit('cancel')
}

function switchSource(source) {
  if (busy.value || source === mode.value) return
  discard()
  mode.value = source
}

async function choose() {
  if (busy.value) return
  resetFile()
  const choice = generation.value
  // 每次重选都替换原生 input。旧系统选择器迟到的 change 不能挂到新目标。
  await nextTick()
  if (choice === generation.value) picker.value?.click()
}

function onPickerCancel(event) {
  if (event.target === picker.value && !busy.value) resetFile()
}

function selectFile(selected) {
  resetFile()
  if (!selected) return
  error.value = checkSpaceFile(selected, props.kind)
  if (error.value) return
  file.value = selected
  if (picture.value) preview.value = URL.createObjectURL(selected)
}

function onFileChange(event) {
  if (event.target !== picker.value || busy.value || !target.value) return
  selectFile(event.target.files[0])
  chooseButton.value?.focus?.()
}

function saveEdit(blob) {
  if (!file.value || !editing.value) return
  const filename = file.value.name.replace(/\.\w+$/, '') + '_edited.png'
  selectFile(new File([blob], filename, { type: 'image/png' }))
}

function send(spaceId, current) {
  if (!picture.value) return uploadDocument(file.value, spaceId, event => {
    if (current() && event.total) progress.value = Math.round(event.loaded * 100 / event.total)
  })
  const picName = name.value.trim() || undefined
  if (mode.value === 'url') return request.post('/picture/upload/url', { fileUrl: url.value, picName, spaceId })
  const body = new FormData()
  body.append('file', file.value)
  body.append('spaceId', spaceId)
  if (picName) body.append('picName', picName)
  return uploadPicture(body)
}

// 切区时只交给父页本次写入的明确拒绝原因，选择器和核权错误仍归本面板。
let refusal = ''
async function submit() {
  const selected = target.value
  if (!selected || editing.value || busy.value || !(mode.value === 'file' ? file.value : url.value)) return
  const choice = generation.value
  // 核权与写出前逐项匹配原选择。请求发出后，同空间的名称刷新不能作废其回执。
  const current = () => choice === generation.value && (sending.value
    ? sameUploadRecipient(selected, target.value)
    : matchesTarget(selected, props.space, user.currentUser, props.permissions, props.kind))
  busy.value = true
  refusal = ''
  error.value = ''
  try {
    const space = await getSpaceVOById(selected.spaceId)
    if (!current()) return
    if (!matchesTarget(selected, space, user.currentUser, props.permissions, props.kind)) {
      return denyTarget()
    }
    const permissions = await getMySpacePermissions(selected.spaceId)
    if (!current()) return
    if (!matchesTarget(selected, space, user.currentUser, permissions, props.kind)) {
      return denyTarget()
    }
    sending.value = true
    emit('sending', true)
    const result = await send(selected.spaceId, current)
    if (!current()) return
    const saved = exactEntityId(result?.spaceId) === selected.spaceId && exactEntityId(result?.id)
    finish(saved ? 'saved' : 'unknown')
  } catch (cause) {
    if (!current()) return
    if (spaceUnavailable(cause)) {
      denyTarget()
    } else if (sending.value && isUncertainUpload(cause)) {
      finish('unknown')
    } else if (sending.value) {
      const renamed = selected.spaceName !== target.value.spaceName
      if (renamed) {
        // 明确拒绝时旧选择不可直接投向已经改名的目标。
        discard()
        emit('sending', false)
      }
      refusal = cause.message || '上传失败'
      error.value = renamed ? refusal + '。空间已改名，请核对目标后重新选择。' : cause.message || '上传失败，请重试。'
    } else {
      error.value = '暂时无法核对目标与权限，文件尚未上传，请重试。'
    }
  } finally {
    if (current()) {
      busy.value = sending.value = false
      emit('sending', false)
    }
  }
}

function denyTarget() {
  discard()
  emit('sending', false)
  emit('accessDenied')
}

function finish(status) {
  discard()
  emit('sending', false)
  emit('settled', status)
}
</script>

<style scoped>
.upload-panel { background: var(--lp-surface); border: 1px solid var(--lp-border); border-radius: 16px; padding: 20px; margin: 20px 0; }
.target-line, .upload-drop-zone, .modes, .upload-form-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.target-line { justify-content: space-between; }
.target-line p, .filename { min-width: 0; overflow-wrap: anywhere; }
.target-line span { display: block; color: var(--lp-success); font-size: .875rem; }
.modes { margin-top: 16px; gap: 6px; }
.modes button { color: var(--lp-text-secondary); background: transparent; }
.modes [aria-pressed=true] { font-weight: 600; background: var(--lp-accent-soft); color: var(--lp-accent-strong); }
.limits { margin: 12px 0; color: var(--lp-text-secondary); font-size: .875rem; }
.limits span { display: inline-block; }
.upload-drop-zone { padding: 14px; border: 1px dashed var(--lp-border-strong); border-radius: 10px; background: var(--lp-bg); }
.upload-drop-zone img { width: 112px; height: 80px; object-fit: contain; }
.upload-panel label { display: grid; min-width: 0; gap: 6px; font-size: .875rem; }
.upload-form-row { margin-top: 16px; align-items: end; }
.upload-form-row label { flex: 0 1 320px; }
.upload-panel .input { min-width: 0; min-height: 44px; padding: 8px 12px; }
.upload-error { margin-top: 12px; overflow-wrap: anywhere; }
@media (max-width: 600px) {
  .upload-panel { padding: 14px; }
  .upload-panel .btn { min-height: 44px; }
}
</style>
