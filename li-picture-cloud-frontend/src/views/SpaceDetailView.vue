<template>
  <div class="space-detail-page">
    <div class="container">
      <!-- 加载中 -->
      <div v-if="loading" class="loading" role="status">正在加载空间…</div>
      <div v-if="spaceError" class="form-error" role="alert">
        <p>{{ spaceError }}</p>
        <button type="button" class="btn btn-outline btn-sm" :disabled="loading" @click="loadSpace">重新加载空间</button>
        <router-link to="/spaces" class="btn btn-outline btn-sm">返回空间列表</router-link>
      </div>

      <!-- 空间不存在 -->
      <div v-if="!loading && !spaceError && !space" class="empty-state">
        <p>未找到空间信息</p>
        <router-link to="/spaces" class="btn btn-outline">返回空间列表</router-link>
      </div>

      <template v-if="space">
        <!-- 空间信息头 -->
        <div class="space-header">
          <div class="space-top">
            <div>
              <div class="title-row">
                <h1>{{ space.spaceName }}</h1>
                <span class="badge" :class="'level-' + space.spaceLevel">
                  {{ spaceLevelText(space.spaceLevel) }}
                </span>
                <span class="badge type">{{ spaceTypeText(space.spaceType) }}</span>
                <span v-if="currentRole" class="badge role">{{ spaceRoleText(currentRole) }}</span>
              </div>
              <p class="space-meta" v-if="space.user">
                创建者：{{ space.user.userName }} · {{ formatDate(space.createTime) }}
              </p>
            </div>
            <div class="header-actions">
              <button v-if="materialTab === 'pictures' && canUploadPictures" class="btn btn-primary btn-sm" @click="showUpload = !showUpload">
                {{ showUpload ? '取消上传' : '+ 上传图片' }}
              </button>
              <button v-if="materialTab === 'pictures' && canEditPictures" class="btn btn-outline btn-sm" @click="toggleBatchMode">
                {{ batchMode ? '退出批量' : '批量管理' }}
              </button>
              <button v-if="canManageMembers" class="btn btn-outline btn-sm" @click="showMembers = true">成员管理</button>
              <router-link to="/spaces" class="btn btn-outline btn-sm">返回列表</router-link>
            </div>
          </div>

          <!-- 用量进度条 -->
          <div class="space-meter">
            <div class="meter-item">
              <div class="meter-label">
                <span>素材数量</span>
                <span>{{ space.totalCount }} / {{ space.maxCount }}</span>
              </div>
              <div class="meter-bar">
                <div class="meter-fill count-fill" :style="{ width: countPercent + '%' }"></div>
              </div>
            </div>
            <div class="meter-item">
              <div class="meter-label">
                <span>存储容量</span>
                <span>{{ formatSize(space.totalSize) }} / {{ formatSize(space.maxSize) }}</span>
              </div>
              <div class="meter-bar">
                <div class="meter-fill size-fill" :style="{ width: sizePercent + '%' }"></div>
              </div>
            </div>
          </div>
        </div>

        <!-- 上传面板 -->
        <div v-if="permissionError" class="permission-error" role="alert">
          <p>{{ permissionError }}</p>
          <button type="button" class="btn btn-outline btn-sm" :disabled="loading" @click="loadSpace">重新加载空间权限</button>
        </div>
        <div v-if="canViewPictures" class="upload-tabs" aria-label="素材类型">
          <button :class="{active:materialTab==='pictures'}" :aria-pressed="materialTab==='pictures'" @click="materialTab='pictures'">图片</button>
          <button :class="{active:materialTab==='documents'}" :aria-pressed="materialTab==='documents'" @click="materialTab='documents'">文档</button>
        </div>
        <SpaceDocumentPanel v-if="materialTab==='documents' && canViewPictures" :key="spaceId"
                            :space-id="spaceId" :permissions="permissions" @changed="loadSpace" @access-denied="refreshDocumentAccess" />
        <template v-if="materialTab==='pictures'">
        <div v-if="showUpload && canUploadPictures" class="upload-panel">
          <div class="upload-tabs">
            <button
              :class="{ active: uploadMode === 'file' }"
              @click="uploadMode = 'file'"
            >📁 文件上传</button>
            <button
              :class="{ active: uploadMode === 'url' }"
              @click="uploadMode = 'url'"
            >🔗 URL 上传</button>
          </div>

          <!-- 文件模式 -->
          <div v-if="uploadMode === 'file'" class="upload-drop-zone" @click="fileInput?.click()">
            <input ref="fileInput" type="file" accept="image/jpeg,image/jpg,image/png,image/webp,.jpg,.jpeg,.jpe,.jfif,.png,.webp" hidden @change="onFileChange" />
            <template v-if="uploadFile">
              <img :src="uploadPreview" class="preview-img" />
              <span>{{ uploadFile.name }}</span>
              <button class="btn btn-outline btn-sm" @click.stop="openFileEditor">编辑</button>
              <button class="btn btn-outline btn-sm" @click.stop="clearFile">重新选择</button>
            </template>
            <template v-else>
              <span class="drop-icon">📁</span>
              <p>点击选择文件</p>
            </template>
          </div>

          <!-- URL 模式 -->
          <div v-if="uploadMode === 'url'" class="url-row">
            <input v-model="urlInput" class="input" placeholder="https://example.com/image.jpg" />
          </div>

          <!-- 名称 + 提交 -->
          <div class="upload-form-row">
            <input v-model="uploadName" class="input" placeholder="图片名称（可选）" style="max-width: 240px;" />
            <button
              class="btn btn-primary"
              :disabled="!uploadReady || uploading"
              @click="handleUpload"
            >
              {{ uploading ? '上传中…' : '上传到空间' }}
            </button>
          </div>
          <div v-if="uploadError" class="form-error">{{ uploadError }}</div>
          <div v-if="uploadSuccess" class="form-success">上传成功！</div>
        </div>

        <!-- 批量操作工具栏 -->
        <div v-if="batchMode && selectedIds.length" class="batch-toolbar">
          <span class="batch-count">已选 {{ selectedIds.length }} 张</span>
          <input v-model="batchForm.category" class="input" placeholder="分类" style="max-width:120px" />
          <input v-model="batchForm.tagsStr" class="input" placeholder="标签（逗号分隔）" style="max-width:200px" />
          <input v-model="batchForm.nameRule" class="input" placeholder="命名规则（图片{序号}）" style="max-width:200px" />
          <button class="btn btn-primary btn-sm" :disabled="batchSaving" @click="handleBatchEdit">{{ batchSaving ? '正在应用…' : '应用' }}</button>
          <button class="btn btn-outline btn-sm" @click="selectedIds = []">取消选择</button>
          <span v-if="batchError" class="batch-error">{{ batchError }}</span>
        </div>

        <!-- 全选按钮（批量模式） -->
        <div v-if="batchMode && pictures.length" style="margin-bottom:0.75rem">
          <label style="font-size:0.875rem;cursor:pointer;user-select:none;">
            <input type="checkbox" :checked="allSelected" @change="toggleAll" style="margin-right:0.375rem" />
            全选当前页
          </label>
        </div>

        <!-- 图片列表（复用组件） -->
        <p v-if="canViewPictures && requestedPage !== currentPage && (picLoading || pictureError)" class="picture-page-status" role="status">
          第 {{ requestedPage }} 页尚未加载，当前显示第 {{ currentPage }} 页。
        </p>
        <PictureList
          v-if="canViewPictures"
          :error="pictureError"
          @retry="loadPictures"
          :pictures="pictures"
          :loading="picLoading"
          :total="total"
          :current="currentPage"
          :page-size="12"
          :category-list="categoryList"
          :empty-text="canUploadPictures ? '空间暂无图片，点击上方按钮上传' : '空间暂无图片'"
          :show-actions="(canEditPictures || canDeletePictures) && !batchMode"
          :selectable="batchMode"
          :selected-ids="selectedIds"
          @search="onSearch"
          @filter-change="onFilterChange"
          @page-change="onPageChange"
          @toggle-select="toggleSelect"
        >
          <template #toolbar-actions>
            <span v-if="canEditPictures || canDeletePictures" class="hint-text">鼠标悬停图片查看快捷操作</span>
          </template>
          <template #actions="{ picture }">
            <button v-if="canEditPictures" class="action-btn" @click.stop="openEditDialog(picture)" title="编辑">
              <span class="action-icon">✏️</span>
            </button>
            <button class="action-btn share" @click.stop="openShare(picture)" title="分享">
              <span class="action-icon">🔗</span>
            </button>
            <button v-if="canDeletePictures" class="action-btn danger" @click.stop="handleDeletePic(picture)" title="删除">
              <span class="action-icon">🗑️</span>
            </button>
          </template>
        </PictureList>
        </template>
      </template>
    </div>

    <!-- 分享弹窗 -->
    <ShareModal
      v-if="sharePic?.id != null"
      :visible="showShare"
      :picture-id="sharePic?.id"
      :title="sharePic?.name"
      :image-url="sharePic?.url"
      :thumbnail-url="sharePic?.thumbnailUrl"
      @close="showShare = false"
    />

    <!-- 图片编辑弹窗 -->
    <ImageEditModal
      :visible="showFileEditor"
      :image-src="uploadPreview"
      @close="showFileEditor = false"
      @save="onFileEditSave"
    />

    <SpaceMemberPanel
      v-if="showMembers && canManageMembers"
      :space-id="spaceId"
      :creator-id="space.userId"
      :current-user-id="userStore.currentUser?.id"
      :can-manage="canManageMembers"
      @close="showMembers = false"
    />

    <!-- 编辑图片弹窗 -->
    <div v-if="showEditDialog" class="modal-overlay" @click.self="showEditDialog = false">
      <div class="modal-card">
        <h2>编辑图片</h2>
        <div class="field">
          <label>名称</label>
          <input v-model="editForm.name" class="input" maxlength="128" />
        </div>
        <div class="field">
          <label>简介</label>
          <textarea v-model="editForm.introduction" class="input" rows="3" maxlength="800"></textarea>
        </div>
        <div class="field">
          <label>分类</label>
          <select v-model="editForm.category" class="input">
            <option value="">无</option>
            <option v-for="c in categoryList" :key="c" :value="c">{{ c }}</option>
          </select>
        </div>
        <div class="field">
          <label>标签（逗号分隔）</label>
          <input
            v-model="editForm.tagsStr"
            class="input"
            placeholder="风景, 城市, 夜景"
          />
        </div>
        <div v-if="editError" class="form-error">{{ editError }}</div>
        <div class="form-actions">
          <button class="btn btn-outline" @click="showEditDialog = false">取消</button>
          <button class="btn btn-primary" @click="handleEditSave">保存</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { getSpaceVOById } from '@/api/space'
