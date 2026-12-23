<template>
  <section class="workspace-guide" :class="{ welcome: fresh, ready: state.canRecall }" aria-labelledby="guide-title">
    <div class="panorama" aria-hidden="true"><img :src="fresh ? home : neutral" alt=""></div>
    <div class="guide-body">
      <div class="eyebrow">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linejoin="round" stroke-width="1.7" aria-hidden="true">
          <path d="M10 3c1 6 2 8 8 9-6 1-7 3-8 9-1-6-2-8-8-9 6-1 7-3 8-9zM19 2v6m-3-3h6" />
        </svg>
        <strong>{{ state.canRecall ? '绫页找回' : initial ? '绫页 · 起步' : '我的空间' }}</strong>
        <span v-if="state.canRecall" class="scope">有权访问且已整理的云素材</span>
      </div>
      <div aria-live="polite" aria-atomic="true">
        <component :is="fresh ? 'h1' : 'h2'" id="guide-title" ref="title" tabindex="-1"
                   :aria-describedby="description ? 'guide-status' : undefined">
          {{ fresh ? '从第一个空间开始' : heading }}
        </component>
        <p v-if="description" id="guide-status">{{ description }}</p>
      </div>
      <template v-if="fresh">
        <slot name="actions" />
        <p class="invite">受邀加入团队？请把我的用户 ID <code>{{ login.userId }}</code> 发给团队管理员。</p>
      </template>
      <form v-else-if="state.canRecall" aria-label="绫页找回" @submit.prevent="submit">
        <div class="finder">
          <SpaceIcon name="search" />
          <input ref="input" v-model="query" aria-label="找回线索" maxlength="200" autocomplete="off"
                 placeholder="画面或文档原句" :readonly="navigating">
          <button class="btn btn-primary" :disabled="navigating || !query.trim()">找回</button>
        </div>
        <p v-if="error" role="alert">{{ error }}</p>
        <div class="examples">
          <span>试一试</span>
          <button v-for="sample in samples" :key="sample.text" type="button" :disabled="navigating"
                  @click="fill(sample.text)"><SpaceIcon :name="sample.icon" />{{ sample.text }}</button>
        </div>
      </form>
      <slot v-else-if="initial" name="upload" />
      <div v-else-if="destinations.length" class="destinations">
        <RouterLink v-for="space in destinations" :key="space.id" :to="'/space/' + space.id" class="btn btn-outline">
          {{ readOnly ? '进入' : '查看原件 · ' }}{{ space.spaceName }}
          <small v-if="repeated(space)">ID {{ space.id }}</small>
        </RouterLink>
      </div>
      <p v-if="devices" class="device-scope">找回也会查你已授权同步的文字，结果会标明来源。不会读取本机图片或私人记录。</p>
    </div>
  </section>
  <slot v-if="!fresh" name="actions" />
</template>

<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import SpaceIcon from '@/components/space/SpaceIcon.vue'
import { navigateWorkspaceRecall } from '@/utils/workspaceRecallIntent'
import neutral from '@/assets/companion/lingye/adult-neutral-v1.webp'
import home from '@/assets/companion/lingye/adult-home-v1.webp'

