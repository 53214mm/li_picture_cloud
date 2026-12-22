<template>
  <div class="picture-list">
    <!-- 工具栏：搜索 + 筛选 + 操作 -->
    <div class="toolbar" role="search" aria-label="本空间图片筛选">
      <div class="toolbar-row">
        <div class="search-box-inline">
          <input
            v-model="searchText"
            class="input"
            type="search" aria-label="本空间图片名称或简介" placeholder="搜索图片名称或简介…"
            @keyup.enter="$emit('search', searchText)"
          />
          <button class="btn btn-primary" @click="$emit('search', searchText)">搜索</button>
        </div>
      </div>
      <div class="filter-row">
        <select v-model="category" aria-label="图片分类" class="input filter-select" @change="$emit('filter-change', filters)">
          <option value="">全部分类</option>
          <option v-for="c in categoryList" :key="c" :value="c">{{ c }}</option>
        </select>
        <select v-model="picFormat" aria-label="图片格式" class="input filter-select" @change="$emit('filter-change', filters)">
          <option value="">全部格式</option>
          <option value="jpg">JPG</option>
          <option value="jpeg">JPEG</option>
          <option value="png">PNG</option>
          <option value="webp">WEBP</option>
        </select>
        <select v-model="sortOrder" aria-label="图片排序" class="input filter-select" @change="$emit('filter-change', filters)">
          <option value="descend">最新优先</option>
          <option value="ascend">最早优先</option>
        </select>
      </div>
    </div>

    <!-- 加载中 -->
    <div v-if="loading" class="loading" role="status">正在加载图片…</div>
    <div v-if="error" class="list-error" role="alert">
      <p>{{ error }}</p>
      <p v-if="pictures.length">正在显示上次成功加载的图片。</p>
      <button type="button" class="btn btn-outline btn-sm" :disabled="loading" @click="$emit('retry')">重新加载图片</button>
    </div>

    <p v-if="retryError" class="list-error" role="alert">{{ retryError }}</p>

    <!-- 空状态 -->
    <div v-if="!loading && !error && pictures.length === 0" class="empty-state">
      <p>{{ emptyText }}</p>
      <button v-if="filtered" class="btn btn-outline" @click="clearFilters">清除筛选</button>
    </div>

    <div v-if="pictures.length" class="gallery-grid">
      <article v-for="pic in pictures" :key="pic.id" class="gallery-card">
        <RouterLink class="picture-link" :to="'/picture/' + pic.id" :aria-label="'查看图片：' + (pic.name || '未命名')"
                    draggable="false" @keydown.space.self.prevent="$event.currentTarget.click()">
          <div class="preview">
            <img v-if="(pic.thumbnailUrl || pic.url) && !broken.has(pic.id)" :src="pic.thumbnailUrl || pic.url"
                 :alt="pic.name || '图片'" class="card-img" loading="lazy" draggable="true"
                 @dragstart="interaction.startDrag($event, pic)" @dragend="interaction.cancelDrag" @error="broken.add(pic.id)" />
            <span v-else>暂无预览</span>
          </div>
          <h3 class="card-name" :title="pic.name">{{ pic.name || '未命名' }}<SpaceIcon name="open" /></h3>
        </RouterLink>
        <div class="card-info">
          <span>{{ metadata(pic) }}</span>
          <button v-if="broken.has(pic.id)" class="btn btn-sm btn-outline" @click="broken.delete(pic.id)">重新加载预览</button>
          <div v-if="statusOf(pic)" class="recall-status">
            <span :class="statusOf(pic).tone">{{ statusOf(pic).label }}</span>
            <button v-if="canRetry && statusOf(pic).canRetry" class="btn btn-outline btn-sm"
                    :aria-label="'重试整理 ' + pic.name" :disabled="retrying.has(pic.id)" @click="retryRecall(pic)">重试</button>
          </div>
        </div>
        <p v-if="pic.user" class="card-meta">{{ pic.user.userName }} · {{ formatDate(pic.createTime) }}</p>
        <div v-if="pic.tags?.length" class="card-tags">
          <span v-for="tag in pic.tags.slice(0, 3)" :key="tag">{{ tag }}</span>
        </div>
        <div v-if="selectable" class="card-check">
          <input type="checkbox" :aria-label="'选择 ' + pic.name" :checked="isSelected(pic.id)" @change="$emit('toggle-select', pic.id)" />
        </div>
        <div v-if="showActions" class="card-actions">
          <slot name="actions" :picture="pic"></slot>
        </div>
      </article>
    </div>

    <!-- 分页 -->
    <nav class="pagination" v-if="totalPages > 1" aria-label="图片分页">
      <button class="btn btn-outline btn-sm" :disabled="currentPage <= 1" @click="$emit('page-change', currentPage - 1)">上一页</button>
      <span>第 {{ currentPage }} / {{ totalPages }} 页 (共 {{ total }} 张)</span>
      <button class="btn btn-outline btn-sm" :disabled="currentPage >= totalPages" @click="$emit('page-change', currentPage + 1)">下一页</button>
      <span class="jumper">跳至
        <input
          v-model.number="jumpInput"
          type="number" min="1" :max="totalPages" aria-label="跳至图片页" class="input jump-input"
          @keyup.enter="handleJump"
          placeholder="页数"
        />
        页
        <button class="btn btn-outline btn-sm" @click="handleJump">跳转</button>
      </span>
    </nav>
  </div>
