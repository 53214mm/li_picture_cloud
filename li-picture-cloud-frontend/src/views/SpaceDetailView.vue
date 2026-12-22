<template>
  <div ref="root" class="space-detail-page">
    <div class="container">
      <div class="crumb">
        <RouterLink ref="backLink" to="/space/my"><SpaceIcon name="back" />返回我的空间</RouterLink>
        <RouterLink v-if="space" to="/recall">绫页找回<SpaceIcon name="search" /></RouterLink>
      </div>
      <div v-if="loading" class="read-state" role="status">正在加载空间…</div>
      <div v-else-if="spaceError || permissionError" class="read-state" role="alert">
        <p><span v-if="outcome?.status === 'saved'">文件已存入。</span><span v-else-if="outcome?.status === 'unknown'">上传结果尚未确认，请核对列表。</span>{{ permissionError || spaceError }}</p>
        <button ref="retryAccess" class="btn btn-outline" @click="loadSpace(outcome?.tab ? outcome : null)">{{ permissionError ? '重新加载空间权限' : '重新加载空间' }}</button>
      </div>
      <div v-else-if="!space" class="read-state">未找到空间信息</div>

      <template v-if="space">
        <header class="space-header">
          <SpaceFolder :icon="folder" />
          <div class="space-info">
            <p class="identity">
              <SpaceIcon :name="folder" />{{ identity.group }}<span>{{ identity.role }}</span>
            </p>
            <h1 :title="space.spaceName">{{ space.spaceName }}</h1>
            <div class="usage">
              <span>素材数量 {{ usage(space.totalCount) }} / {{ usage(space.maxCount) }}</span>
              <span>{{ usage(space.totalSize, true) }} / {{ usage(space.maxSize, true) }}</span>
              <span v-if="space.spaceLevel != null">{{ spaceLevelText(space.spaceLevel) }}</span>
              <span v-if="space.user?.userName" class="creator">创建者 {{ space.user.userName }} {{ formatDate(space.createTime) }}</span>
            </div>
          </div>
          <button v-if="canManageMembers" class="btn btn-outline" :disabled="uploadPanel?.busy" @click="showMembers = true">
            <SpaceIcon name="team" />成员管理
          </button>
        </header>

        <div class="materials-bar">
          <div class="tabs" role="group" aria-label="素材类型">
            <button v-for="(label, tab) in tabs" :key="tab" :aria-pressed="activeTab === tab"
                    :aria-label="label" :disabled="sending" @click="selectTab(tab)">
              {{ label }}<span v-if="counts[tab] != null">{{ counts[tab] }}</span>
            </button>
          </div>
          <div class="material-actions">
            <button v-if="pictureTab && canEditPictures && !firstEmpty" class="btn btn-outline" @click="toggleBatchMode">
              {{ batchMode ? '退出批量' : '批量管理' }}
            </button>
            <button v-if="canUpload && !uploadKind && !firstEmpty" :data-upload="pictureTab ? 'picture' : 'document'" class="btn btn-primary" @click="openUpload(pictureTab ? 'picture' : 'document')">
              <SpaceIcon :name="pictureTab ? 'picture' : 'document'" />{{ pictureTab ? '上传图片' : '上传文档' }}
            </button>
          </div>
        </div>

        <p v-if="roleUnconfirmed" class="notice" role="status">角色修改结果未确认，当前操作按重新读取的权限显示。</p>
        <p v-if="identity.needsReview" class="notice" role="status">
          暂时无法确认当前角色与操作权限，仅可查看原件。
          <button class="btn btn-outline btn-sm" @click="loadSpace()">重新加载空间权限</button>
        </p>
        <p v-else-if="!canUpload && !canEditPictures" class="notice">可以查看原件。需要添加素材或处理整理失败时，请联系空间管理员或编辑者。</p>
        <div v-if="outcome" ref="receipt" class="notice" role="status" tabindex="-1">
          <strong v-if="outcome.status === 'refused'">{{ tabs[outcome.tab] }}上传失败，{{ outcome.reason }}。请回到{{ tabs[outcome.tab] }}分区重新选择后再上传。</strong>
          <template v-else>
            <strong v-if="outcome.status === 'saved'">已存入「{{ space.spaceName }}」。</strong>
            <strong v-else>上传结果尚未确认，请核对「{{ space.spaceName }}」的{{ tabs[outcome.tab] }}列表，避免重复上传。</strong>
            <span v-if="outcome.status === 'saved'">原件可以打开，能否找回请看{{ tabs[outcome.tab] }}列表中的整理状态。</span>
            <span v-if="originalFailed">{{ tabs[outcome.tab] }}列表暂时无法核实。</span>
            <span v-if="summaryNote">{{ summaryNote }}</span>
            <button v-if="outcome.status === 'unknown' || activeTab !== outcome.tab || summaryFailed" class="btn btn-outline btn-sm" @click="verifyUpload">重新核对</button>
          </template>
        </div>
        <SpaceUploadPanel v-if="uploadKind && canUpload" ref="uploadPanel" :key="uploadKind" :space="space" :kind="uploadKind" :permissions="permissions"
                          @cancel="cancelUpload" @sending="sending = $event" @access-denied="loseAccess" @settled="loadSpace(uploadReceipt($event))" />

        <section v-if="firstEmpty && !uploadKind" class="empty-start">
          <SpaceFolder :icon="folder" />
          <h2>上传第一份素材</h2>
          <p>文件会存入「{{ space.spaceName }}」。{{ visibility }}。</p>
          <div class="start-actions">
            <button class="btn btn-primary" data-upload="picture" @click="openUpload('picture')"><SpaceIcon name="picture" />上传图片</button>
            <button class="btn btn-outline" data-upload="pdf" @click="openUpload('pdf')"><SpaceIcon name="document" />上传 PDF</button>
            <button class="btn btn-outline" data-upload="document" @click="openUpload('document')">上传其他文档</button>
          </div>
        </section>

        <SpaceDocumentPanel v-if="!pictureTab" :hidden="firstEmpty" :key="spaceId"
                            :space-id="spaceId" :permissions="permissions" @count="documentCount"
                            @changed="refreshUsage" @access-denied="loseAccess" />

        <template v-else>
          <div v-if="batchMode && selectedIds.length" class="batch-toolbar">
            <span>已选 {{ selectedIds.length }} 张</span>
            <input v-model="batchForm.category" class="input" placeholder="分类" aria-label="分类" />
            <input v-model="batchForm.tagsStr" class="input" placeholder="标签（逗号分隔）" aria-label="标签（逗号分隔）" />
            <input v-model="batchForm.nameRule" class="input" placeholder="命名规则（图片{序号}）" aria-label="命名规则（图片{序号}）" />
            <button class="btn btn-primary btn-sm" :disabled="batchSaving" @click="handleBatchEdit">{{ batchSaving ? '正在应用…' : '应用' }}</button>
            <button class="btn btn-outline btn-sm" @click="selectedIds = []">取消选择</button>
            <span v-if="batchError" role="alert">{{ batchError }}</span>
          </div>
          <label v-if="batchMode && pictures.length" class="select-all">
            <input type="checkbox" :checked="allSelected" @change="toggleAll" />全选当前页
          </label>
          <p v-if="requestedPage !== currentPage && (picLoading || pictureError)" role="status">
            第 {{ requestedPage }} 页尚未加载，当前显示第 {{ currentPage }} 页。
          </p>
          <p v-if="pollMessage" class="notice" role="status">
            {{ pollMessage }}
            <button class="btn btn-outline btn-sm" @click="loadPictures()">刷新整理状态</button>
          </p>
          <PictureList
            :hidden="firstEmpty" :error="pictureError" @retry="loadPictures()" :pictures="pictures" :loading="picLoading"
            :total="total" :current="currentPage" :page-size="12" :category-list="categoryList" :filtered="filtered"
            :empty-text="filtered ? '没有符合筛选条件的图片' : '空间暂无图片'"
            :show-actions="(canEditPictures || canDeletePictures) && !batchMode"
            :can-retry="canEditPictures" :selectable="batchMode" :selected-ids="selectedIds"
            @search="onSearch" @filter-change="onFilterChange" @page-change="onPageChange" @toggle-select="toggleSelect"
            @refreshed="loadPictures()" @access-denied="loseAccess"
          >
            <template #actions="{ picture }">
              <button v-if="canEditPictures" class="action-btn" @click="openEditDialog(picture)" title="编辑" :aria-label="'编辑 ' + picture.name">
                <SpaceIcon name="edit" />
              </button>
              <button class="action-btn share" @click="openShare(picture)" title="分享" :aria-label="'分享 ' + picture.name">
                <SpaceIcon name="share" />
              </button>
              <button v-if="canDeletePictures" :disabled="showShare" class="action-btn danger" @click="handleDeletePic(picture)" title="删除" :aria-label="'删除 ' + picture.name">
                <SpaceIcon name="delete" />
              </button>
            </template>
          </PictureList>
        </template>
      </template>
    </div>

    <SpaceMediaDialog v-if="sharePic?.id != null" :open="showShare" label="分享图片" @close="showShare = false">
      <ShareModal embedded :visible="showShare" :picture-id="sharePic.id"
                  :title="sharePic.name" :image-url="sharePic.url" :thumbnail-url="sharePic.thumbnailUrl"
                  @close="showShare = false" />
    </SpaceMediaDialog>
    <SpaceMemberPanel v-if="showMembers && canManageMembers" :space-id="spaceId" :creator-id="space.userId"
                      :current-user-id="userStore.currentUser?.id" :can-manage="canManageMembers"
                      @close="showMembers = false" @change-own-role="changeOwnRole" @access-denied="loseAccess" />

    <dialog v-if="showEditDialog" ref="editDialog" class="modal-card" aria-labelledby="edit-picture-title" @cancel.prevent="closeEditor">
      <h2 id="edit-picture-title">编辑图片</h2>
      <label>名称<input v-model="editForm.name" class="input" maxlength="128" /></label>
      <label>简介<textarea v-model="editForm.introduction" class="input" rows="3" maxlength="800"></textarea></label>
      <label>分类
        <select v-model="editForm.category" class="input">
          <option value="">无</option>
          <option v-for="c in categoryList" :key="c" :value="c">{{ c }}</option>
        </select>
      </label>
      <label>标签（逗号分隔）<input v-model="editForm.tagsStr" class="input" /></label>
      <p v-if="editError" role="alert">{{ editError }}</p>
      <div class="form-actions">
        <button class="btn btn-outline" @click="closeEditor">取消</button>
        <button class="btn btn-primary" :disabled="editSaving" @click="handleEditSave">保存</button>
      </div>
    </dialog>
  </div>
