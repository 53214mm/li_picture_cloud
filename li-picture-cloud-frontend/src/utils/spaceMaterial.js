import { SPACE_ROLE, SPACE_TYPE, spaceRoleText } from '../constants/space.js'
import { exactEntityId } from './entityId.js'
import { hasPermission } from './spaceAccess.js'
import { checkDocumentFile, documentFormatOf } from './textDocument.js'

export const materialTab = value => value === 'documents' ? 'documents' : 'pictures'

export function spaceAudience(type) {
  return type === SPACE_TYPE.PRIVATE ? '私有空间，空间所有者和平台管理员可见' : '团队空间，有查看权限的成员和平台管理员可见'
}

export function readUsage(value) {
  if (typeof value === 'string' && /^(0|[1-9]\d*)$/.test(value)) value = Number(value)
  return Number.isSafeInteger(value) && value >= 0 ? value : null
}

// 角色不授予权限。后读到的成员记录与先前授权有冲突时，需重新核对。
export function spaceIdentity(space, user, memberships = [], granted = []) {
  const owner = exactEntityId(space.userId) === exactEntityId(user.id)
  const admin = user.userRole === 'admin'
  if (space.spaceType === SPACE_TYPE.PRIVATE) {
    return { group: '私有空间', role: owner ? '创建者' : admin ? '平台管理员' : '身份待确认', needsReview: !owner && !admin }
  }
  if (owner) return { group: '我创建的团队', role: '管理员' }
  const rows = memberships.filter(row => exactEntityId(row?.spaceId) === exactEntityId(space.id))
  const row = rows.length === 1 ? rows[0] : null
  const member = row && exactEntityId(row.userId) === exactEntityId(user.id) &&
    exactEntityId(row.space?.id) === exactEntityId(space.id) && row.space.spaceType === SPACE_TYPE.TEAM &&
    exactEntityId(row.space.userId) === exactEntityId(space.userId) && Object.values(SPACE_ROLE).includes(row.spaceRole)
  const needsReview = !admin && (!member ||
    (row.spaceRole !== SPACE_ROLE.ADMIN && hasPermission(granted, 'spaceUser:manage')) ||
    (row.spaceRole === SPACE_ROLE.VIEWER && ['picture:upload', 'picture:edit', 'picture:delete'].some(key => hasPermission(granted, key))))
  return {
    needsReview,
    group: member ? '我加入的团队' : '团队空间',
    role: admin ? '平台管理员' : member ? spaceRoleText(row.spaceRole) : '身份待确认'
  }
}

export const isAccessDenied = error => [401, 403].includes(error?.status) ||
  [40100, 40101, 40300].includes(error?.code)

// 空间级请求返回不存在时也必须卸下旧资料。单件编辑失败不代表空间消失。
export const spaceUnavailable = error => isAccessDenied(error) || error?.code === 40400

// 上传可能已落库而客户端没有收到回执。只有明确的请求/业务拒绝可以原地重试。
export function isUncertainUpload({ status, code, message }) {
  if (status === 408 || status >= 500) return true
  // 两条上传路径用同一个操作错误码返回配额不足和其他失败。
  if (code === 50001 && ['空间条数不足', '空间大小不足', '空间额度不足'].includes(message)) return false
  return !(status >= 400 && status < 500 || code >= 40000 && code < 50000)
}

export function captureTarget(space, session, permissions, kind) {
  const spaceId = exactEntityId(space?.id)
  const ownerId = exactEntityId(space?.userId)
  const actorId = exactEntityId(session?.id)
  if (!spaceId || !ownerId || !actorId || !space.spaceName?.trim() ||
      ![SPACE_TYPE.PRIVATE, SPACE_TYPE.TEAM].includes(space.spaceType) ||
      (space.spaceType === SPACE_TYPE.PRIVATE && ownerId !== actorId && session.userRole !== 'admin') ||
      !['picture', 'pdf', 'document'].includes(kind) ||
      !hasPermission(permissions, 'picture:view') || !hasPermission(permissions, 'picture:upload')) return null
  return { session, actorId, spaceId, ownerId, kind, spaceName: space.spaceName, spaceType: space.spaceType }
}

// 写出后名称可以变化，但会话、权限、归属和素材类别仍须有效。
export function sameUploadRecipient(target, next) {
  return !!target && !!next && target.session === next.session && target.actorId === next.actorId &&
    target.spaceId === next.spaceId && target.ownerId === next.ownerId &&
    target.spaceType === next.spaceType && target.kind === next.kind
}

export function matchesTarget(target, space, session, permissions, kind) {
  const next = captureTarget(space, session, permissions, kind)
  return sameUploadRecipient(target, next) && target.spaceName === next.spaceName
}

export function checkSpaceFile(file, kind) {
  if (!file) return '请选择文件'
  if (kind === 'picture') {
    if (!['image/jpeg', 'image/jpg', 'image/png', 'image/webp'].includes(file.type)) return '请选择 JPEG、PNG 或 WebP 图片'
    if (!file.size) return '图片文件为空，请重新选择'
    return file.size > 2 * 1024 * 1024 ? '图片不能超过 2 MiB' : ''
  }
  if (kind !== 'pdf' && kind !== 'document') return '请选择要上传的素材类型'
  const pdf = documentFormatOf(file.name) === 'PDF'
  if (kind === 'pdf' && !pdf) return '请选择 PDF 文件'
  if (pdf && file.type && !['application/pdf', 'application/octet-stream'].includes(file.type)) return '文件类型与 PDF 不符'
  return checkDocumentFile(file)
}

// 登录产生新的 currentUser 实例。同一账号再次登录不继承旧提示，也不写入路由或持久存储。
const created = new WeakMap()
export function rememberCreatedSpace(session, id) {
  const value = exactEntityId(id)
  if (!exactEntityId(session?.id)) return null
  if (value) created.set(session, value)
  else created.delete(session)
  return value
}

export const createdSpaceFor = session => created.get(session) ?? null
