<template>
  <article class="space-card" :data-space="space.id">
    <h2>
      <RouterLink class="open-card" :to="base" :title="name" :aria-label="'进入' + name">
        <SpaceFolder :icon="icons[group]" />
        <span class="space-name">{{ name }}</span>
        <span class="out-arrow"><SpaceIcon name="open" /></span>
      </RouterLink>
    </h2>
    <p class="ownership">{{ labels[group] }} · {{ role }}</p>
    <div class="file-count">
      <p><strong>{{ row?.originals == null ? '素材数待确认' : row.originals + ' 项素材' }}</strong>
        <span>{{ spaceLevelText(space.spaceLevel) }}</span>
      </p>
      <p v-if="used != null && max != null">{{ formatSize(used) }} / {{ formatSize(max) }}</p>
      <p v-else>用量待确认</p>
      <p v-if="mismatch" class="mismatch">额度与原件数不符，用量需核对</p>
    </div>
    <div class="quick-actions">
      <RouterLink :to="base + '?tab=pictures'" :aria-label="name + '的图片'"><SpaceIcon name="picture" />图片</RouterLink>
      <RouterLink :to="base + '?tab=documents'" :aria-label="name + '的文档'"><SpaceIcon name="document" />文档</RouterLink>
    </div>
  </article>
</template>

<script setup>
import { computed } from 'vue'
import { formatSize, spaceLevelText, spaceRoleText } from '@/constants/space'
import { readUsage } from '@/utils/spaceMaterial'
import SpaceFolder from '@/components/space/SpaceFolder.vue'
import SpaceIcon from '@/components/space/SpaceIcon.vue'

const props = defineProps({
  space: { type: Object, required: true },
  group: { type: String, required: true },
  row: { type: Object, default: null }
})
const icons = { private: 'lock', owned: 'crown', joined: 'team' }
const labels = { private: '私有空间', owned: '我创建的团队', joined: '我加入的团队' }
const name = computed(() => props.space.spaceName?.trim() || '空间 ' + props.space.id)
const base = computed(() => '/space/' + props.space.id)
const role = computed(() => props.group === 'private' ? '创建者' : spaceRoleText(props.space.currentRole))
const used = computed(() => readUsage(props.space.totalSize))
const max = computed(() => readUsage(props.space.maxSize))
const mismatch = computed(() => {
  const billed = readUsage(props.space.totalCount)
  const actual = props.row?.originals
  return actual != null && ((billed != null && billed !== actual) || (!actual && used.value > 0))
})
</script>

<style scoped>
.space-card {
  display: flex; flex-direction: column; min-width: 0; padding: 18px 20px 10px;
  background: var(--lp-surface); border: 1px solid var(--lp-border); border-radius: 18px;
  box-shadow: 0 3px 8px #253a4506; transition: box-shadow 160ms, border-color 160ms;
}
.space-card:focus-within, .space-card:has(.open-card:hover) { border-color: #9bafb8; box-shadow: 0 6px 20px #243b4912; }
.open-card, .quick-actions, .quick-actions a, .file-count p { display: flex; align-items: center; gap: 12px; }
.open-card { border-radius: 8px; min-height: 44px; }
.open-card .folder { width: 54px; }
.space-name {
  font-size: 1.3125rem; line-height: 1.4; font-weight: 650; overflow-wrap: anywhere;
  display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden;
}
.out-arrow { flex: none; margin-left: auto; display: grid; place-items: center; width: 32px; height: 32px; background: #eef2f0; color: #3e5462; border-radius: 50%; }
.open-card:hover { color: var(--lp-accent); }
.open-card:hover .out-arrow { color: white; background: var(--lp-accent); }
.ownership { margin: 6px 0 16px; font-size: .875rem; color: var(--lp-text-secondary); }
.file-count { margin-top: auto; padding-block: 0 12px; font-size: .8125rem; font-variant-numeric: tabular-nums; color: var(--lp-text-secondary); overflow-wrap: anywhere; }
.file-count p { justify-content: space-between; gap: 2px 12px; flex-wrap: wrap; }
.file-count strong { color: var(--lp-text-primary); font-size: .9375rem; font-weight: 600; }
.file-count .mismatch { color: var(--lp-warning); }
.quick-actions { border-top: 1px solid #e3e6e3; padding-top: 8px; gap: 8px; flex-wrap: wrap; }
.quick-actions a { min-height: 38px; gap: 6px; padding: 2px 8px; font-size: .875rem; color: var(--lp-accent-strong); border-radius: 8px; }
.quick-actions a:first-child { margin-left: -6px; }
.quick-actions a:hover { background: var(--lp-accent-soft); }
@media (max-width: 980px), (max-height: 690px) {
  .space-card { padding: 12px 14px 8px; }
  .open-card { gap: 8px; }
  .open-card .folder { width: 42px; }
  .space-name { font-size: 1.125rem; }
  .out-arrow { width: 26px; height: 26px; }
  .ownership { margin: 3px 0 12px; font-size: .8125rem; }
  .quick-actions { padding-top: 5px; gap: 4px; }
}
@media (max-width: 767px) {
  .quick-actions a { min-height: 44px; }
}
@media (min-width: 721px) and (max-width: 800px) {
  .out-arrow { display: none; }
}
@media (pointer: coarse) {
  .quick-actions a { min-height: 44px; }
}
</style>