</template>

<script setup>
import { ref, shallowRef, reactive, computed, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { getSpaceVOById } from '@/api/space'
import { editSpaceUser, getMySpacePermissions, listMyTeamSpaces } from '@/api/spaceUser'
import { getWorkspaceSummary } from '@/api/workspace'
import { listDocuments } from '@/api/document'
import { listPictureVOByPage, editPicture, deletePicture, getPictureTagCategory, editPictureByBatch } from '@/api/picture'
import PictureList from '@/components/PictureList.vue'
import ShareModal from '@/components/ShareModal.vue'
import SpaceMediaDialog from '@/components/space/SpaceMediaDialog.vue'
import SpaceDocumentPanel from '@/components/space/SpaceDocumentPanel.vue'
import SpaceUploadPanel from '@/components/space/SpaceUploadPanel.vue'
import SpaceMemberPanel from '@/components/space/SpaceMemberPanel.vue'
import SpaceFolder from '@/components/space/SpaceFolder.vue'
import SpaceIcon from '@/components/space/SpaceIcon.vue'
import { SPACE_TYPE, spaceLevelText, formatSize, formatDate } from '@/constants/space'
import { hasPermission, normalizePermissions } from '@/utils/spaceAccess'
import { exactEntityId } from '@/utils/entityId'
import { isAccessDenied, spaceUnavailable, materialTab, readUsage, spaceIdentity, spaceAudience } from '@/utils/spaceMaterial'
import { createSpacePolling } from '@/utils/spacePolling'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const spaceId = computed(() => route.name === 'space-detail' ? exactEntityId(route.params.id) : null)
const actorId = computed(() => exactEntityId(userStore.currentUser?.id))
const tabs = { pictures: '图片', documents: '文档' }
const activeTab = ref(materialTab(route.query?.tab))
const pictureTab = computed(() => activeTab.value === 'pictures')
const space = ref(null), loading = ref(true), spaceError = ref(''), permissionError = ref('')
const permissions = ref([]), identity = ref(null), showMembers = ref(false)
const changingOwnRole = ref(false), roleUnconfirmed = ref(false)
const can = key => computed(() => hasPermission(permissions.value, key))
const canUpload = can('picture:upload')
const canEditPictures = can('picture:edit')
const canDeletePictures = can('picture:delete')
const canManageMembers = can('spaceUser:manage')
const privateSpace = computed(() => space.value?.spaceType === SPACE_TYPE.PRIVATE)
const visibility = computed(() => spaceAudience(space.value.spaceType))
const folder = computed(() => privateSpace.value ? 'lock' : exactEntityId(space.value.userId) === actorId.value ? 'crown' : 'team')

const root = ref(null), uploadPanel = ref(null)
const backLink = ref(null), retryAccess = ref(null)
const uploadKind = ref(''), sending = ref(false), receipt = ref(null)
const outcome = shallowRef(null), originalFailed = ref(false)
const counts = reactive({ pictures: null, documents: null })
const summary = ref(null), summaryFailed = ref(false)
const pictures = ref([]), categoryList = ref([]), total = ref(0)
const currentPage = ref(1), requestedPage = ref(1)
const picLoading = ref(false), pictureError = ref(''), pollMessage = ref('')
const searchText = ref(''), currentCategory = ref(''), currentFormat = ref(''), currentSort = ref('descend')
const filtered = computed(() => Boolean(searchText.value || currentCategory.value || currentFormat.value))
const firstEmpty = computed(() => canUpload.value && !outcome.value && !filtered.value &&
  counts[activeTab.value] === 0 && !counts.pictures && !counts.documents && readUsage(summary.value?.originals) === 0)
const summaryNote = computed(() => {
  if (summaryFailed.value) return '整理汇总暂时无法核实。'
  const count = readUsage(summary.value?.originals)
  return count != null ? '本空间有 ' + count + ' 项原件。' : ''
})

const editDialog = ref(null), editSaving = ref(false)
const showEditDialog = ref(false), showShare = ref(false), sharePic = ref(null)
const editError = ref('')
const editForm = reactive({ id: null, name: '', introduction: '', category: '', tagsStr: '' })
const batchMode = ref(false), selectedIds = ref([]), batchError = ref(''), batchSaving = ref(false)
const batchForm = reactive({ category: '', tagsStr: '', nameRule: '' })

let viewGeneration = 0, pictureRead = 0, usageRead = 0
let summaryRequested = false
const ownsView = generation => generation === viewGeneration
const polling = createSpacePolling(() => loadPictures(true), () => {
  pollMessage.value = '自动刷新已暂停，图片仍可查看。'
})

function usage(value, bytes = false) {
  const count = readUsage(value)
  return count == null ? '待确认' : bytes ? formatSize(count) : count
}

function resetMaterials() {
  const mediaWasOpen = showShare.value || uploadPanel.value?.editing
  uploadPanel.value?.discard()
  polling.stop()
  pictureRead++
  pictures.value = []
  total.value = 0
  currentPage.value = requestedPage.value = 1
  searchText.value = currentCategory.value = currentFormat.value = ''
  currentSort.value = 'descend'
  pictureError.value = pollMessage.value = ''
  picLoading.value = false
  selectedIds.value = []
  batchMode.value = batchSaving.value = false
  batchError.value = batchForm.category = batchForm.tagsStr = batchForm.nameRule = ''
  uploadKind.value = ''
  originalFailed.value = false
  sending.value = showShare.value = showMembers.value = false
  sharePic.value = null
  closeEditor()
  Object.assign(editForm, { id: null, name: '', introduction: '', category: '', tagsStr: '' })
  // 等旧弹窗退出且新页面已挂载后，再把焦点交给仍然适用的入口。
  if (mediaWasOpen) {
    const generation = viewGeneration
    nextTick(() => {
      if (!ownsView(generation) || route.name !== 'space-detail') return
      const destination = retryAccess.value || backLink.value?.$el
      destination?.focus()
    })
  }
}

function clearView() {
  viewGeneration++
  resetMaterials()
  outcome.value = null
  space.value = identity.value = summary.value = null
  changingOwnRole.value = roleUnconfirmed.value = false
  summaryRequested = summaryFailed.value = false
  counts.pictures = counts.documents = null
  permissions.value = categoryList.value = []
  permissionError.value = spaceError.value = ''
}

function loseAccess() {
  // 本次上传有回执后再失权，只保留不含空间或文件信息的结果。
  const status = outcome.value?.status
  clearView()
  if (status === 'saved' || status === 'unknown') outcome.value = { status }
  loading.value = false
  permissionError.value = '空间或权限已变化，请重新核对后再操作。'
}

onMounted(() => loadSpace())
watch([spaceId, () => userStore.currentUser, actorId, () => userStore.currentUser?.userRole], () => {
  if (route.name !== 'space-detail' || !userStore.currentUser) return clearView()
  activeTab.value = materialTab(route.query?.tab)
  loadSpace()
}, { flush: 'sync' })
// 同一空间的历史导航等当前写入结算后再切分区，避免卸载仍在等回执的面板。
// 发送前换分区仍同步丢弃旧选择。换空间、换号和离页由上面的监听立即清空。
function followTab() {
  if (route.name !== 'space-detail' || !spaceId.value || changingOwnRole.value || sending.value) return
  switchTab(materialTab(route.query?.tab))
}
watch(() => route.query?.tab, followTab, { flush: 'sync' })
watch([changingOwnRole, sending], followTab)
onBeforeUnmount(() => {
  viewGeneration++
  uploadPanel.value?.discard()
  polling.stop()
  // 路由过渡可能短暂保留旧节点，立即撤下原件和筛选控件。
  if (root.value) root.value.hidden = true
})

async function changeOwnRole(change) {
  if (!showMembers.value || !canManageMembers.value || changingOwnRole.value) return
  changingOwnRole.value = true
  const generation = viewGeneration
  try {
    await editSpaceUser(change)
  } catch (error) {
    if (!ownsView(generation)) return
    if (spaceUnavailable(error)) return loseAccess()
    // 即使没有拿到明确回执，原管理员权限也可能已失效。
    loadSpace()
    roleUnconfirmed.value = true
    return
  }
  if (ownsView(generation)) loadSpace()
}

// 发送期间面板仍属于原分区。每次回执独立保存，不能用后退后的地址推断上传类别。
function uploadReceipt(status, reason) {
  return { status, reason, tab: uploadKind.value === 'picture' ? 'pictures' : 'documents',
    spaceId: spaceId.value, session: userStore.currentUser }
}

function verifyUpload() {
  const upload = outcome.value
  if (!upload?.tab || loading.value || upload.session !== userStore.currentUser || upload.spaceId !== spaceId.value) return
  // 用户主动核对才切回原分区。直接走核权后的加载，避免切区先读一次旧权限下的列表。
  if (activeTab.value !== upload.tab) {
    activeTab.value = upload.tab
    router.replace({ query: { ...route.query, tab: upload.tab }, hash: route.hash })
  }
  return loadSpace(upload)
}

async function loadSpace(upload = null) {
  clearView()
  outcome.value = upload
  const generation = viewGeneration
  const id = spaceId.value
  loading.value = true
  try {
    if (!id || !actorId.value) throw new Error('空间或账号 ID 无效，请返回我的空间重新进入。')
    const result = await getSpaceVOById(id)
    if (!ownsView(generation) || !result) return
    if (exactEntityId(result.id) !== id || !exactEntityId(result.userId) ||
        ![SPACE_TYPE.PRIVATE, SPACE_TYPE.TEAM].includes(result.spaceType)) return loseAccess()
    let granted
    try {
      granted = await getMySpacePermissions(id)
    } catch (error) {
      if (!ownsView(generation)) return
      if (isAccessDenied(error)) return loseAccess()
      permissionError.value = error.message || '空间权限加载失败，请重新加载。'
      return
    }
    if (!ownsView(generation)) return
    if (!hasPermission(granted, 'picture:view')) return loseAccess()

    let memberships = []
    if (result.spaceType === SPACE_TYPE.TEAM && exactEntityId(result.userId) !== actorId.value) {
      try {
        const rows = await listMyTeamSpaces()
        if (Array.isArray(rows)) memberships = rows
      } catch (error) {
        if (ownsView(generation) && isAccessDenied(error)) return loseAccess()
      }
      if (!ownsView(generation)) return
    }
    identity.value = spaceIdentity(result, userStore.currentUser, memberships, granted)
    // 私有空间没有受邀查看者。换号后即使读到旧许可，也不能沿用前一账号的可见范围。
    if (result.spaceType === SPACE_TYPE.PRIVATE && identity.value.needsReview) return loseAccess()
    permissions.value = identity.value.needsReview ? ['picture:view'] : normalizePermissions(granted)
    space.value = result
    if (pictureTab.value) startPictures()
    if (upload) {
      if (upload.tab !== activeTab.value) readOriginalList(upload, generation)
      readSummary()
      nextTick(() => {
        if (ownsView(generation) && outcome.value === upload) receipt.value?.focus?.()
      })
    }
  } catch (error) {
    if (!ownsView(generation)) return
    if (isAccessDenied(error)) return loseAccess()
    spaceError.value = error.message || '空间加载失败，请重新加载。'
  } finally {
    if (ownsView(generation)) loading.value = false
  }
}

// 当前分区由原有列表组件读取。跨区时另核对原列表首页，仅回填计数，不混入当前分区。
async function readOriginalList(upload, generation) {
  const current = () => ownsView(generation) && outcome.value === upload
  const { tab, spaceId: id } = upload
  try {
    const result = tab === 'pictures'
      ? await listPictureVOByPage({ current: 1, pageSize: 12, spaceId: id, sortField: 'createTime', sortOrder: 'descend' })
      : await listDocuments(id, 1, 20)
    if (!current()) return
    if (!Array.isArray(result?.records) || readUsage(result.total) == null) {
      originalFailed.value = true
      return
    }
    if (result.records.some(row => row.spaceId != null && exactEntityId(row.spaceId) !== id)) return loseAccess()
    counts[tab] = readUsage(result.total)
  } catch (error) {
    if (!current()) return
    if (spaceUnavailable(error)) return loseAccess()
    originalFailed.value = true
  }
}

function switchTab(tab) {
  if (tab === activeTab.value) return
  const reason = uploadPanel.value?.refusal
  if (reason) outcome.value = uploadReceipt('refused', reason)
  activeTab.value = tab
  if (!space.value) return
  viewGeneration++
  summaryRequested = !!summary.value
  summaryFailed.value = false
  resetMaterials()
  counts[tab] = null
  if (pictureTab.value) startPictures()
}

function selectTab(tab) {
  if (sending.value || tab === activeTab.value) return
  switchTab(tab)
  router.replace({ query: { ...route.query, tab }, hash: route.hash })
}

function openUpload(kind) {
  if (!canUpload.value || sending.value) return
  selectTab(kind === 'picture' ? 'pictures' : 'documents')
  uploadKind.value = kind
  if (outcome.value && !summary.value) summaryRequested = false
  outcome.value = null
}

async function cancelUpload() {
  const kind = uploadKind.value
  uploadKind.value = ''
  await nextTick()
  const trigger = root.value?.querySelector?.('[data-upload="' + kind + '"]')
  trigger?.focus()
}

async function readSummary() {
  if (summaryRequested || !space.value) return
  const generation = viewGeneration
  // 旧回执的汇总不得覆盖下一笔核权。普通空态查询仍以当前视图为准。
  const upload = outcome.value
  const current = () => ownsView(generation) && (!upload || outcome.value === upload)
  summaryRequested = true
  try {
    const data = await getWorkspaceSummary()
    if (!current()) return
    const rows = data?.spaces?.filter(row => exactEntityId(row.spaceId) === spaceId.value)
    // 完整汇总排除了该空间或拒绝写入时，不能沿用先前的许可。平台管理员可能正查看个人范围以外的空间。
    if (data?.complete !== true || !Array.isArray(rows)) {
      summaryFailed.value = true
      return
    }
    const own = exactEntityId(space.value.userId) === actorId.value
    if (!rows.length && !own && userStore.currentUser?.userRole === 'admin') {
      summaryFailed.value = true
      return
    }
    if (rows.length !== 1 || rows[0].group !== (own ? 'owned' : 'joined') ||
        (canUpload.value && rows[0].canUpload !== true)) return loseAccess()
    summary.value = rows[0]
  } catch (error) {
    if (!current()) return
    if (isAccessDenied(error)) return loseAccess()
    summaryFailed.value = true
  }
}

function documentCount(count) {
  counts.documents = count
  if (count === 0 && canUpload.value) readSummary()
}

function startPictures() {
  const generation = viewGeneration
  getPictureTagCategory().then(meta => {
    if (ownsView(generation)) categoryList.value = meta.categoryList || []
  }).catch(() => {})
  loadPictures()
}

async function loadPictures(silent = false) {
  if (!space.value || !pictureTab.value) return
  const generation = viewGeneration
  const read = ++pictureRead
  const active = () => ownsView(generation) && read === pictureRead
  const page = requestedPage.value
  if (!silent) {
    polling.stop()
    picLoading.value = true
    pictureError.value = pollMessage.value = ''
  }
  try {
    const res = await listPictureVOByPage({
      current: page, pageSize: 12, spaceId: spaceId.value,
      searchText: searchText.value || undefined,
      category: currentCategory.value || undefined,
      picFormat: currentFormat.value || undefined,
      sortField: 'createTime', sortOrder: currentSort.value
    })
    if (!active()) return
    if (!Array.isArray(res?.records) || readUsage(res.total) == null) throw new Error('无法确认图片列表，请重新加载。')
    if (res.records.some(pic => pic.spaceId != null && exactEntityId(pic.spaceId) !== spaceId.value)) return loseAccess()
    pictures.value = res.records
    total.value = readUsage(res.total)
    currentPage.value = page
    pollMessage.value = ''
    if (!filtered.value) {
      counts.pictures = total.value
      if (!total.value && canUpload.value) readSummary()
    }
  } catch (error) {
    if (!active()) return
    if (spaceUnavailable(error)) return loseAccess()
    if (silent) pollMessage.value = '图片状态暂时未更新。'
    else pictureError.value = error.message || '图片加载失败，请重新加载。'
  } finally {
    if (active()) {
      picLoading.value = false
      if (!pictureError.value) polling.update(pictures.value)
    }
  }
}

async function refreshUsage() {
  const generation = viewGeneration
  const read = ++usageRead
  const active = () => ownsView(generation) && read === usageRead
  try {
    const result = await getSpaceVOById(spaceId.value)
    if (!active()) return
    if (exactEntityId(result?.id) !== spaceId.value || result.spaceType !== space.value.spaceType ||
        exactEntityId(result.userId) !== exactEntityId(space.value.userId)) return loseAccess()
    space.value = result
  } catch (error) {
    if (!active()) return
    if (spaceUnavailable(error)) return loseAccess()
    space.value = { ...space.value, totalCount: null, totalSize: null }
  }
}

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
    if (!ownsView(generation)) return
    if (isAccessDenied(e)) return loseAccess()
    batchError.value = e.message || '批量编辑失败'
  } finally {
    if (ownsView(generation)) batchSaving.value = false
  }
}

