<template>
  <div class="first-upload" @keydown.esc="!draft && cancel()">
    <p v-if="state.status === 'reselect'" id="target-change" role="alert">原目标或权限已变化，请重新选择上传空间。</p>
    <label v-if="options.length > 1 || !target" class="destination">
      上传空间
      <select ref="select" :value="state.targetId || ''" :disabled="sending" @change="chooseSpace"
              :aria-describedby="state.status === 'reselect' ? 'target-change' : undefined">
        <option value="" disabled>请选择上传空间</option>
        <option v-for="space in options" :key="space.id" :value="String(space.id)">
          {{ repeated(space) ? 'ID ' + space.id + ' · ' : '' }}{{ space.spaceName }} · {{ ownership(space) }}
        </option>
      </select>
    </label>
    <template v-if="target">
      <template v-if="!draft">
        <p id="recipient">上传到「<strong>{{ target.spaceName }}</strong>」</p>
        <p id="audience">{{ spaceAudience(target.spaceType) }}。</p>
      </template>
      <div class="file-actions">
        <input ref="pictureInput" :key="'picture' + version" type="file" data-kind="picture" hidden
               accept="image/jpeg,image/jpg,image/png,image/webp,.jpg,.jpeg,.jpe,.jfif,.png,.webp"
               @change="receive" @cancel="pickerCancelled">
        <input ref="pdfInput" :key="'pdf' + version" type="file" data-kind="pdf" hidden
               accept=".pdf,application/pdf" @change="receive" @cancel="pickerCancelled">
        <button ref="pictureButton" class="btn btn-primary" :disabled="sending" :aria-describedby="description('picture')"
                @click="chooseFile('picture')"><SpaceIcon name="picture" />上传图片</button>
        <button ref="pdfButton" class="btn btn-outline" :disabled="sending" :aria-describedby="description('pdf')"
                @click="chooseFile('pdf')"><SpaceIcon name="document" />上传 PDF</button>
      </div>
      <p v-if="repeated(target)" id="space-id">{{ ownership(target) }} · 空间 ID <code>{{ target.id }}</code></p>
      <p id="first-limits">
        <span v-if="draft?.kind !== 'picture'" id="picture-limits">JPEG、PNG、WebP，每张不超过 2 MiB。</span>
        <span v-if="draft?.kind !== 'pdf'" id="pdf-limits">PDF 每份不超过 20 MiB，最多 100 页。</span>
      </p>
      <p v-if="checking" role="status">正在核对目标与权限…
        <button class="btn btn-outline btn-sm" @click="cancel">取消选择</button>
      </p>
      <p v-if="error" role="alert">{{ error }}</p>
      <SpaceUploadPanel v-if="draft" ref="panel" :key="draft.token" file-only
                        :aria-describedby="repeated(target) ? 'space-id' : undefined"
                        :space="draft.space" :kind="draft.kind" :permissions="draft.permissions"
                        @cancel="cancel" @access-denied="deny" @sending="onSending" @settled="onSettled" />
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'
import { getSpaceVOById } from '@/api/space'
import { getMySpacePermissions } from '@/api/spaceUser'
import { captureTarget, checkSpaceFile, matchesTarget, spaceAudience, spaceUnavailable } from '@/utils/spaceMaterial'
import SpaceUploadPanel from '@/components/space/SpaceUploadPanel.vue'
import SpaceIcon from '@/components/space/SpaceIcon.vue'

const props = defineProps({
  login: { type: Object, required: true },
  spaces: { type: Array, required: true },
  state: { type: Object, required: true },
  sending: Boolean
})
const emit = defineEmits(['select', 'denied', 'sending', 'settled'])
const options = computed(() => props.spaces.filter(s => props.state.writableIds.includes(String(s.id))))
const target = computed(() => options.value.find(s => String(s.id) === props.state.targetId))
const repeated = space => props.spaces.some(s => s !== space && s.spaceName === space.spaceName)
const ownership = space => space.spaceType === 0 ? '私有空间' :
  String(space.userId) === props.login.userId ? '我创建的团队' : '我加入的团队'
const select = shallowRef(null), pictureInput = shallowRef(null), pdfInput = shallowRef(null)
const pictureButton = ref(null), pdfButton = ref(null), panel = ref(null)
const version = ref(0), checking = ref(false), error = ref('')
const draft = shallowRef(null)
function description(kind) {
  const details = draft.value
    ? 'file-target ' + (draft.value.kind === kind ? 'file-limits' : kind + '-limits')
    : 'recipient audience first-limits'
  return details + (repeated(target.value) ? ' space-id' : '')
}
let choice = null

const extensions = { 'image/jpeg': /\.(jpe?g|jpe|jfif)$/i, 'image/jpg': /\.(jpe?g|jpe|jfif)$/i,
  'image/png': /\.png$/i, 'image/webp': /\.webp$/i }