import { RECALL_POLL_MS, nextRecallPoll } from '@/utils/recallStatus'
import { listPictureVOByPage, editPicture, deletePicture, getPictureTagCategory, editPictureByBatch } from '@/api/picture'
import { uploadPicture } from '@/api/picture'
import request from '@/api/request'
import PictureList from '@/components/PictureList.vue'
import ShareModal from '@/components/ShareModal.vue'
import ImageEditModal from '@/components/ImageEditModal.vue'
import SpaceDocumentPanel from '@/components/space/SpaceDocumentPanel.vue'
import SpaceMemberPanel from '@/components/space/SpaceMemberPanel.vue'
import { getMySpacePermissions, listMyTeamSpaces } from '@/api/spaceUser'
import { SPACE_ROLE, SPACE_TYPE, spaceLevelText, spaceRoleText, spaceTypeText, formatSize, formatDate } from '@/constants/space'
import { hasPermission } from '@/utils/spaceAccess'
import { exactEntityId } from '@/utils/entityId'

const route = useRoute()
const userStore = useUserStore()

// 空间 ID 是 Snowflake 长整型，必须保持 String 避免 JS 精度丢失
const spaceId = computed(() => exactEntityId(route.params.id))
const actorId = computed(() => exactEntityId(userStore.currentUser?.id))
let viewGeneration = 0
let spaceReadGeneration = 0
let pictureReadGeneration = 0
let pictureTimer = null
let pictureDeadline = 0

