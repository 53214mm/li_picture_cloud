<template>
  <div class="my-space-page" :data-state="guide.status">
    <p v-if="!identity" role="status">{{ userStore.authReady ? '请先登录后查看空间。' : '正在确认登录状态…' }}</p>
    <div v-else :key="identity.key" class="container">
      <div v-if="result" ref="receipt" class="upload-receipt" role="status" tabindex="-1">
        <template v-if="result.anonymous">
          <span v-if="result.status === 'saved'">文件已存入。访问权限已变化，无法继续核对。</span>
          <span v-else>上传结果尚未确认。访问权限已变化，请勿重复上传。</span>
          <button v-if="guide.status === 'upload-receipt'" class="btn btn-outline btn-sm"
                  @click="startAnother">开始另一笔上传</button>
        </template>
        <template v-else>
          <span v-if="result.status === 'saved'">已存入「{{ recipient?.spaceName }}」。{{ progress }}</span>
          <span v-else>上传结果尚未确认。请先查看「{{ recipient?.spaceName }}」，避免重复上传。</span>
          <span v-if="repeatedName">空间 ID <code>{{ result.id }}</code></span>
          <RouterLink :to="'/space/' + result.id + '?tab=' + result.tab" class="btn btn-outline btn-sm">
            {{ result.tab === 'pictures' ? '核对图片' : '核对文档' }}
          </RouterLink>
        </template>
      </div>
      <WorkspaceGuide ref="guidePanel" :state="guide" :spaces="spaces" :devices="session.canManageDevices" :login="identity">
        <template #upload>
          <WorkspaceFirstUpload ref="upload" :login="identity" :state="guide" :spaces="spaces"
                                :sending="sending" @select="chooseTarget" @denied="denyTarget"
                                @sending="onSending" @settled="settle" />
        </template>
        <template #actions>
          <div class="heading-row">
            <h1 v-if="!fresh">我的空间 <span v-if="state.complete">{{ spaces.length }}</span></h1>
            <div v-if="spaces.length > 1" class="space-tabs" role="group" aria-label="按归属筛选空间">
              <button v-for="(label, key) in filters" :key="key" :aria-pressed="filter === key"
                      @click="filter = key">{{ label }}</button>
            </div>
            <div class="space-actions">
              <RouterLink to="/recall" class="manual">进入绫页找回</RouterLink>
              <RouterLink v-if="manage" to="/spaces" class="btn btn-outline">管理空间</RouterLink>
              <RouterLink v-else to="/space/create" class="btn btn-primary">+ 创建空间</RouterLink>
              <RouterLink v-for="page in desktopPages" :key="page.name" :to="{ name: page.name }"
                          class="btn btn-outline">{{ page.title }}</RouterLink>
            </div>
          </div>
        </template>
      </WorkspaceGuide>

      <div v-if="cards.length" class="space-grid">
        <SpaceCard v-for="{ space, group } in cards" :key="space.id" :space="space" :group="group"
                   :row="counts.get(String(space.id))" />
      </div>
      <div v-else-if="filter !== 'all'" class="empty-box" role="status">
        当前筛选下没有可显示的空间。
        <button class="btn btn-outline" @click="filter = 'all'">查看全部</button>
      </div>
      <div class="read-actions">
        <div v-for="(label, key) in sourcesText" :key="key" :data-testid="key + '-spaces'"
             :aria-busy="sources[key].status === 'loading'">
          <p v-if="sources[key].status === 'loading'" role="status">正在加载{{ label.loading }}…</p>
          <p v-else-if="sources[key].error" role="alert">{{ sources[key].error }}</p>
          <p v-else-if="state.retry.includes(key)" class="notice">{{ label.loading }}需要核对</p>
          <template v-else-if="!state.complete && key === 'owned' && ownerComplete">
            <p v-if="!groups.privateSpaces.length" class="empty-box">你还没有私有空间，可以创建一个用于个人图片管理。</p>
            <p v-if="!groups.ownedTeamSpaces.length" class="empty-box">你还没有创建团队空间。</p>
          </template>
          <p v-else-if="!state.complete && key === 'joined' && sources.joined.data?.length === 0" class="empty-box">你还没有加入其他团队。</p>
          <button :disabled="sending || sources[key].status === 'loading'" @click="reload(key)">{{ label.retry }}</button>
        </div>
        <div v-if="sources.summary.error || state.retry.includes('summary')">
          <p v-if="sources.summary.error" role="alert">{{ sources.summary.error }}</p>
          <button :disabled="sending || sources.summary.status === 'loading'" @click="reload('summary')">重新核对汇总</button>
        </div>
        <p v-if="!fresh" class="user-id">受邀时请提供我的用户 ID <code>{{ identity.userId }}</code></p>
      </div>

      <section v-if="groups.privateSpaces.length" class="ai-section">
        <div class="section-heading">
          <div><h2>AI 助手</h2><p>搜索公开图库、分析图片，或将图片链接保存到私有空间。</p></div>
          <button class="btn btn-outline btn-sm" :disabled="aiPanel?.clearing" @click="aiPanel?.clearHistory()">清空对话</button>
        </div>
        <div class="ai-card"><AiAgentPanel :key="groups.privateSpaces[0].id" ref="aiPanel" :user-id="identity.userId" /></div>
      </section>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useDesktopSession } from '@/integrations/desktopSession'
