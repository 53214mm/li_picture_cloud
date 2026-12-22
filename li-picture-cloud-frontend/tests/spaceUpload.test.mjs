import test from 'node:test'
import assert from 'node:assert/strict'
import { exactEntityId } from '../src/utils/entityId.js'
import {
  captureTarget, matchesTarget, checkSpaceFile, isAccessDenied, isUncertainUpload,
  rememberCreatedSpace, createdSpaceFor, materialTab, readUsage, spaceIdentity
} from '../src/utils/spaceMaterial.js'

const id = '9223372036854775806'
const session = { id: '41', userRole: 'user' }
const space = { id, spaceType: 1, userId: '42', spaceName: '考察组' }
const rights = ['picture:view', 'picture:upload']
const MiB = 1024 * 1024

test('C2 capture only a valid fixed target with read and upload permissions in a known session', () => {
  for (const bad of [null, undefined, '', '0', '42a', Number(id), '9223372036854775808']) {
    assert.equal(exactEntityId(bad), null)
    assert.equal(captureTarget({ ...space, id: bad }, session, rights, 'picture'), null)
    assert.equal(captureTarget(space, { id: bad }, rights, 'pdf'), null)
    assert.equal(captureTarget({ ...space, userId: bad }, session, rights, 'document'), null)
  }
  for (const granted of [null, [], ['picture:upload'], ['picture:view']]) {
    assert.equal(captureTarget(space, session, granted, 'picture'), null)
  }
  assert.equal(captureTarget(space, session, rights, 'gallery'), null)
  assert.equal(captureTarget({ ...space, spaceType: 2 }, session, rights, 'picture'), null)
  assert.equal(captureTarget({ ...space, spaceName: '  ' }, session, rights, 'picture'), null)
  const personal = { ...space, spaceType: 0 }
  assert.equal(captureTarget(personal, session, rights, 'picture'), null)
  assert.equal(captureTarget(personal, { ...session, userRole: 'admin' }, rights, 'pdf').spaceId, id)
  assert.equal(captureTarget(personal, { id: personal.userId }, rights, 'picture').spaceId, id)
  assert.equal(captureTarget({ ...space, id: 31 }, session, rights, 'pdf').spaceId, '31')
})

test('C2 compare by login instance, exact ID, owner, type, name, rights and selected kind', () => {
  const original = captureTarget(space, session, rights, 'picture')
  assert.equal(original.spaceId, id)
  const same = (fresh = space, user = session, grants = rights, kind = 'picture') =>
    matchesTarget(original, fresh, user, grants, kind)
  assert.equal(same({ ...space, totalCount: 9 }), true)
  for (const patch of [{ id: '9223372036854775805' }, { spaceName: '改名' }, { spaceType: 0 }, { userId: '99' }]) {
    assert.equal(same({ ...space, ...patch }), false)
  }
  assert.equal(same(space, { ...session }), false)
  assert.equal(same(space, session, ['picture:view']), false)
  assert.equal(same(space, session, rights, 'pdf'), false)
  assert.equal(same(null), false)
})

test('C2 pictures retain the 2 MiB limit before and after editing', () => {
  for (const type of ['image/jpeg', 'image/jpg', 'image/png', 'image/webp']) {
    const file = { type, name: '素材.' + type.split('/')[1], size: 2 * MiB }
    assert.equal(checkSpaceFile(file, 'picture'), '')
    assert.match(checkSpaceFile({ ...file, size: file.size + 1 }, 'picture'), /2/)
  }
  for (const type of ['image/gif', 'text/html', 'application/pdf', '']) {
    assert.ok(checkSpaceFile({ type, name: '图.png', size: 1 }, 'picture'))
  }
  assert.ok(checkSpaceFile({ name: 'a.png', type: 'image/png', size: 0 }, 'picture'))
})

test('C2 PDF-only control, document controls and existing text validation remain distinct', () => {
  const pdf = { name: '甲.PDF', size: 20 * MiB, type: 'application/pdf' }
  for (const kind of ['pdf', 'document']) {
    assert.equal(checkSpaceFile(pdf, kind), '')
    assert.match(checkSpaceFile({ ...pdf, size: pdf.size + 1 }, kind), /20/)
    assert.ok(checkSpaceFile({ ...pdf, type: 'image/jpeg' }, kind))
    assert.ok(checkSpaceFile({ ...pdf, name: '图.jpg' }, kind))
  }
  for (const name of ['笔记.docx', '笔记.md', '笔记.txt']) {
    assert.equal(checkSpaceFile({ name, size: 32 }, 'document'), '')
    assert.ok(checkSpaceFile({ name, size: 32 }, 'pdf'))
    assert.ok(checkSpaceFile({ name, size: 32 }, 'picture'))
  }
  assert.equal(checkSpaceFile({ name: '空.txt', size: 0 }, 'document'), '')
  assert.ok(checkSpaceFile(pdf, 'other'))
})

test('C2 distinguish permission loss and ambiguous results from explicit file or quota errors', () => {
  for (const error of [{ status: 401 }, { status: 403 }, { code: 40100 }, { code: 40101 }, { code: 40300 }]) {
    assert.equal(isAccessDenied(error), true)
  }
  for (const error of [new Error('Network Error'), { status: 502 }, { code: 50000 }, { status: 408 }, { status: 200 }, { status: 200, code: 50001, message: '文档上传失败' }]) {
    assert.equal(isUncertainUpload(error), true)
  }
  for (const error of [{ code: 40000 }, { status: 413 }, { status: 200, code: 40000 },
    ...['空间条数不足', '空间大小不足', '空间额度不足'].map(message => ({ status: 200, code: 50001, message }))]) {
    assert.equal(isAccessDenied(error), false)
    assert.equal(isUncertainUpload(error), false)
  }
})

test('C3 created ID is a hint only for this login, and route intent has two values', () => {
  assert.equal(createdSpaceFor(session), null)
  assert.equal(rememberCreatedSpace(session, id), id)
  assert.equal(createdSpaceFor(session), id)
  assert.equal(createdSpaceFor({ ...session }), null)
  assert.equal(createdSpaceFor(null), null)
  assert.equal(rememberCreatedSpace(session, Number(id)), null)
  assert.equal(createdSpaceFor(session), null)
  assert.equal(materialTab('documents'), 'documents')
  for (const unsafe of [null, undefined, 'pictures', ['documents'], 'https://other.test', 'document', 'upload']) {
    assert.equal(materialTab(unsafe), 'pictures')
  }
})

test('C1 missing usage is unknown, and ownership, team role and the platform role are distinct', () => {
  for (const value of ['', null, undefined, -1, 'NaN', '1e2', 1.5]) assert.equal(readUsage(value), null)
  assert.equal(readUsage('0'), 0)
  assert.equal(readUsage(1390), 1390)
  const row = { spaceId: id, userId: session.id, spaceRole: 'editor', space }
  assert.equal(spaceIdentity(space, session, [row]).role, '编辑者')
  assert.equal(spaceIdentity(space, session, [{ ...row, userId: '43' }]).role, '身份待确认')
  assert.equal(spaceIdentity(space, session, [row, { ...row, spaceRole: 'viewer' }]).role, '身份待确认')
  assert.equal(spaceIdentity(space, { ...session, userRole: 'admin' }, []).role, '平台管理员')
  assert.equal(spaceIdentity(space, { id: '42' }, []).role, '管理员')
  assert.equal(spaceIdentity({ ...space, spaceType: 0 }, { id: '42' }, []).group, '私有空间')
})