function stopPicturePolling() {
  clearTimeout(pictureTimer)
  pictureTimer = null
  pictureDeadline = 0
}
let disposed = false
const ownsView = generation => !disposed && generation === viewGeneration

// 空间信息
const materialTab = ref('pictures')
const space = ref(null)
const loading = ref(true)
const spaceError = ref('')
const permissions = ref([])
const permissionError = ref('')
const currentRole = ref('')
const showMembers = ref(false)
const canViewPictures = computed(() => hasPermission(permissions.value, 'picture:view'))
const canUploadPictures = computed(() => hasPermission(permissions.value, 'picture:upload'))
const canEditPictures = computed(() => hasPermission(permissions.value, 'picture:edit'))
const canDeletePictures = computed(() => hasPermission(permissions.value, 'picture:delete'))
const canManageMembers = computed(() => hasPermission(permissions.value, 'spaceUser:manage'))

// 图片列表
const pictures = ref([])
const picLoading = ref(false)
const pictureError = ref('')
const total = ref(0)
const currentPage = ref(1)
const requestedPage = ref(1)
const categoryList = ref([])
const searchText = ref('')
const currentCategory = ref('')
const currentFormat = ref('')
const currentSort = ref('descend')

// 上传
const showUpload = ref(false)
const uploadMode = ref('file')
const fileInput = ref(null)
const uploadFile = ref(null)
const uploadPreview = ref('')
const urlInput = ref('')
const uploadName = ref('')
const uploading = ref(false)
const uploadError = ref('')
const uploadSuccess = ref(false)
const showFileEditor = ref(false)