const props = defineProps({
  spaces: { type: Array, required: true },
  state: { type: Object, required: true },
  devices: Boolean,
  login: { type: Object, required: true }
})
const router = useRouter()
const title = ref(null)
function focusStatus() {
  title.value?.focus?.()
  title.value?.scrollIntoView?.({ block: 'center' })
}
defineExpose({ focusStatus })
const input = ref(null), query = ref(''), navigating = ref(false), error = ref('')
const samples = [{ text: '海边的橙色落日', icon: 'picture' }, { text: '项目交付时间', icon: 'document' }]
function fill(text) {
  query.value = text
  error.value = ''
  input.value?.focus()
}
async function submit() {
  if (navigating.value || !props.state.canRecall || !query.value.trim() || query.value.length > 200) return
  navigating.value = true
  error.value = ''
  const opened = await navigateWorkspaceRecall(router, props.login, query.value)
  navigating.value = false
  if (!opened) error.value = '未能打开找回页，请重试。'
}
const fresh = computed(() => props.state.status === 'no-spaces')
const readOnly = computed(() => props.state.status === 'read-only')
const initial = computed(() => ['choose-target', 'first-upload', 'reselect'].includes(props.state.status))
const totals = key => props.state.spaces.reduce((n, row) => n + row[key], 0)
const destinations = computed(() => {
  const ids = new Set(props.state.spaces.filter(row => row.originals > 0 || readOnly.value).map(row => row.spaceId))
  return props.spaces.filter(space => ids.has(String(space.id)))
})
const repeated = space => destinations.value.some(other => other !== space && other.spaceName === space.spaceName)
const heading = computed(() => {
  if (initial.value) return '上传第一份素材'
  switch (props.state.status) {
    case 'ready': return '还记得哪些细节？'
    case 'read-only': return '当前只能查看'
    case 'verify-upload': return '请先核对上传结果'
    case 'upload-receipt': return '可继续浏览下方的空间'
    case 'preparing': return '正在整理 ' + totals('preparing') + ' 份素材'
    case 'failed': return totals('failed') + ' 份素材整理失败'
    case 'mixed': return '部分素材还没整理好'
    case 'unclassified': return '暂无法确定整理进度'
    case 'classification-unknown': return '整理状态待核实'
    case 'disabled': return '云素材找回未启用'
    case 'unknown': return props.state.usageConflict ? '素材用量需核对' : '空间信息待核实'
    default: return '正在确认可用空间'
  }
})
const description = computed(() => {
  const state = props.state
  if (state.usageConflict) return '空间用量与原件数不一致。请进入空间查看，或重新核对。'
  switch (state.status) {
    case 'no-spaces': return '想自己收好照片和文档，就建一个私有空间。需要一起整理时，可以创建团队空间。'
    case 'read-only': return '这里还没有素材。请管理员或编辑者添加素材，也可以创建自己的空间。'
    case 'ready': return state.partial ? '仅能查到已整理的部分，其他原件可以在空间里查看。' : ''
    case 'mixed': return totals('failed') + ' 份整理失败，' + totals('preparing') + ' 份正在整理。进入空间即可查看原件。'
    case 'preparing': return '现在就能看原件。整理好后，再凭一点线索找回。'
    case 'failed': return '原件还在。有权限的成员可在空间里重新整理。'
    case 'unknown': return '可以先浏览已确认的空间，或重新核对下方信息。'
    case 'loading': return '正在读取空间和素材的整理状态。'
    default: return state.canViewOriginals ? '可以进入空间查看原件。' : ''
  }
})
</script>

