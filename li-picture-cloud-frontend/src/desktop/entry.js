import { ref } from 'vue'
import { useUserStore } from '@/stores/user'
import { useDesktopSession } from '@/integrations/desktopSession'
import { connectHost } from './host.js'
import { createDesktopLink } from './link.js'
import { createPairing } from './folders/pairing.js'
import { approvePairing } from './devicesApi.js'

const enabled = import.meta.env.VITE_DEVICE_UI_ENABLED === 'true'

export const desktopRoutes = enabled ? [
  { key: 'devices', load: () => import('./Devices.vue') },
  { key: 'folders', load: () => import('./Folders.vue') }
] : undefined

export let link
export let pairing
export const resultsEpoch = enabled ? ref(0) : undefined
export const capabilities = enabled ? () => ({
  devicesEnabled: true,
  desktopReady: link?.ready === true,
  readySession: link?.readySession
}) : undefined

// W0 calls this after installing Pinia. A normal browser can only manage devices.
export const startDesktop = enabled ? () => {
  const host = connectHost(window)
  link = createDesktopLink({ host, user: useUserStore(), session: useDesktopSession(), resultsEpoch })
  pairing = createPairing(link, approvePairing)
} : undefined
