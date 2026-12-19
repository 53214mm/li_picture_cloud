import { defineConfig } from '@playwright/test'

const baseURL = 'http://127.0.0.1:15276'
export default defineConfig({
  testDir: './e2e',
  testMatch: 'desktop-mock.spec.js',
  workers: 1,
  timeout: 30000,
  projects: [{ name: 'desktop-mock', use: { browserName: 'chromium', baseURL, trace: 'retain-on-failure' } }],
  webServer: {
    command: 'npm run preview -- --host 127.0.0.1 --port 15276 --strictPort',
    url: baseURL, reuseExistingServer: false
  }
})
