import { defineConfig } from '@playwright/test'
import { env } from 'node:process'

const baseURL = 'http://127.0.0.1:15277'
const disabled = env.LP_DESKTOP_CHECK_OFF === '1'
const mode = disabled ? 'off' : 'on'
const out = '.vite/desktop-' + mode
const vite = 'node node_modules/vite/bin/vite.js'

export default defineConfig({
  testDir: './e2e',
  testMatch: 'desktop.spec.js',
  workers: 1,
  retries: 0,
  timeout: 45000,
  outputDir: 'test-results/desktop-' + mode,
  projects: [{
    name: 'desktop-' + mode,
    grep: disabled ? /@off/ : /@on/,
    use: { browserName: 'chromium', baseURL, serviceWorkers: 'block', reducedMotion: 'reduce', trace: 'off' }
  }],
  webServer: {
    command: vite + ' build --outDir ' + out + ' && ' + vite + ' preview --host 127.0.0.1 --port 15277 --strictPort --outDir ' + out,
    url: baseURL, reuseExistingServer: false, timeout: 180000,
    env: {
      ...(disabled ? {} : { VITE_DEVICE_UI_ENABLED: 'true' }),
      VITE_CACHE_DIR: out + '-cache',
      VITE_API_PROXY_TARGET: 'http://127.0.0.1:1'
    }
  }
})
