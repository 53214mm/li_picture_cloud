import { defineAsyncComponent, h } from 'vue'
import { useDesktopSession } from '@/integrations/desktopSession'

const unavailable = defineAsyncComponent(() => import('@/views/UnavailableView.vue'))
const pages = [
  { key: 'devices', name: 'desktop-devices', path: '/desktop/devices', title: '设备', access: 'canManageDevices' },
  { key: 'folders', name: 'desktop-folders', path: '/desktop/folders', title: '本机文件夹', access: 'canUseLocal' },
  { key: 'download', name: 'desktop-download', path: '/desktop/download', title: 'Windows 桌面端', access: 'canManageDevices', link: false }
]

function protectedPage(page, load) {
  const content = defineAsyncComponent(load)
  return {
    setup() {
      const session = useDesktopSession()
      // 保持路由根节点稳定，撤权时子页立即卸载，不参与外层路由离场动画。
      return () => h('div', [
        session[page.access] ? h(content, { key: session.sessionKey }) : h(unavailable)
      ])
    }
  }
}

const normalizePath = path => path.toLowerCase().replace(/\/+$/, '')

export function buildDesktopRoutes(existing, descriptions) {
  const invalid = () => {
    console.error('桌面路由配置无效，已停用本批扩展')
    return []
  }
  if (!Array.isArray(descriptions)) return invalid()
  const names = new Set(['unavailable', ...existing.map(route => route.name)])
  const paths = new Set(existing.map(route => normalizePath(route.path)))
  const routes = []
  for (const entry of descriptions) {
    const page = pages.find(item => item.key === entry?.key)
    if (!page || typeof entry.load !== 'function' || names.has(page.name) || paths.has(page.path)) return invalid()
    names.add(page.name)
    paths.add(page.path)
    routes.push({
      name: page.name, path: page.path, component: protectedPage(page, entry.load),
      meta: { title: page.title, section: 'spaces', layout: 'app', workspace: 'wide', frame: 'legacy', requiresAuth: true }
    })
  }
  return routes
}

export function desktopLinks(router, session) {
  return pages.filter(page => page.link !== false && router.hasRoute(page.name)
    && router.resolve({ name: page.name }).path === page.path
    && router.resolve(page.path).name === page.name
    && session[page.access])
}
