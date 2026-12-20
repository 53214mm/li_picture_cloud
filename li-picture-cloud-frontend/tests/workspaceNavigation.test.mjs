import test from 'node:test'
import assert from 'node:assert/strict'
import * as navigation from '../src/constants/navigation.js'
import * as shell from '../src/constants/shell.js'

test('only the five approved routes in the authenticated shell use the new toolbar', () => {
  const names = Object.keys(shell.shellMeta).filter(name => shell.usesWorkspaceToolbar(name))
  assert.deepEqual(names.sort(), ['document-detail', 'my-space', 'picture-detail', 'recall', 'space-detail'])
  assert.equal(shell.usesWorkspaceToolbar('desktop-folders'), false)
  assert.equal(shell.usesWorkspaceToolbar(undefined), false)
  assert.equal(shell.shellMeta['picture-detail'].layout, 'adaptive')
})

test('picture highlight requires an approved public image or current space read permission', () => {
  const section = shell.pictureToolbarSection
  const read = ['picture:view']
  assert.equal(section({ spaceId: null, reviewStatus: 1 }, []), 'gallery')
  for (const spaceId of [31, '9007199254740999']) {
    assert.equal(section({ spaceId, reviewStatus: 1 }, read), 'spaces')
    assert.equal(section({ spaceId }), '')
    assert.equal(section({ spaceId }, ['picture:edit']), '')
  }
  for (const picture of [null, {}, { reviewStatus: 1 }, { spaceId: null }, { spaceId: null, reviewStatus: 0 },
    { spaceId: null, reviewStatus: 2 }, { spaceId: 0 }, { spaceId: 'bad' }, { spaceId: Number.MAX_SAFE_INTEGER + 1 }]) {
    assert.equal(section(picture, read), '')
  }
})

for (const isAdmin of [false, true]) {
  for (const companionEnabled of [false, true]) {
    for (const size of ['wide', 'compact', 'narrow']) {
      test(`workspace links are unique and scoped: ${size} admin=${isAdmin} companion=${companionEnabled}`, () => {
        const { primary, tools, actions } = navigation.buildWorkspaceNavigation({ isAdmin, companionEnabled, size })
        const links = [...primary, ...tools, ...actions]
        const expected = [
          '/space/my', '/gallery', '/upload', '/spaces', '/space/analyze',
          ...(companionEnabled ? ['/companion', '/model-gateway'] : []),
          ...(isAdmin ? ['/admin/pictures', '/admin/users'] : [])
        ]
        assert.deepEqual(links.map(link => link.to).sort(), expected.sort())
        const label = (group, to) => group.find(link => link.to === to)?.label
        assert.equal(label(primary, '/space/my'), '我的空间')
        assert.equal(label(primary, '/gallery'), '公共图库')
        assert.equal(label(tools, '/spaces'), '空间管理')
        assert.equal(label(tools, '/space/analyze'), '空间分析')
        if (companionEnabled) {
          assert.equal(label(size === 'wide' ? primary : tools, '/companion'), '伙伴')
          assert.equal(label(tools, '/model-gateway'), '模型连接')
        }
        assert.equal(label(size === 'narrow' ? tools : actions, '/upload'), '图库上传')
      })
    }
  }
}