function onSearch(text) {
  selectedIds.value = []
  searchText.value = text.trim()
  requestedPage.value = 1
  loadPictures()
}

function onFilterChange(filters) {
  selectedIds.value = []
  searchText.value = filters.searchText.trim()
  currentCategory.value = filters.category
  currentFormat.value = filters.picFormat
  currentSort.value = filters.sortOrder
  requestedPage.value = 1
  loadPictures()
}

function onPageChange(page) {
  requestedPage.value = page
  loadPictures()
  window.scrollTo({ top: 0, behavior: 'instant' })
}

// ===== 编辑图片 =====
function closeEditor() {
  editDialog.value?.close?.()
  editSaving.value = showEditDialog.value = false
  editError.value = ''
}

function openEditDialog(pic) {
  editForm.id = pic.id
  editForm.name = pic.name || ''
  editForm.introduction = pic.introduction || ''
  editForm.category = pic.category || ''
  editForm.tagsStr = (pic.tags || []).join(', ')
  editError.value = ''
  showEditDialog.value = true
  nextTick(() => editDialog.value?.showModal?.())
}

async function handleEditSave() {
  if (!canEditPictures.value || editSaving.value) return
  editSaving.value = true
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
    closeEditor()
    loadPictures()
  } catch (e) {
    if (!ownsView(generation)) return
    if (isAccessDenied(e)) return loseAccess()
    editError.value = e.message || '保存失败'
  } finally {
    if (ownsView(generation)) editSaving.value = false
  }
}

