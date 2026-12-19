import { computed, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { useUserStore } from '@/stores/user'
import { capabilities } from '@/integrations/desktop'

export const useDesktopSession = defineStore('desktopSession', () => {
  const user = useUserStore()
  const sessionKey = ref(null)
  // 仅供内存比对。同账号重登也必须重新确认，不能把旧的就绪状态配给新会话。
  watch([() => user.currentUser, () => user.currentUser?.id, () => user.authReady], ([, id, ready]) => {
    sessionKey.value = ready && id != null && id !== '' ? Symbol() : null
  }, { immediate: true, flush: 'sync' })

  const access = computed(() => {
    if (sessionKey.value == null) return {}
    try {
      const flags = capabilities()
      const devices = flags?.devicesEnabled === true
      return { devices, local: devices && flags.desktopReady === true && flags.readySession === sessionKey.value }
    } catch {
      return {}
    }
  })
  const canManageDevices = computed(() => access.value.devices === true)
  const canUseLocal = computed(() => access.value.local === true)
  return { sessionKey, canManageDevices, canUseLocal }
})