const uploadReady = computed(() => {
  if (uploadMode.value === 'file') return !!uploadFile.value
  return !!urlInput.value.trim()
})

// 编辑
const showEditDialog = ref(false)
const showShare = ref(false)
const sharePic = ref(null)

// 批量管理
const batchMode = ref(false)
const selectedIds = ref([])
const batchError = ref('')
const batchSaving = ref(false)
const batchForm = reactive({ category: '', tagsStr: '', nameRule: '' })

function toggleBatchMode() {
  batchMode.value = !batchMode.value
  selectedIds.value = []
  batchError.value = ''
}

function toggleSelect(id) {
  const idx = selectedIds.value.indexOf(id)
  if (idx >= 0) selectedIds.value.splice(idx, 1)
  else selectedIds.value.push(id)
}

const allSelected = computed(() => {
  return pictures.value.length > 0 && pictures.value.every(p => selectedIds.value.includes(p.id))
})

function toggleAll() {
  if (allSelected.value) {
    selectedIds.value = []
  } else {
    selectedIds.value = pictures.value.map(p => p.id)
  }
}

async function handleBatchEdit() {
  if (batchSaving.value) return
  batchError.value = ''
  if (!selectedIds.value.length) return
  const id = spaceId.value
  const pictureIds = selectedIds.value.map(exactEntityId)
  if (!id || pictureIds.some(value => !value)) {
    batchError.value = '空间或图片 ID 无效，请重新加载后再试。'
    return
  }
  if (!canEditPictures.value) {
    batchError.value = '当前没有图片编辑权限。'
    return
  }
  const generation = viewGeneration
  const tags = batchForm.tagsStr ? batchForm.tagsStr.split(',').map(t => t.trim()).filter(Boolean) : null
  batchSaving.value = true
  try {
    await editPictureByBatch({
      pictureIdList: pictureIds,
      spaceId: id,
      category: batchForm.category || undefined,
      tags: tags || undefined,
      nameRule: batchForm.nameRule || undefined
    })
    if (!ownsView(generation)) return
    selectedIds.value = []
    batchForm.category = ''
    batchForm.tagsStr = ''
    batchForm.nameRule = ''
    loadPictures()
  } catch (e) {
    if (ownsView(generation)) batchError.value = e.message || '批量编辑失败'
  } finally {
    if (ownsView(generation)) batchSaving.value = false
  }
}
const editError = ref('')
const editForm = reactive({ id: null, name: '', introduction: '', category: '', tagsStr: '' })

