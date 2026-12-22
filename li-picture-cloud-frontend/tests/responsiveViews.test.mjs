import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { fileURLToPath, URL } from 'node:url'
import { join } from 'node:path'

const root = fileURLToPath(new URL('../', import.meta.url))
const read = path => readFileSync(join(root, path), 'utf8')

test('public views define phone layouts', () => {
  for (const file of [
    'components/HeroSection.vue',
    'components/PictureList.vue',
    'views/HomeView.vue',
    'views/LoginView.vue',
    'views/RegisterView.vue',
    'views/GalleryView.vue'
  ]) {
    assert.match(read(`src/${file}`), /@media \(max-width: 767px\)/, file)
  }
  assert.match(read('src/components/PictureList.vue'), /@media \(hover: none\)/)
  // RouterLink 的原生链接处理 Enter。保留旧空格快捷键，编辑等按钮在链接外，实键在 C1 复验。
  const card = read('src/components/PictureList.vue').match(/<RouterLink\b[^>]*class="picture-link"[\s\S]*?<\/RouterLink>/)?.[0]
  assert.match(card, /:to="'\/picture\/' \+ pic\.id"/)
  assert.match(card, /@keydown\.space\.self\.prevent="\$event\.currentTarget\.click\(\)"/)
  assert.doesNotMatch(card, /@keydown\.enter|<button|<input|<slot/)
  assert.match(read('src/views/GalleryView.vue'), /grid-template-columns:\s*1fr/)
})

test('picture workflows define phone-safe modals and editor regions', () => {
  for (const file of [
    'views/PictureDetailView.vue',
    'views/PictureUploadView.vue',
    'components/ShareModal.vue',
    'components/ImageEditModal.vue',
    'components/ImageEditor.vue'
  ]) {
    assert.match(read(`src/${file}`), /@media \(max-width: 767px\)/, file)
  }
  assert.match(read('src/components/ImageEditor.vue'), /overflow-x:\s*auto|flex-wrap:\s*wrap/)
  assert.match(read('src/components/ImageEditModal.vue'), /safe-area-inset-bottom/)
})

test('空间管理、上传和创建空间用素材标注共享的数量额度', () => {
  const manage = read('src/views/SpaceManageView.vue')
  const upload = read('src/views/PictureUploadView.vue')
  const create = read('src/views/SpaceCreateView.vue')
  assert.match(manage, /<span>素材<\/span>\s*<span>{{ sp\.totalCount }} \/ {{ sp\.maxCount }}/)
  assert.match(upload, /（{{ sp\.totalCount }}\/{{ sp\.maxCount }} 个素材）/)
  assert.match(create, /最多素材数/)
  assert.match(create, /title="图片和文档各算 1 个"/)
  assert.doesNotMatch(manage, /<span>图片<\/span>/)
  assert.doesNotMatch(upload, /{{ sp\.maxCount }} 张(?:图片)?）/)
  assert.doesNotMatch(create, /最多图片数/)
})

test('找回结果只在 PDF 分支提供查看链接，并保留每页入口', () => {
  const view = read('src/views/RecallView.vue')
  const pdf = view.match(/<template v-if="item\.kind === 'PDF'">([\s\S]*?)<\/template>/)?.[1]
  assert.ok(pdf)
  assert.match(pdf, /v-if="primaryPageLink\(item\)"/)
  assert.match(pdf, /:to="primaryPageLink\(item\)"[\s\S]*?>\s*查看\s*<\/RouterLink>/)
  assert.match(pdf, /:to="pageLink\(item\.documentId,\s*page\.pageNo\)"/)
  assert.doesNotMatch(view.replace(pdf, ''), /primaryPageLink\(item\)/)
})

test('space and AI surfaces define phone layouts', () => {
  for (const file of [
    'views/MySpaceView.vue',
    'views/SpaceCreateView.vue',
    'views/SpaceManageView.vue',
    'views/SpaceDetailView.vue',
    'components/space/SpaceCard.vue',
    'components/space/SpaceMemberPanel.vue',
    'components/AiAgentPanel.vue',
    'views/CompanionView.vue',
    'components/companion/CompanionStats.vue',
    'components/companion/CompanionPicturePicker.vue',
    'components/companion/CompanionMessageBubble.vue',
    'components/companion/CompanionGrowthTimeline.vue',
    'components/companion/CompanionMoodPanel.vue',
    'components/companion/CompanionRelationshipPanel.vue',
    'components/companion/CompanionMemoryPanel.vue',
    'components/companion/CompanionChatPanel.vue'
  ]) {
    assert.match(read(`src/${file}`), /@media \(max-width: 767px\)/, file)
  }
  assert.match(read('src/components/space/SpaceMemberPanel.vue'), /width:\s*100%/)
  assert.match(read('src/components/AiAgentPanel.vue'), /overflow-x:\s*auto|flex-wrap:\s*wrap/)
})

test('admin tables and analytics have phone contracts', () => {
  const users = read('src/views/AdminUserView.vue')
  const pictures = read('src/views/PictureManageView.vue')
  const analyze = read('src/views/SpaceAnalyzeView.vue')
  assert.match(users, /data-label="账号"/)
  assert.match(pictures, /data-label="审核状态"/)
  assert.match(users, /@media \(max-width: 767px\)/)
  assert.match(pictures, /@media \(max-width: 767px\)/)
  assert.match(analyze, /@media \(max-width: 767px\)/)
  assert.match(analyze, /grid-template-columns:\s*1fr/)
})

test('图片详情页两栏不会把图片挤成 0 宽', () => {
  const view = read('src/views/PictureDetailView.vue')
  assert.match(view, /grid-template-columns:\s*minmax\(0,\s*1fr\)\s+minmax\(0,\s*1fr\)/)
  assert.match(view, /\.actions\s*\{[^}]*flex-wrap:\s*wrap/)
  assert.match(view, /@media \(max-width: 1023px\)[\s\S]*\.detail-layout\s*\{[^}]*grid-template-columns:\s*1fr/)
})