</template>

<script setup>
import { ref, computed, onBeforeUnmount } from 'vue'
import { recallStatusView } from '@/utils/recallStatus'
import { retryPictureRecall } from '@/api/recall'
import { isAccessDenied } from '@/utils/spaceMaterial'
import SpaceIcon from '@/components/space/SpaceIcon.vue'
import { useCompanionInteractionStore } from '@/stores/companionInteraction'
import { formatDate } from '@/utils/date'
const interaction = useCompanionInteractionStore()

const props = defineProps({
  pictures: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  total: { type: Number, default: 0 },
  current: { type: Number, default: 1 },
  pageSize: { type: Number, default: 12 },
  categoryList: { type: Array, default: () => [] },
  emptyText: { type: String, default: '暂无图片' },
  filtered: Boolean,
  canRetry: Boolean,
  showActions: { type: Boolean, default: false },
  selectable: { type: Boolean, default: false },
  selectedIds: { type: Array, default: () => [] }
})

const emit = defineEmits(['search', 'filter-change', 'page-change', 'toggle-select', 'retry', 'refreshed', 'accessDenied'])

const broken = ref(new Set())
const retrying = ref(new Set())
const retryError = ref('')
let active = true
onBeforeUnmount(() => { active = false })

function metadata(pic) {
  const format = pic.picFormat?.toUpperCase()
  const size = pic.picWidth && pic.picHeight && (pic.picWidth + ' × ' + pic.picHeight)
  return [format, size, pic.category].filter(Boolean).join(' · ')
}

function statusOf(pic) {
  return recallStatusView(pic.recallStatus)
}

async function retryRecall(pic) {
  if (!props.canRetry || retrying.value.has(pic.id) || !statusOf(pic)?.canRetry) return
  retrying.value.add(pic.id)
  retryError.value = ''
  try {
    await retryPictureRecall(pic.id)
    if (active) emit('refreshed')
  } catch (error) {
    if (!active) return
    if (isAccessDenied(error)) emit('accessDenied')
    else retryError.value = error.message || '重试失败，请稍后再试'
  } finally {
    retrying.value.delete(pic.id)
  }
}

const searchText = ref('')
const category = ref('')
const picFormat = ref('')
const sortOrder = ref('descend')
const jumpInput = ref(null)

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / props.pageSize)))
const currentPage = computed(() => props.current)

const filters = computed(() => ({
  searchText: searchText.value,
  category: category.value,
  picFormat: picFormat.value,
  sortOrder: sortOrder.value
}))

function handleJump() {
  const page = jumpInput.value
  if (Number.isInteger(page) && page >= 1 && page <= totalPages.value) {
    emit('page-change', page)
    jumpInput.value = null
  }
}

function isSelected(id) {
  return props.selectedIds.includes(id)
}

function clearFilters() {
  searchText.value = category.value = picFormat.value = ''
  emit('filter-change', filters.value)
}
</script>