const countPercent = computed(() => {
  if (!space.value) return 0
  return space.value.maxCount ? Math.min(100, Math.round((space.value.totalCount / space.value.maxCount) * 100)) : 0
})
const sizePercent = computed(() => {
  if (!space.value) return 0
  return space.value.maxSize ? Math.min(100, Math.round((space.value.totalSize / space.value.maxSize) * 100)) : 0
})

onMounted(() => {
  const generation = viewGeneration
  getPictureTagCategory().then(meta => {
    if (ownsView(generation)) categoryList.value = meta.categoryList || []
  }).catch(() => {})
  loadSpace()
})

watch([spaceId, actorId], () => {
  stopPicturePolling()
  viewGeneration += 1
  spaceReadGeneration += 1
  pictureReadGeneration += 1
  space.value = null
  permissions.value = []
  currentRole.value = ''
  pictures.value = []
  total.value = 0
  currentPage.value = 1
  requestedPage.value = 1
  searchText.value = ''
  currentCategory.value = ''
  currentFormat.value = ''
  currentSort.value = 'descend'
  pictureError.value = ''
  picLoading.value = false
  selectedIds.value = []
  batchMode.value = false
  batchSaving.value = false
  batchError.value = ''
  showUpload.value = false
  showMembers.value = false
  showShare.value = false
  showEditDialog.value = false
  uploading.value = false
  uploadError.value = ''
  uploadSuccess.value = false
  uploadMode.value = 'file'
  urlInput.value = ''
  uploadName.value = ''
  batchForm.category = ''
  batchForm.tagsStr = ''
  batchForm.nameRule = ''
  Object.assign(editForm, { id: null, name: '', introduction: '', category: '', tagsStr: '' })
  editError.value = ''
  sharePic.value = null
  clearFile()
  loadSpace()
}, { flush: 'sync' })

onBeforeUnmount(() => {
  stopPicturePolling()
  disposed = true
  viewGeneration += 1
  spaceReadGeneration += 1
  pictureReadGeneration += 1
})

function refreshDocumentAccess() {
  materialTab.value = 'pictures'
  loadSpace()
}

async function loadSpace() {
  stopPicturePolling()
  const generation = viewGeneration
  const read = ++spaceReadGeneration
  pictureReadGeneration += 1
  picLoading.value = false
  const id = spaceId.value
  loading.value = true
  spaceError.value = ''
  permissionError.value = ''
  permissions.value = []
  currentRole.value = ''
  const active = () => ownsView(generation) && read === spaceReadGeneration
  try {
    if (!id || !actorId.value) throw new Error('空间或账号 ID 无效，请返回空间列表重新进入。')
    const result = await getSpaceVOById(id)
    if (!active()) return
    space.value = result || null
    if (!space.value) {
      pictures.value = []
      total.value = 0
      return
    }
    try {
      const granted = await getMySpacePermissions(id)
      if (!active()) return
      permissions.value = granted || []
    } catch (error) {
      if (!active()) return
      permissionError.value = error.message || '空间权限加载失败，请重新加载。'
      pictures.value = []
      total.value = 0
      selectedIds.value = []
      return
    }
    if (canViewPictures.value) loadPictures()
    else {
      pictures.value = []
      total.value = 0
      selectedIds.value = []
    }
    if (space.value.spaceType === SPACE_TYPE.TEAM) {
      if (String(space.value.userId) === actorId.value) currentRole.value = SPACE_ROLE.ADMIN
      else {
        try {
          const memberships = await listMyTeamSpaces()
          if (active()) currentRole.value = memberships.find(item => String(item.spaceId) === id)?.spaceRole || ''
        } catch (error) {
          if (active()) permissionError.value = error.message || '空间成员身份加载失败，请重新加载。'
        }
      }
    }
  } catch (error) {
    if (active()) spaceError.value = error.message || '空间加载失败，请重新加载。'
  } finally {
    if (active()) loading.value = false
  }
}