<style scoped>
.workspace-guide {
  position: relative; isolation: isolate; display: flex; align-items: center; min-height: 286px;
  background: #fbf8f1; border-radius: 22px; overflow: hidden; box-shadow: 0 3px 9px #1c394105;
}
.workspace-guide::after { content: ''; position: absolute; inset: 0; border: 1px solid #2e44551b; border-radius: inherit; pointer-events: none; }
.panorama { background: #f6efe1 url('@/assets/shore.svg') right center/cover no-repeat; position: absolute; inset: 0 0 0 auto; width: 79%; z-index: -1; pointer-events: none; }
.panorama::before { content: ''; position: absolute; inset: 0; background: linear-gradient(90deg,#fbf8f1,#fbf8f1c9 17%,#fbf8f100 53%); }
.panorama img { position: absolute; height: 103%; max-height: 370px; right: 7.2%; bottom: -4.5%; max-width: 41%; width: auto; object-fit: contain; object-position: center bottom; filter: drop-shadow(3px 0 10px #4f34151a); }
.guide-body { width: 63%; max-width: 775px; padding: 34px 32px 34px clamp(36px,3.5vw,60px); overflow-wrap: anywhere; }
.workspace-guide:has(.upload-panel) .guide-body { width: 100%; max-width: none; }
.workspace-guide:has(.upload-panel) .panorama { max-height: 310px; mask-image: linear-gradient(black 65%, transparent); }
.eyebrow, .destinations { display: flex; align-items: center; gap: 9px; flex-wrap: wrap; }
.eyebrow { color: var(--lp-accent); font-size: .875rem; }
.eyebrow strong { font-size: 1rem; }
.scope::before { content: '·'; margin-right: 8px; }
h1, h2 { font: 700 clamp(1.75rem,2.8vw,2.4375rem)/1.42 'Source Han Serif SC',SimSun,serif; letter-spacing: .02em; margin: 8px 0 12px; }
.ready h2 { font-size: clamp(2.125rem,3.1vw,2.75rem); margin-bottom: 21px; }
p { color: #384e60; line-height: 1.8; font-size: .9375rem; }
.ready p { margin-bottom: 10px; }
.destinations { margin-top: 16px; }
.destinations a { max-width: 100%; white-space: normal; flex-wrap: wrap; gap: 5px; }
.device-scope { margin-top: 12px; font-size: .8125rem; }
.finder, .examples, .examples button { display: flex; align-items: center; gap: 10px; }
.finder { min-height: 64px; background: white; border: 1px solid #bac6cc; padding: 7px 7px 7px 18px; border-radius: 15px; box-shadow: 0 4px 7px #29333b05, 0 9px 26px #352b1c0d; color: var(--lp-accent); }
.finder input { padding: 6px 2px; min-width: 0; flex: 1; border: none; color: var(--lp-text-primary); font-size: 1rem; }
.finder input::placeholder { color: var(--lp-text-tertiary); }
.finder .btn { min-width: 106px; font-size: .9375rem; }
.examples { flex-wrap: wrap; margin-top: 13px; color: var(--lp-text-secondary); font-size: .8125rem; }
.examples button { padding: 4px 11px; min-height: 38px; border-radius: 9px; font-size: inherit; color: #394e5f; background: #fffdfad9; border: 1px solid #d6dcd9; gap: 6px; }
.examples button:hover { border-color: #8195a2; background: white; }
form [role=alert] { margin-top: 8px; color: var(--lp-danger); }
.welcome { max-width: 1030px; margin: 4vh auto 0; background: var(--lp-surface); }
.welcome .panorama { width: 42%; position: relative; align-self: stretch; min-height: 460px; background-position: 79% center; }
.welcome .panorama::before { display: none; }
.welcome img { bottom: 1%; max-width: 95%; max-height: none; height: 91%; left: 50%; transform: translateX(-50%); }
.welcome .guide-body { width: 58%; padding: clamp(28px,4vw,64px); }
.welcome .invite { padding-top: 18px; border-top: 1px solid var(--lp-border); font-size: .875rem; }
code { user-select: all; font-weight: 700; }
@media (max-width: 980px), (min-width: 721px) and (max-height: 810px) {
  .workspace-guide { min-height: 228px; border-radius: 18px; }
  .guide-body { width: 64%; padding: 22px 12px 22px 30px; }
  .panorama img { height: 95%; right: 5.2%; }
  h2, .ready h2 { font-size: 2rem; margin: 6px 0 14px; }
  p { font-size: .875rem; }
  .finder { min-height: 56px; padding: 5px 5px 5px 12px; gap: 6px; }
  .finder .btn { min-width: 74px; }
  .examples { gap: 6px; margin-top: 10px; }
  .examples button { padding-inline: 8px; }
}
@media (min-width: 721px) and (max-height: 690px) {
  .workspace-guide { min-height: 188px; }
  .guide-body { padding-block: 14px; }
  h2, .ready h2 { margin: 4px 0 9px; font-size: 1.75rem; }
}
@media (max-width: 720px) {
  .examples > span, .finder .space-icon { display: none; }
  .finder .btn { min-width: 62px; padding-inline: 10px; }
  .finder input { font-size: .875rem; }
  .guide-body { width: 69%; padding-inline: 20px 4px; }
  .panorama img { right: 0; }
  .welcome { margin-top: 0; display: block; }
  .welcome .panorama { width: 100%; min-height: 200px; background-position: 76% 43%; }
  .welcome .guide-body { width: 100%; padding: 24px; }
}
@media (max-width: 600px) {
  .workspace-guide { display: block; min-height: 0; }
  .guide-body { width: 100%; padding: 20px 15px 17px; }
  .panorama { width: 100%; background-position: 74% 50%; }
  .panorama::before { background: linear-gradient(90deg,#fbf8f1,#fbf8f1ea 39%,transparent 86%),linear-gradient(0deg,#fbf8f1 28%,#fbf8f1f5 60%,transparent 88%); }
  .workspace-guide:not(.welcome) img { top: 0; right: -1%; height: auto; width: min(40%,145px); mask-image: linear-gradient(black 54%, transparent); }
  h2, .ready h2 { font-size: clamp(1.3125rem,5.7vw,1.8125rem); margin: 10px 0 32px; max-width: 73%; }
  .eyebrow { max-width: 64%; gap: 4px; }
  .scope { font-size: .8125rem; }
  .scope::before { content: none; }
  .welcome .guide-body { padding: 18px 16px; }
  p { font-size: .875rem; }
}
@media (max-width: 380px) {
  .examples .space-icon { display: none; }
}
@media (pointer: coarse) {
  .examples button { min-height: 44px; }
}
</style>