// ===== 删除图片 =====
function openShare(pic) {
  sharePic.value = pic
  showShare.value = true
}

async function handleDeletePic(pic) {
  if (showShare.value || !canDeletePictures.value || !spaceId.value) return
  const generation = viewGeneration
  if (!confirm(`确定删除图片"${pic.name || '未命名'}"吗？`)) return
  try {
    await deletePicture(pic.id)
    if (!ownsView(generation)) return
    if (pictures.value.length === 1 && currentPage.value > 1) requestedPage.value = currentPage.value - 1
    loadPictures()
    refreshUsage()
  } catch (e) {
    if (!ownsView(generation)) return
    if (isAccessDenied(e)) return loseAccess()
    alert(e.message || '删除失败')
  }
}
</script>

<style scoped>
.space-detail-page { padding-block: 24px 64px; }
.space-detail-page .container { max-width: calc(1120px + var(--lp-gutter) * 2); }
.crumb, .crumb a, .identity, .space-header, .usage, .materials-bar, .tabs, .material-actions, .start-actions,
.space-detail-page .btn, .select-all, .batch-toolbar, .notice, .form-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.crumb, .materials-bar { justify-content: space-between; }
.crumb a { min-height: 38px; color: var(--lp-accent); font-weight: 500; font-size: .875rem; }
.crumb a:hover { text-decoration: underline; }
.crumb a:last-child:not(:first-child) { font-weight: 650; }
.space-header { gap: 20px; margin: 20px 0 30px; }
.space-info { min-width: 0; flex: 1 1 220px; }
.identity, .usage { font-size: .8125rem; font-weight: 500; color: var(--lp-text-secondary); }
.identity { color: var(--lp-accent); gap: 6px; }
.identity .space-icon { width: 16px; height: 16px; }
.identity span { margin-left: 4px; border-left: 1px solid var(--lp-border-strong); padding-left: 10px; color: var(--lp-text-secondary); }
h1 { margin: 5px 0 8px; line-height: 1.35; font-size: clamp(1.5rem, 2.2vw, 2rem); font-weight: 700; overflow-wrap: anywhere; }
.usage { gap: 4px 14px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.usage span + span { position: relative; }
.usage span + span::before { content: ""; position: absolute; left: -8px; top: 50%; width: 3px; height: 3px; background: var(--lp-border-strong); border-radius: 50%; }
.materials-bar { padding-bottom: 14px; border-bottom: 1px solid var(--lp-border); gap: 12px; }
.tabs button { min-height: 42px; display: inline-flex; align-items: center; gap: 10px; padding: 8px 18px; border-radius: 10px; color: var(--lp-text-secondary); font-weight: 500; }
.tabs button[aria-pressed=true] { color: var(--lp-accent-strong); background: #e2ebf3; font-weight: 650; }
.tabs button:hover { background: var(--lp-accent-soft); }
.tabs span { font-size: .8125rem; font-variant-numeric: tabular-nums; }
.material-actions:empty { display: none; }
.notice { font-size: .875rem; color: var(--lp-text-secondary); overflow-wrap: anywhere; padding: 12px 16px; margin-top: 16px; border-radius: 10px; background: var(--lp-accent-soft); }
.notice strong { color: var(--lp-accent-strong); }
.read-state, .empty-start { margin: 22px auto; padding: 56px 20px; border: 1px solid var(--lp-border); background: var(--lp-surface); border-radius: 18px; text-align: center; overflow-wrap: anywhere; }
.read-state, .start-actions { justify-content: center; }
.empty-start .folder { margin: 0 auto; width: 92px; }
.empty-start h2 { margin: 16px 0 10px; font-size: 1.3rem; }
.empty-start p { color: var(--lp-text-secondary); }
.start-actions { margin-top: 22px; gap: 12px; }
.batch-toolbar { margin: 16px 0; border: 1px solid var(--lp-border); padding: 12px; border-radius: 12px; background: var(--lp-surface); }
.batch-toolbar .input { width: 160px; flex-grow: 1; padding: 8px 12px; min-width: 0; }
.select-all { min-height: 44px; cursor: pointer; }
.action-btn { display: grid; place-items: center; width: 38px; height: 38px; color: var(--lp-accent-strong); border-radius: 10px; background: var(--lp-surface); border: 1px solid var(--lp-border); }
.action-btn:hover { background: var(--lp-accent-soft); }
.action-btn.danger { color: var(--lp-danger); }
.action-btn.danger:hover { background: var(--lp-warning-soft); }
.modal-card { inset: 0; margin: auto; padding: 24px; width: min(480px, 100% - 32px); max-height: calc(100dvh - 40px); color: var(--lp-text-primary); border: 0; border-radius: 16px; background: var(--lp-surface); overflow-y: auto; }
.modal-card::backdrop { background: var(--lp-scrim); }
.modal-card h2 { font-size: 1.25rem; }
.modal-card label { display: grid; gap: 6px; margin-block: 12px; font-size: .875rem; }
.modal-card .input { min-width: 0; padding: 10px; }
.form-actions { justify-content: flex-end; margin-top: 16px; }
@media (max-height: 810px) {
  .space-detail-page { padding-top: 16px; }
  .space-header { margin: 12px 0 20px; }
  .empty-start { padding-block: 32px; }
}
@media (max-width: 767px) {
  .space-header { gap: 12px; }
  .space-header .folder { width: 62px; }
  .tabs button { padding-inline: 14px; min-height: 44px; }
  .action-btn { width: 44px; height: 44px; }
}
@media (max-width: 600px) {
  .space-detail-page { padding-block: 12px 40px; }
  .space-header .folder { display: none; }
  .space-header { margin: 12px 0 16px; }
  .space-info { flex-basis: 100%; }
  .material-actions { gap: 8px; }
  .material-actions .btn { padding-inline: 12px; }
  .empty-start { padding: 26px 14px; }
  .start-actions { gap: 8px; }
  .start-actions .btn { padding-inline: 12px; }
}
</style>