async function loadPictures(options) {
  const silent = options?.silent === true
  if (!silent) stopPicturePolling()
  if (!canViewPictures.value || !spaceId.value || !actorId.value) return
  const generation = viewGeneration
  const read = ++pictureReadGeneration
  const active = () => ownsView(generation) && read === pictureReadGeneration
  const page = requestedPage.value
  if (!silent) {
    picLoading.value = true
    pictureError.value = ''
  }
  try {
    const res = await listPictureVOByPage({
      current: page,
      pageSize: 12,
      spaceId: spaceId.value,
      searchText: searchText.value || undefined,
      category: currentCategory.value || undefined,
      picFormat: currentFormat.value || undefined,
      sortField: 'createTime',
      sortOrder: currentSort.value
    })
    if (!active()) return
    pictures.value = res.records || []
    total.value = res.total || 0
    currentPage.value = page
  } catch (error) {
    if (!active()) return
    if (!silent) pictureError.value = error.message || '图片加载失败，请重新加载。'
    if (silent && ([40100, 40101, 40300].includes(error.code) || [401, 403].includes(error.status))) {
      pictures.value = []
      selectedIds.value = []
      total.value = 0
      loadSpace()
    }
  } finally {
    if (active()) {
      if (!silent) picLoading.value = false
      // 短暂网络异常保留当前卡片，仍受同一轮截止时间限制。
      const next = pictureError.value ? 0 : nextRecallPoll(pictures.value, pictureDeadline)
      if (next > 0) {
        pictureDeadline = next
        pictureTimer = setTimeout(() => {
          if (active() && Date.now() < next) loadPictures({ silent: true })
        }, RECALL_POLL_MS)
      } else stopPicturePolling()
    }
  }
}

// ===== 上传 =====
function onFileChange(e) {
  const f = e.target.files[0]
  if (!f) return
  const allowed = ['image/jpeg', 'image/jpg', 'image/png', 'image/webp']
  if (!allowed.includes(f.type)) { uploadError.value = '仅支持 JPG/PNG/WEBP 格式'; return }
  if (f.size > 2 * 1024 * 1024) { uploadError.value = '文件不能超过 2MB'; return }
  uploadError.value = ''
  uploadFile.value = f
  uploadPreview.value = URL.createObjectURL(f)
}

function clearFile() {
  uploadFile.value = null
  uploadPreview.value = ''
  showFileEditor.value = false
  if (fileInput.value) fileInput.value.value = ''
}

function openFileEditor() {
  if (!uploadFile.value) return
  showFileEditor.value = true
}

function onFileEditSave(blob) {
  const newName = uploadFile.value.name.replace(/\.\w+$/, '') + '_edited.png'
  uploadFile.value = new File([blob], newName, { type: 'image/png' })
  uploadPreview.value = URL.createObjectURL(blob)
  showFileEditor.value = false
}

async function handleUpload() {
  if (uploading.value || !canUploadPictures.value || !spaceId.value) return
  const generation = viewGeneration
  const targetSpaceId = spaceId.value
  uploadError.value = ''
  uploadSuccess.value = false
  uploading.value = true
  try {
    if (uploadMode.value === 'file') {
      const fd = new FormData()
      fd.append('file', uploadFile.value)
      fd.append('spaceId', targetSpaceId)
      if (uploadName.value.trim()) fd.append('picName', uploadName.value.trim())
      await uploadPicture(fd)
    } else {
      await request.post('/picture/upload/url', {
        fileUrl: urlInput.value.trim(),
        picName: uploadName.value.trim() || undefined,
        spaceId: targetSpaceId
      })
    }
    if (!ownsView(generation)) return
    uploadSuccess.value = true
    clearFile()
    urlInput.value = ''
    uploadName.value = ''
    setTimeout(() => { if (ownsView(generation)) uploadSuccess.value = false }, 3000)
    loadPictures()
    // 更新空间用量（重新加载空间信息）
    const refreshed = await getSpaceVOById(targetSpaceId)
    if (ownsView(generation)) space.value = refreshed
  } catch (e) {
    if (ownsView(generation)) uploadError.value = e.message || '上传失败'
  } finally {
    if (ownsView(generation)) uploading.value = false
  }
}

