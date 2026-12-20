import { exactEntityId } from '../utils/entityId.js'

const publicPage = title => ({ title, layout: 'public', frame: 'legacy' })
const workspace = (title, section, width = 'wide', admin = false) => ({
  title, section, layout: 'app', workspace: width, frame: 'legacy',
  requiresAuth: true, requiresAdmin: admin
})

const shellSections = {
  spaces: { label: '空间', to: '/space/my' },
  gallery: { label: '图库', to: '/gallery' },
  tools: { label: '工具' },
  admin: { label: '管理' },
  companion: { label: '伙伴', to: '/companion' }
}

export function buildShellBreadcrumb(meta = {}) {
  const root = shellSections[meta.section]
  if (!root) return meta.title ? [{ label: meta.title }] : []
  if (!meta.title || meta.title === root.label) return [{ label: root.label }]
  return [
    { label: root.label, ...(root.to ? { to: root.to } : {}) },
    { label: meta.title }
  ]
}

// AppLayout is selected only after authentication. Anonymous pictures stay public.
const toolbarRoutes = new Set(['my-space', 'space-detail', 'picture-detail', 'document-detail', 'recall'])
export function usesWorkspaceToolbar(name) {
  return toolbarRoutes.has(name)
}

// A direct detail read can also show an unapproved image. Match the gallery's
// public-list condition. An omitted spaceId is not evidence of public scope.
export const pictureSectionKey = Symbol('pictureSection')
export function pictureToolbarSection(picture, permissions) {
  if (picture?.spaceId === null && picture.reviewStatus === 1) return 'gallery'
  if (exactEntityId(picture?.spaceId) && Array.isArray(permissions) && permissions.includes('picture:view')) return 'spaces'
  return ''
}

// Width is an interface for later migrations; legacy pages retain their own containers.
export const shellMeta = {
  home: publicPage('首页'),
  login: publicPage('登录'),
  register: publicPage('注册'),
  gallery: { title: '图库', section: 'gallery', layout: 'adaptive', workspace: 'fluid', frame: 'legacy' },
  'picture-detail': { title: '图片详情', section: 'gallery', layout: 'adaptive', workspace: 'fluid', frame: 'legacy' },
  'document-detail': workspace('阅读文档', 'spaces'),
  'document-text': workspace('阅读文档', 'spaces'),
  'picture-upload': workspace('上传图片', 'spaces', 'text'),
  spaces: workspace('空间管理', 'spaces'),
  'space-create': workspace('创建空间', 'spaces', 'text'),
  recall: workspace('让绫页找图', 'spaces'),
  'my-space': workspace('我的空间', 'spaces'),
  'space-detail': workspace('空间详情', 'spaces', 'fluid'),
  'space-analyze': workspace('空间分析', 'spaces'),
  companion: workspace('伙伴', 'companion', 'text'),
  'model-gateway': workspace('模型连接', 'tools'),
  'admin-pictures': workspace('图片管理', 'admin', 'wide', true),
  'admin-users': workspace('用户管理', 'admin', 'wide', true)
}