import { desktopLinks } from '@/router/desktopRoutes'
import { useMyWorkspace } from '@/composables/useMyWorkspace'
import { cancelWorkspaceRecall } from '@/utils/workspaceRecallIntent'
import WorkspaceGuide from '@/components/space/WorkspaceGuide.vue'
import WorkspaceFirstUpload from '@/components/space/WorkspaceFirstUpload.vue'
import SpaceCard from '@/components/space/SpaceCard.vue'
import AiAgentPanel from '@/components/AiAgentPanel.vue'

const router = useRouter()
const userStore = useUserStore()
const session = useDesktopSession()
const desktopPages = computed(() => desktopLinks(router, session))
const { identity, sources, state, groups, ownerComplete, spaces, counts, refresh, select, denied } = useMyWorkspace(userStore, session)
const aiPanel = ref(null)
const filter = ref('all')
const filters = { all: '全部', private: '私有', owned: '我创建的', joined: '我加入的' }
const sourcesText = {
  owned: { loading: '已创建的空间', retry: '重新加载已创建空间' },
  joined: { loading: '加入的团队', retry: '重新加载加入的团队' }
}
const fresh = computed(() => state.value.status === 'no-spaces')
const manage = computed(() => ownerComplete.value && groups.value.privateSpaces.length && groups.value.ownedTeamSpaces.length)
const cards = computed(() => {
  const { privateSpaces, ownedTeamSpaces, joinedTeamSpaces } = groups.value
  const categories = { private: privateSpaces, owned: ownedTeamSpaces, joined: joinedTeamSpaces }
  return Object.entries(categories).flatMap(([group, list]) =>
    filter.value === 'all' || filter.value === group ? list.map(space => ({ space, group })) : [])
})
const upload = ref(null), receipt = ref(null), sending = ref(false)
const guidePanel = ref(null)
const result = shallowRef(null)
let sent = null
const recipient = computed(() => spaces.value.find(s => String(s.id) === result.value?.id))
const repeatedName = computed(() => recipient.value &&
  spaces.value.some(s => s !== recipient.value && s.spaceName === recipient.value.spaceName))
const choosingAnother = ref(false)
const guide = computed(() => {
  const current = state.value
  if (choosingAnother.value && current.status === 'reselect') return { ...current, status: 'choose-target' }
  if (!result.value || current.originals !== 0) return current
  if (!result.value.anonymous) return { ...current, status: 'verify-upload' }
  return current.writableIds.length ? { ...current, status: 'upload-receipt' } : current
})
const progress = computed(() => {
  const row = counts.value.get(result.value?.id)
  if (!state.value.complete || !row?.originals || row.ready == null) return '整理进度待确认。'
  if (state.value.status === 'disabled') return '云素材找回未启用。'
  if (row.preparing > 0) return '空间内还有素材正在整理。'
  if (row.failed > 0) return '空间内有素材整理失败。'
  return row.ready === row.originals ? '空间内的素材已整理。' : '整理进度待确认。'
})
watch(recipient, space => {
  const last = result.value
  if (last && !last.anonymous && (!space || String(space.userId) !== last.owner || space.spaceType !== last.type)) {
    // 仅保留写入结论。即使原成员关系恢复，也不再指回旧目标。
    result.value = { anonymous: true, status: last.status }
    select(null)
  }
})
function startAnother() {
  if (guide.value.status !== 'upload-receipt') return
  choosingAnother.value = true
  result.value = null
  nextTick(() => upload.value?.focusTarget())
}
function chooseTarget(space) {
  choosingAnother.value = false
  select(space)
}
function reload(key) {
  if (sending.value || sources[key].status === 'loading') return
  upload.value?.discard()
  return refresh(key)
}
function onSending(ticket, active) {
  if (ticket.login !== identity.value) return
  if (active) {
    result.value = null
    sent = ticket.token
  }
  if (sent === ticket.token) sending.value = active
}
async function denyTarget(space) {
  const login = identity.value
  sent = null
  await denied(space)
  await nextTick()
  if (login !== identity.value) return
  if (state.value.status === 'reselect') upload.value?.focusTarget()
  else if (!state.value.canFirstUpload) guidePanel.value?.focusStatus()
}
function settle(ticket, status) {
  if (ticket.login !== identity.value || sent !== ticket.token) return
  sent = null
  result.value = {
    status, id: String(ticket.space.id), owner: String(ticket.space.userId), type: ticket.space.spaceType,
    tab: ticket.kind === 'picture' ? 'pictures' : 'documents', sessionKey: ticket.login.sessionKey, token: ticket.token
  }
  refresh()
  nextTick(() => receipt.value?.focus())
}
watch(identity, (_, previous) => {
  if (router.currentRoute.value.name !== 'recall') cancelWorkspaceRecall(previous)
  aiPanel.value?.deactivate()
  upload.value?.discard()
  result.value = sent = null
  choosingAnother.value = false
  sending.value = false
  filter.value = 'all'
}, { flush: 'sync' })
watch(spaces, list => { if (list.length < 2) filter.value = 'all' })
</script>

