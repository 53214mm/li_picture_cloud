import { defineAsyncComponent, ref } from 'vue'
import { useUserStore } from '@/stores/user'
import { useDesktopSession } from '@/integrations/desktopSession'
import { connectHost } from './host.js'
import { createDesktopLink } from './link.js'
import { createPairing } from './folders/pairing.js'
import { approvePairing } from './devicesApi.js'
import { createPreviewQueue } from './preview.js'

const enabled = import.meta.env.VITE_DEVICE_UI_ENABLED === 'true'

export const desktopRoutes = enabled ? [
  { key: 'devices', load: () => import('./Devices.vue') },
  { key: 'folders', load: () => import('./Folders.vue') }
] : undefined

export let link
export let pairing
let previews
export const requestPreview = enabled ? (item, options) => previews?.(item, options) ?? Promise.resolve('') : undefined
// Ordinary searches must keep the source-computer hint, even if the host becomes ready later.
export const pickRecallApi = enabled ? () => null : undefined
export const recallParts = enabled ? { Image: defineAsyncComponent(() => import('./recall/Image.vue')) } : undefined
export const resultsEpoch = enabled ? ref(0) : undefined
export const capabilities = enabled ? () => ({
  devicesEnabled: true,
  desktopReady: link?.ready === true,
  readySession: link?.readySession
}) : undefined

// W0 calls this after installing Pinia. A normal browser can only manage devices.
export const startDesktop = enabled ? () => {
  const host = connectHost(window)
  const user = useUserStore()
  const session = useDesktopSession()
  link = createDesktopLink({ host, user, session, resultsEpoch })
  previews = createPreviewQueue({ link, user, session })
  pairing = createPairing(link, approvePairing)
} : undefined