<style scoped>
.picture-list { width: 100%; margin-top: 22px; container-type: inline-size; }
.toolbar, .search-box-inline, .filter-row, .card-info, .pagination, .jumper, .recall-status, .card-tags { display: flex; align-items: center; gap: 8px; }
.toolbar { margin-bottom: 22px; flex-wrap: wrap; }
.toolbar-row { flex: 1 1 462px; min-width: 0; }
.search-box-inline .input { flex: 1 1 auto; }
.toolbar .input, .jumper .input { min-height: 44px; padding: 8px 12px; border: 1px solid var(--lp-border-strong); color: var(--lp-text-primary); font-size: .875rem; background-color: var(--lp-surface-elevated); }
.toolbar .input::placeholder { color: var(--lp-text-tertiary); }
.filter-row { flex: 1 0 auto; flex-wrap: wrap; max-width: 100%; }
.filter-select { flex: 1 1 104px; min-width: 104px; }
.loading, .empty-state, .list-error { font-size: .9375rem; padding: 24px; text-align: center; color: var(--lp-text-secondary); }
.empty-state { background: var(--lp-surface); border: 1px solid var(--lp-border); border-radius: 18px; padding-block: 52px; }
.empty-state .btn { margin-top: 16px; }
.list-error { justify-content: center; overflow-wrap: anywhere; }
.gallery-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 20px; }
.gallery-card { position: relative; min-width: 0; background: var(--lp-surface); border-radius: 16px; border: 1px solid var(--lp-border); padding-bottom: 16px; overflow-wrap: anywhere; }
.picture-link { display: block; border-radius: 16px; }
.preview { display: grid; place-items: center; border-radius: 15px 15px 0 0; overflow: hidden; aspect-ratio: 1.58; background: #ebeeee; color: var(--lp-text-secondary); }
.card-img { width: 100%; height: 100%; min-width: 0; min-height: 0; object-fit: contain; }
.card-name { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 16px 18px 0; font-size: 1.0625rem; line-height: 1.5; }
.picture-link:hover .card-name { color: var(--lp-accent); text-decoration: underline; }
.card-meta, .card-info, .card-tags { font-size: .8125rem; margin: 8px 18px 0; color: var(--lp-text-secondary); }
.card-info, .card-tags { flex-wrap: wrap; }
.card-tags span { background: var(--lp-bg-subtle); padding: 2px 7px; border-radius: 6px; }
.recall-status { margin-left: auto; }
.recall-status .btn { background: var(--white); color: var(--black); border-color: var(--lp-border); }
.recall-status .btn:hover { background: var(--lp-accent-soft); border-color: var(--lp-accent); }
.recall-status .btn:focus-visible { outline: 2px solid var(--lp-accent); outline-offset: 2px; }
.ok { color: var(--lp-success); }
.pending { color: var(--lp-warning); }
.error { color: var(--lp-danger); }
.card-actions, .card-check { position: absolute; top: 10px; right: 10px; display: flex; gap: 6px; border-radius: 10px; }
.card-check { background: var(--lp-surface); padding: 8px; }
.card-check input { width: 22px; height: 22px; accent-color: var(--lp-accent); cursor: pointer; }
.gallery-card:has(.card-check :checked) { box-shadow: 0 0 0 2px var(--lp-accent); }
@media (hover: hover) and (min-width: 768px) {
  .card-actions { opacity: 0; pointer-events: none; }
  .gallery-card:hover .card-actions, .gallery-card:focus-within .card-actions { opacity: 1; pointer-events: auto; }
}
@media (hover: none) {
  .card-actions :slotted(button), .card-check, .card-info .btn { min-width: 44px; min-height: 44px; }
  .card-check { justify-content: center; }
}
.pagination { margin: 28px auto; gap: 12px; flex-wrap: wrap; justify-content: center; font-size: .875rem; font-variant-numeric: tabular-nums; }
.jumper .jump-input { width: 76px; min-height: 38px; }
@container (max-width: 900px) {
  .gallery-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@container (max-width: 820px) {
  .filter-row { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .filter-select { min-width: 0; }
  .toolbar .filter-select { padding-inline: 6px; }
}
@media (max-width: 767px) {
  .toolbar-row { flex-basis: 100%; }
  .gallery-grid { gap: 14px; }
  .pagination .btn, .recall-status .btn { min-height: 44px; }
}
@media (max-width: 600px) {
  .gallery-grid { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 480px) {
  .search-box-inline { flex-direction: column; align-items: stretch; }
  .pagination { gap: 8px; }
  .pagination span:first-of-type { order: -1; width: 100%; text-align: center; }
}
@container (max-width: 316px) {
  .filter-row { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .filter-select:last-child { grid-column: 1 / -1; }
}
</style>
