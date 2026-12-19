// Only copied to src/desktop/entry.js in the isolated Playwright build.
import { h, reactive } from 'vue'
import { useUserStore } from '@/stores/user'
import { useDesktopSession } from '@/integrations/desktopSession'

const flags = reactive({ devicesEnabled: false, desktopReady: false, readySession: null, unavailable: false })
const loads = []
const previews = []
const sessions = new Map()
const pending = []
export const desktopRoutes = [['devices', '模拟设备'], ['folders', '模拟本机文件夹']].map(([key, title]) => ({
  key, load: async () => {
    loads.push(key)
    return { render: () => h('h1', title) }
  }
}))

export function capabilities() {
  if (flags.unavailable) throw new Error('模拟能力不可用')
  return flags
}

export function requestPreview(item, { userId, signal }) {
  previews.push({ userId, assetId: item.assetId, signal })
  return new Promise(resolve => pending.push(resolve))
}

globalThis.desktopMock = {
  set(values) { Object.assign(flags, values) },
  change(id) { useUserStore().currentUser = id ? { id, userRole: 'user', userName: '测试用户' } : null },
  capture(name) { sessions.set(name, useDesktopSession().sessionKey) },
  confirm(name) {
    const key = sessions.get(name)
    if (!key || key !== useDesktopSession().sessionKey) return false
    flags.readySession = key
    flags.desktopReady = true
    return true
  },
  finish(index, url) { pending[index](url) },
  status() {
    const session = useDesktopSession()
    return { loads, ready: flags.desktopReady, matches: !!session.sessionKey && flags.readySession === session.sessionKey,
      local: session.canUseLocal, previews: previews.map(({ userId, assetId, signal }) => [userId, assetId, signal.aborted]) }
  }
}
