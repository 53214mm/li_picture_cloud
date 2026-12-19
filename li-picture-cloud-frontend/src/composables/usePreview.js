import { readonly, ref, watch } from 'vue'
import { storeToRefs } from 'pinia'
import { useUserStore } from '@/stores/user'
import { useDesktopSession } from '@/integrations/desktopSession'
import { requestPreview } from '@/integrations/desktop'

export function usePreview(item) {
  const user = useUserStore()
  const { sessionKey, canUseLocal } = storeToRefs(useDesktopSession())
  const cardSession = sessionKey.value
  const state = ref('source')
  const src = ref('')

  function snapshot() {
    const current = item.value
    const { kind, origin, assetId, deviceId, sourceStatus } = current
    return {
      current, kind, origin, assetId, deviceId, sourceStatus, session: sessionKey.value,
      thumbnail: origin === 'CLOUD' ? current.thumbnailUrl : '',
      local: origin === 'DEVICE' && canUseLocal.value
    }
  }
  watch(snapshot, async (s, _, onCleanup) => {
    src.value = ''
    state.value = 'source'
    onCleanup(() => { src.value = '' })
    if (!cardSession || s.session !== cardSession || s.kind !== 'IMAGE') return
    if (s.origin === 'CLOUD') {
      src.value = s.thumbnail || ''
      state.value = src.value ? 'ready' : 'empty'
      return
    }
    if (!s.local || !requestPreview) return
    const userId = user.currentUser?.id
    const abort = new AbortController()
    onCleanup(() => abort.abort())
    state.value = 'loading'
    let url
    try {
      url = await requestPreview(s.current, { userId, signal: abort.signal })
    } catch {
      url = ''
    }
    // 即使提供者没有响应取消，旧请求自己的 signal 仍然失效。
    if (abort.signal.aborted || sessionKey.value !== cardSession || user.currentUser?.id !== userId || !canUseLocal.value) return
    src.value = typeof url === 'string' ? url.trim() : ''
    state.value = src.value ? 'ready' : 'source'
  }, { immediate: true, flush: 'sync' })

  return { state: readonly(state), src: readonly(src) }
}
