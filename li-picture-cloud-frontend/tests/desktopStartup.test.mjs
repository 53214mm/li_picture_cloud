import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { URL } from 'node:url'
import { Buffer } from 'node:buffer'
import { computed } from 'vue'

const read = name => readFileSync(new URL('../src/' + name, import.meta.url), 'utf8')
const moduleUrl = code => 'data:text/javascript;base64,' + Buffer.from(code).toString('base64')
let run = 0

// 运行实际入口和接入模块，只替换 Vite 的文件发现、应用外壳和桌面提供者。
async function boot(extension) {
  const boundary = moduleUrl(`
    export const steps = []
    export const entries = {}
    export default { name: 'router' }
    export const createPinia = () => ({ name: 'pinia' })
    export const createApp = () => ({
      use(plugin) { steps.push(plugin.name) },
      mount(target) { steps.push(target) }
    })
    // ${++run}
  `)
  const { steps, entries, default: router } = await import(boundary)
  if (extension) entries['/src/desktop/entry.js'] = {
    ...extension,
    startDesktop(context) {
      assert.equal(context.router, router)
      steps.push('start')
      return extension.startDesktop(context)
    }
  }
  const mod = moduleUrl(`import { entries as files } from '${boundary}'\n` + read('integrations/desktop.js')
    .replace("from 'vue'", `from '${import.meta.resolve('vue')}'`)
    .replace("import.meta.glob('/src/desktop/entry.js', { eager: true })", 'files'))
  const api = await import(mod)
  const enabled = computed(() => api.capabilities().devicesEnabled === true)
  const before = enabled.value
  const main = read('main.js').replace("import './style.css'", '')
    .replace(/from '([^']+)'/g, (_, path) => `from '${path === '@/integrations/desktop' ? mod : boundary}'`)
  await import(moduleUrl(main))
  return { api, steps, enabled, before }
}

test('W0 无入口时不探测宿主，网页直接挂载', async () => {
  const { api, steps } = await boot()
  assert.deepEqual(steps, ['pinia', 'router', '#app'])
  assert.deepEqual(api.desktopRoutes, [])
  assert.deepEqual(api.recallParts, {})
  assert.equal(api.resultsEpoch.value, 0)
  assert.equal(api.pickRecallApi?.() ?? null, null)
  assert.equal(api.requestPreview, undefined)
})

test('W0 安装路由后启动一次，不等待异步就绪即可挂载', async () => {
  const deferred = Promise.withResolvers()
  const { steps, enabled } = await boot({
    capabilities: () => ({ devicesEnabled: true }),
    startDesktop: () => deferred.promise
  })
  assert.deepEqual(steps, ['pinia', 'router', 'start', '#app'])
  assert.equal(enabled.value, true)
  deferred.resolve()
})

for (const mode of ['同步异常', '迟到拒绝']) {
  test('W0 启动' + mode + '仍挂载并停止使用失败模块的能力', async () => {
    const deferred = Promise.withResolvers()
    const { steps, enabled, before } = await boot({
      capabilities: () => ({ devicesEnabled: true, desktopReady: true }),
      startDesktop() {
        if (mode === '同步异常') throw new Error('模拟失败')
        return deferred.promise
      }
    })
    assert.deepEqual(steps, ['pinia', 'router', 'start', '#app'])
    assert.equal(before, true)
    if (mode === '迟到拒绝') {
      deferred.reject(new Error('模拟失败'))
      await Promise.resolve()
    }
    assert.equal(enabled.value, false)
  })
}