function fileError(file, kind) {
  const reason = checkSpaceFile(file, kind)
  if (reason) return reason
  if (!file.size) return '文件为空，请重新选择'
  if (kind === 'picture' && file.name?.includes('.') && !extensions[file.type]?.test(file.name)) {
    return '图片扩展名与文件类型不符，请重新选择'
  }
  return ''
}

function discard() {
  if (choice) choice.file = null
  choice = null
  panel.value?.discard()
  draft.value = null
  version.value++
  checking.value = false
  error.value = ''
}
function focusTarget() {
  select.value?.focus?.()
  select.value?.scrollIntoView?.({ block: 'center' })
}
defineExpose({ discard, focusTarget })
onBeforeUnmount(discard)

function restore(kind) {
  nextTick(() => (kind === 'picture' ? pictureButton : pdfButton).value?.focus())
}

function cancel() {
  if (props.sending) return
  const kind = choice?.kind
  discard()
  if (kind) restore(kind)
}

function chooseSpace(event) {
  const space = options.value.find(s => String(s.id) === event.target.value)
  if (!space || props.sending || event.target !== select.value) return
  discard()
  emit('select', space)
  if (options.value.length === 1) restore('picture')
}

function chooseFile(kind) {
  if (!target.value || props.sending || !props.state.canFirstUpload) return
  // 必须在用户点击栈内打开。每次回调、取消或切换空间后都换一对原生输入。
  const input = kind === 'picture' ? pictureInput.value : pdfInput.value
  if (!input || choice?.input) return
  if (choice) choice.file = null
  panel.value?.discard()
  draft.value = null
  checking.value = false
  error.value = ''
  choice = { token: Symbol(), input, kind, login: props.login, space: target.value }
  emit('select', choice.space)
  input.click()
}

function pickerCancelled(event) {
  if (event.target === choice?.input) cancel()
}

function deny() {
  const space = target.value
  discard()
  emit('denied', space)
}

async function receive(event) {
  const current = choice
  if (!current || current.input !== event.target) return
  current.input = null
  version.value++
  current.file = event.target.files[0]
  event.target.value = ''
  if (!current.file) return cancel()
  error.value = fileError(current.file, current.kind)
  if (error.value) {
    current.file = null
    restore(current.kind)
    return
  }
  const valid = () => current === choice && props.login === current.login &&
    props.state.canFirstUpload && current.space === target.value
  const { login, space, kind } = current
  const id = String(space.id)
  checking.value = true
  try {
    const latest = await getSpaceVOById(id)
    if (!valid()) return
    const permissions = await getMySpacePermissions(id)
    if (!valid()) return
    const recipient = captureTarget(space, login.currentUser, permissions, kind)
    if (!Array.isArray(permissions) || !matchesTarget(recipient, latest, login.currentUser, permissions, kind)) return deny()
    draft.value = { token: current.token, kind, space: latest, permissions }
    await nextTick()
    if (!valid()) return
    if (!panel.value?.acceptFile(current.file, recipient)) return deny()
    await nextTick()
    if (valid()) panel.value?.$el?.scrollIntoView?.({ block: 'nearest' })
  } catch (cause) {
    if (!valid()) return
    if (spaceUnavailable(cause)) return deny()
    discard()
    error.value = '暂时无法核对目标与权限，文件尚未上传。请重新选择文件。'
    restore(kind)
  } finally {
    current.file = null
    if (choice === current) checking.value = false
  }
}

function onSending(active) {
  if (choice) emit('sending', choice, active)
}

function onSettled(status) {
  if (choice) emit('settled', choice, status)
}
</script>

<style scoped>
.first-upload { color: #384e60; line-height: 1.75; font-size: .9375rem; }
.destination { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; flex-wrap: wrap; font-size: .875rem; max-width: min(58vw,34rem); }
.upload-panel { scroll-margin: 72px 0 24px; margin-bottom: 0; }
select { border-radius: 10px; min-height: 44px; border: 1px solid var(--lp-border-strong); padding: 8px; color: var(--lp-text-primary); background: var(--lp-surface); font: inherit; flex: 1 1 210px; min-width: 0; max-width: 100%; text-overflow: ellipsis; }
.file-actions { display: flex; gap: 12px; margin-top: 18px; flex-wrap: wrap; }
.file-actions .btn { gap: 7px; }
#space-id { margin-top: 10px; }
#space-id code { font-weight: 650; overflow-wrap: anywhere; }
#first-limits { margin-top: 10px; font-size: .8125rem; }
#first-limits span { display: block; }
[role=alert], [role=status] { margin: 10px 0; }
[role=alert] { color: var(--lp-danger); }
@media (max-width: 600px) {
  .destination { max-width: none; }
  .first-upload { font-size: .875rem; }
  .file-actions { gap: 8px; }
  .file-actions .btn { padding-inline: 10px; font-size: .8125rem; }
}
</style>
