<template>
  <DesktopPage title="设备" icon="computer" :description="description">
    <p v-if="notice" class="dt-callout" role="status">{{ notice }}</p>
    <section class="dt-paper dt-devices" aria-label="绑定的设备" :aria-busy="loading">
      <div v-if="error" class="dt-zero">
        <h2 role="status">{{ error }}</h2>
        <button class="dt-button" type="button" @click="load">重新加载</button>
      </div>
      <div v-else-if="!list" class="dt-zero" role="status">{{ loading ? '正在读取设备…' : '正在核对账号…' }}</div>
      <div v-else-if="!list.length" class="dt-zero">
        <h2>还没有绑定的设备</h2>
        <p class="dt-muted">在桌面端登录并绑定这台电脑后，会显示在这里。</p>
      </div>
      <article v-for="device in list" :key="device.id" class="dt-device">
        <DeviceIcon :name="local(device) ? 'computer' : 'laptop'" :size="27" />
        <div>
          <h2>
            <bdi>{{ device.name }}</bdi>
            <span v-if="local(device)" class="dt-badge">这台电脑</span>
          </h2>
          <p v-if="device.source" class="dt-muted">
            {{ sourceLabel(device.source.status) }} · {{ readyText(device.source.readyCount) }}
          </p>
          <p v-else class="dt-muted">未授权文件夹</p>
          <small>上次连接 {{ lastSeen(device.lastSeenAt) }}</small>
        </div>
        <div class="dt-actions">
          <RouterLink v-if="local(device)" class="dt-button" to="/desktop/folders">本机文件夹</RouterLink>
          <button type="button" class="dt-button dt-danger" :aria-label="'移除设备 ' + device.name"
                  :disabled="loading" @click="open(device, $event.currentTarget)">移除设备</button>
        </div>
      </article>
    </section>
    <p class="dt-muted dt-footnote"><DeviceIcon name="lock" :size="16" />移除一台电脑不会影响其他设备或独立上传的云端副本。</p>
    <RemovalDialog v-if="target" :target="target" @cancel="target = null" @success="removed" />
  </DesktopPage>
</template>

<script setup>
import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { useUserStore } from '@/stores/user'
import { useDesktopSession } from '@/integrations/desktopSession'
import { link } from './entry.js'
import { listDevices } from './devicesApi.js'
import DesktopPage from './DesktopPage.vue'
import DeviceIcon from './DeviceIcon.vue'
import RemovalDialog from './RemovalDialog.vue'

defineOptions({ name: 'DesktopDevices' })
const user = useUserStore()
const session = useDesktopSession()
const list = shallowRef(null)
const loading = ref(false)
const error = ref('')
const notice = ref('')
const target = shallowRef(null)
let generation = 0
let disposed = false
const description = computed(() => {
  const account = user.currentUser
  return '管理「' + (account?.userAccount || account?.userName || account?.id || '当前账号') +
    '」绑定的电脑。旧电脑不在身边也可以移除。'
})
const local = device => session.canUseLocal && link.paired && link.deviceId === device.id
const sourceLabel = status => ({ ACTIVE: '已授权', PAUSED: '已暂停整理', UNAVAILABLE: '来源暂不可用' })[status] || '来源待核对'
const readyText = count => count == null ? '张数待核对' : count.toLocaleString('zh-CN') + ' 张可查'
const date = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
})
function lastSeen(value) {
  const time = typeof value === 'string' ? Date.parse(value) : NaN
  return Number.isFinite(time) ? date.format(time) : '暂无记录'
}

function clear() {
  generation++
  target.value = null
  loading.value = false
  list.value = null
  error.value = ''
  notice.value = ''
}

function open(device, trigger) {
  if (disposed || loading.value || target.value || !list.value?.includes(device)) return
  notice.value = ''
  target.value = { kind: 'device', id: device.id, name: device.name, trigger,
    sourceId: device.source?.id ?? null, count: device.source?.readyCount ?? null, sourceStatus: device.source?.status }
}

function removed(items, reload, alreadyGone) {
  const { id, name } = target.value
  target.value = null
  list.value = (items || list.value).filter(device => device.status === 'ACTIVE' && device.id !== id)
  notice.value = alreadyGone ? '设备『' + name + '』已移除。' : '已移除设备，其他设备和云端副本不受影响。'
  if (reload) load()
}

async function load() {
  if (disposed || loading.value || !session.canManageDevices) return
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const items = await listDevices()
    if (current === generation) list.value = items.filter(device => device.status === 'ACTIVE')
  } catch (e) {
    if (current === generation) {
      list.value = null
      error.value = e.status === 404 ? '设备功能暂未开放' : '暂时无法读取设备列表。'
    }
  } finally {
    if (current === generation) loading.value = false
  }
}

watch(() => session.sessionKey, () => {
  clear()
  load()
}, { immediate: true, flush: 'sync' })
watch(() => link.ready, ready => {
  if (!ready) clear()
  else if (!list.value && !error.value) load()
}, { flush: 'sync' })
watch(() => link.identity, () => { target.value = null }, { flush: 'sync' })
watch(() => link.deviceId, (_, previous) => {
  if (!previous || !link.ready) return
  if (list.value) list.value = list.value.filter(device => device.id !== previous)
  if (!link.revoking) {
    generation++
    loading.value = false
    load()
  }
}, { flush: 'sync' })
onScopeDispose(() => {
  disposed = true
  clear()
})
</script>

<style scoped>
.dt-page .dt-devices { padding-block: 4px; }
.dt-zero { padding: 42px 0; text-align: center; }
.dt-zero .dt-button { margin-top: 18px; }
.dt-device, .dt-footnote { display: flex; align-items: center; gap: 16px; }
.dt-device { padding: 22px 0; }
.dt-device + .dt-device { border-top: 1px solid var(--dt-rule); }
.dt-device > svg { color: var(--dt-action); }
.dt-device > div { min-width: 0; }
.dt-device h2 { font-size: 18px; }
.dt-device .dt-badge { margin-left: 5px; font-size: 12px; vertical-align: middle; }
.dt-device .dt-actions { margin: 0 0 0 auto; flex-shrink: 0; }
.dt-footnote { gap: 7px; }
@media (max-width: 620px) {
  .dt-device { flex-wrap: wrap; gap: 10px; }
  .dt-device > div:first-of-type { flex: 1; }
  .dt-device .dt-actions { width: 100%; justify-content: flex-start; gap: 8px; }
}
</style>