<style scoped>
.my-space-page { padding: 30px 0 64px; overflow-wrap: anywhere; }
.upload-receipt { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; padding: 16px; border-radius: 12px; background: var(--lp-accent-soft); margin-bottom: 16px; color: var(--lp-accent-strong); }
.container { max-width: calc(var(--lp-content-wide) + 2 * var(--lp-gutter)); }
.heading-row, .space-tabs, .space-actions, .read-actions, .section-heading {
  display: flex; align-items: center; gap: 12px; flex-wrap: wrap;
}
.heading-row { margin: 32px 0 18px; }
.heading-row h1 { font-size: 1.75rem; line-height: 1.4; display: flex; align-items: center; gap: 12px; margin-right: auto; }
h1 span { display: inline-grid; place-items: center; min-width: 28px; min-height: 26px; padding-inline: 7px; color: #485c68; background: #e8ecea; border-radius: 9px; font-size: .875rem; font-weight: 600; }
.space-tabs { gap: 6px; }
.space-tabs button, .read-actions button, .manual { color: var(--lp-accent); font-size: .875rem; min-height: 38px; padding: 4px 12px; border-radius: 9px; }
.space-tabs button[aria-pressed=true], .space-tabs button:hover, .read-actions button:hover, .manual:hover { background: var(--lp-accent-soft); color: var(--lp-accent-strong); }
.space-tabs button[aria-pressed=true] { background: #e3ebf3; font-weight: 650; }
.space-actions { gap: 8px; }
.space-actions a { white-space: nowrap; }
.manual { display: inline-flex; align-items: center; font-weight: 600; }
.space-grid { display: grid; grid-template-columns: repeat(3,minmax(0,1fr)); gap: 20px; }
.read-actions { margin-top: 13px; font-size: .8125rem; color: var(--lp-text-secondary); gap: 6px 16px; }
.read-actions > div { max-width: 100%; }
.read-actions button { text-align: left; font-size: inherit; padding-inline: 4px; }
.read-actions button:disabled { color: var(--lp-text-tertiary); }
.read-actions [role=alert], .notice { color: var(--lp-danger); }
.user-id { margin-left: auto; }
code { user-select: all; font-weight: 600; }
.ai-section { margin-top: 32px; }
.section-heading { justify-content: space-between; margin-bottom: 14px; }
.section-heading p { color: var(--lp-text-secondary); font-size: .875rem; margin-top: 4px; }
.section-heading h2 { font-size: 1.25rem; }
.ai-card { border: 1px solid var(--lp-border); border-radius: 16px; height: 520px; overflow: hidden; background: var(--lp-surface); }
@media (max-width: 980px), (min-width: 721px) and (max-height: 810px) {
  .my-space-page { padding-top: 20px; }
  .heading-row { margin: 23px 0 14px; gap: 10px; }
  .heading-row h1 { font-size: 1.5rem; gap: 8px; }
  .space-grid { gap: 13px; }
  .space-tabs { gap: 3px; }
  .space-tabs button, .manual { padding-inline: 8px; }
}
@media (min-width: 721px) and (max-height: 690px) {
  .my-space-page { padding-top: 12px; }
  .heading-row { margin: 12px 0; }
}
@media (max-width: 767px) {
  .heading-row .space-actions { width: 100%; }
  .ai-card { height: min(70dvh,40rem); min-height: 30rem; }
  .user-id { width: 100%; }
  .manual, .space-tabs button, .read-actions button { min-height: 44px; }
}
@media (max-width: 720px) {
  .space-grid { grid-template-columns: repeat(2,minmax(0,1fr)); }
  .space-tabs { width: 100%; }
  .heading-row { margin: 18px 0 12px; }
}
@media (max-width: 600px) {
  .my-space-page { padding-top: 14px; }
  .space-grid { grid-template-columns: minmax(0,1fr); }
  .space-tabs button { font-size: .8125rem; }
  .read-actions { align-items: flex-start; }
}
</style>