// ===== 搜索筛选 =====
function onSearch(text) {
  searchText.value = text
  requestedPage.value = 1
  loadPictures()
}

function onFilterChange(filters) {
  currentCategory.value = filters.category
  currentFormat.value = filters.picFormat
  currentSort.value = filters.sortOrder
  requestedPage.value = 1
  loadPictures()
}

function onPageChange(page) {
  requestedPage.value = page
  loadPictures()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

// ===== 编辑图片 =====
function openEditDialog(pic) {
  editForm.id = pic.id
  editForm.name = pic.name || ''
  editForm.introduction = pic.introduction || ''
  editForm.category = pic.category || ''
  editForm.tagsStr = (pic.tags || []).join(', ')
  editError.value = ''
  showEditDialog.value = true
}

async function handleEditSave() {
  if (!canEditPictures.value) return
  const generation = viewGeneration
  editError.value = ''
  try {
    const tags = editForm.tagsStr
      ? editForm.tagsStr.split(',').map(t => t.trim()).filter(Boolean)
      : []
    await editPicture({
      id: editForm.id,
      name: editForm.name || undefined,
      introduction: editForm.introduction || undefined,
      category: editForm.category || undefined,
      tags
    })
    if (!ownsView(generation)) return
    showEditDialog.value = false
    loadPictures()
  } catch (e) {
    if (ownsView(generation)) editError.value = e.message || '保存失败'
  }
}

// ===== 删除图片 =====
function openShare(pic) {
  sharePic.value = pic
  showShare.value = true
}

async function handleDeletePic(pic) {
  if (!canDeletePictures.value || !spaceId.value) return
  const generation = viewGeneration
  const targetSpaceId = spaceId.value
  if (!confirm(`确定删除图片"${pic.name || '未命名'}"吗？`)) return
  try {
    await deletePicture(pic.id)
    if (!ownsView(generation)) return
    loadPictures()
    // 更新空间用量
    const refreshed = await getSpaceVOById(targetSpaceId)
    if (ownsView(generation)) space.value = refreshed
  } catch (e) {
    if (ownsView(generation)) alert(e.message || '删除失败')
  }
}
</script>

<style scoped>
.space-detail-page { padding: 3rem 0 5rem; }
.picture-page-status { margin-block: 1rem; color: var(--gray-600); }
.loading { text-align: center; padding: 4rem 0; color: var(--gray-400); }
.empty-state { text-align: center; padding: 5rem 0; color: var(--gray-400); }
.empty-state p { margin-bottom: 1rem; font-size: 1.125rem; }

/* 空间信息头 */
.space-header { margin-bottom: 2rem; }
.space-top { display: flex; justify-content: space-between; align-items: flex-start; gap: 1rem; flex-wrap: wrap; margin-bottom: 1.25rem; }
.title-row { display: flex; align-items: center; gap: 0.75rem; }
.title-row h1 { font-size: 2rem; font-weight: 700; letter-spacing: -0.04em; }
.badge { padding: 0.2rem 0.75rem; font-size: 0.75rem; font-weight: 600; background: var(--black); color: var(--white); }
.badge.level-1 { background: var(--blue); }
.badge.level-2 { background: var(--red); }
.space-meta { color: var(--gray-600); font-size: 0.875rem; margin-top: 0.25rem; }
.header-actions { display: flex; gap: 0.5rem; }
.btn-sm { padding: 0.5rem 1.25rem; font-size: 0.75rem; }

/* 进度条 */
.space-meter { display: flex; gap: 2rem; }
.meter-item { flex: 1; display: flex; flex-direction: column; gap: 0.25rem; }
.meter-label { display: flex; justify-content: space-between; font-size: 0.8125rem; font-weight: 500; }
.meter-bar { height: 6px; background: var(--gray-100); border-radius: 3px; overflow: hidden; }
.meter-fill { height: 100%; border-radius: 3px; transition: width 0.3s; }
.count-fill { background: var(--blue); }
.size-fill { background: var(--yellow); }

/* 上传面板 */
.upload-panel { border: 2px solid var(--black); padding: 1.5rem; margin-bottom: 2rem; background: var(--gray-100); }
.upload-tabs { display: flex; border: 2px solid var(--black); margin-bottom: 1rem; }
.upload-tabs button { flex: 1; padding: 0.5rem; font-size: 0.875rem; font-weight: 600; border: none; background: var(--white); cursor: pointer; }
.upload-tabs button.active { background: var(--black); color: var(--white); }
.upload-drop-zone { border: 2px dashed var(--gray-400); padding: 1.5rem; text-align: center; cursor: pointer; display: flex; flex-direction: column; align-items: center; gap: 0.5rem; margin-bottom: 0.75rem; }
.upload-drop-zone:hover { border-color: var(--black); background: var(--white); }
.preview-img { max-height: 150px; object-fit: contain; }
.drop-icon { font-size: 2rem; }
.url-row { margin-bottom: 0.75rem; }
.upload-form-row { display: flex; gap: 0.75rem; align-items: center; }
.form-error { padding: 0.5rem 0.75rem; background: #FFF0EF; color: var(--red); font-size: 0.8125rem; font-weight: 500; margin-top: 0.5rem; }
.form-success { padding: 0.5rem 0.75rem; background: #EFF9F0; color: #1A7A2E; font-size: 0.8125rem; font-weight: 500; margin-top: 0.5rem; }
.hint-text { font-size: 0.8125rem; color: var(--gray-400); }

/* 批量工具栏 */
.batch-toolbar {
  display: flex; align-items: center; gap: 0.75rem; flex-wrap: wrap;
  padding: 0.75rem 1rem; border: 2px solid var(--black); background: var(--gray-100); margin-bottom: 1rem;
}
.batch-count { font-size: 0.875rem; font-weight: 600; white-space: nowrap; }
.batch-error { font-size: 0.8125rem; color: var(--red); margin-left: 0.5rem; }

/* 快捷操作按钮 */
.action-btn {
  width: 32px; height: 32px;
  border: none; background: rgba(0,0,0,0.6); color: var(--white);
  border-radius: 4px; cursor: pointer; display: flex; align-items: center; justify-content: center;
  font-size: 0.75rem; transition: background 0.2s;
}
.action-btn:hover { background: var(--blue); }
.action-btn.danger:hover { background: var(--red); }
.action-icon { font-size: 0.875rem; }

/* 弹窗 */
.modal-overlay { position: fixed; inset: 0; background: rgba(0,0,0,0.5); display: flex; align-items: center; justify-content: center; z-index: 200; }
.modal-card { background: var(--white); border: 2px solid var(--black); padding: 2rem; width: 100%; max-width: 500px; display: flex; flex-direction: column; gap: 1rem; max-height: 90vh; overflow-y: auto; }
.modal-card h2 { font-size: 1.5rem; font-weight: 700; }
.field { display: flex; flex-direction: column; gap: 0.375rem; }
.field label { font-size: 0.8125rem; font-weight: 600; }
.form-actions { display: flex; gap: 0.75rem; justify-content: flex-end; margin-top: 0.5rem; }

@media (max-width: 767px) {
  .space-detail-page { padding-block: 2rem 3rem; }
  .title-row { align-items: flex-start; flex-wrap: wrap; }
  .title-row h1 { font-size: 1.75rem; overflow-wrap: anywhere; }
  .header-actions { width: 100%; flex-wrap: wrap; }
  .header-actions .btn { flex: 1 1 9rem; }
  .space-meter, .upload-form-row { align-items: stretch; flex-direction: column; gap: 0.75rem; }
  .upload-panel { padding: 1rem; }
  .upload-form-row .input { max-width: none !important; }
  .batch-toolbar { align-items: stretch; flex-direction: column; }
  .batch-toolbar .input { max-width: none !important; }
  .batch-error { margin-left: 0; }
  .action-btn { width: 44px; height: 44px; }
  .modal-overlay { align-items: flex-end; }
  .modal-card { max-height: 90dvh; padding: 1.5rem 1rem max(1rem, env(safe-area-inset-bottom)); border-inline: 0; border-bottom: 0; }
  .form-actions .btn { flex: 1; }
}
</style>
