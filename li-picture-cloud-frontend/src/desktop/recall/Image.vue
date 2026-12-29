<template>
  <template v-if="current">
    <LocalPreview v-if="local" :key="[item.assetId, link.previewEpoch, attempt].join(':')"
                  :item="item" @retry="attempt++" />
    <h2>{{ item.fileName || '本机截图' }}</h2>
    <p v-if="!local" class="source-note">
      <template v-if="device && device !== here && item.deviceName">这张图在电脑「<bdi>{{ item.deviceName }}</bdi>」上，回到那台电脑的桌面端查看。</template>
      <template v-else>回来源电脑查看</template>
    </p>
  </template>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useDesktopSession } from '@/integrations/desktopSession'
import { exactEntityId } from '@/utils/entityId'
import { link } from '../entry.js'
import LocalPreview from './LocalPreview.vue'

defineOptions({ name: 'DesktopRecallImage' })
const props = defineProps({ item: { type: Object, required: true } })
const session = useDesktopSession()
const login = session.sessionKey
const identity = link?.identity
const attempt = ref(0)
const current = computed(() => login && session.sessionKey === login && identity === link?.identity &&
  props.item.kind === 'IMAGE' && props.item.origin === 'DEVICE')
const device = computed(() => exactEntityId(props.item.deviceId))
const here = computed(() => link?.paired && exactEntityId(link.deviceId))
const local = computed(() => session.canUseLocal && device.value && device.value === here.value)
</script>

<style scoped>
h2 { font-size: 1.1rem; overflow-wrap: anywhere; }
.source-note { font-size: .95rem; line-height: 1.65; overflow-wrap: anywhere; }
</style>
