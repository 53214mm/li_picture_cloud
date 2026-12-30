<template>
  <DesktopPage title="本机文件夹" icon="folder" description="本页只管理当前账号在这台电脑上的一个文件夹。"
               :data-recall-wait="form.busy || pairing.busy ? '' : null"
               :back="fromDevices ? '/desktop/devices' : '/space/my'" :back-label="fromDevices ? '设备' : '我的空间'">
    <template v-if="link.ready">
      <p v-if="link.notice" class="dt-callout" role="status">{{ link.notice }}</p>
      <section v-if="form.stage === 'bind'" class="dt-paper dt-setup">
        <DeviceIcon name="computer" :size="40" />
        <h2>先绑定这台电脑</h2>
        <p>请核对当前账号与电脑名称。绑定后仍需单独选择文件夹并确认授权。</p>
        <p><strong>当前账号 {{ account }}</strong></p>
        <button ref="pairButton" type="button" class="dt-button dt-primary"
                :disabled="pairing.busy || pairing.waiting" @click="pairing.open">
          {{ pairing.waiting ? '等待绑定结果…' : pairing.busy ? '正在读取电脑名称…' : '核对并绑定' }}
        </button>
        <button v-if="pairing.waiting && !pairing.busy" type="button" class="dt-button" @click="link.refresh">重新检查</button>
        <DesktopDialog v-if="pairing.name" title="确认绑定这台电脑？" :busy="pairing.busy"
                       :trigger="pairButton" @cancel="pairing.cancel">
          <p>请确认是你正在使用的设备。</p>
          <div class="dt-location">
            <strong>{{ pairing.name }}</strong>
            <p>当前账号 {{ account }}</p>
          </div>
          <p class="dt-muted">此次只绑定设备。文件夹仍需另行授权。</p>
          <template #actions>
            <button type="button" class="dt-button dt-primary" :disabled="pairing.busy" @click="pairing.confirm">
              {{ pairing.busy ? '正在绑定…' : '确认绑定' }}
            </button>
          </template>
        </DesktopDialog>
      </section>

      <section v-else-if="form.stage === 'checking'" class="dt-paper dt-setup">
        <h2 role="status">{{ form.problem || '正在读取这台电脑的整理状态' }}</h2>
        <p>核对完成后再管理文件夹。</p>
        <button type="button" class="dt-button" :disabled="form.busy" @click="form.recheck">重新检查</button>
      </section>

      <section v-else-if="form.stage === 'choose'" class="dt-paper dt-setup">
        <SpaceFolder icon="lock" />
        <h2>选择要整理的文件夹</h2>
        <p>自动整理默认关闭。选择后可以先核对路径、数量和费用，确认前不会发送图片。</p>
        <button ref="pickButton" type="button" class="dt-button dt-primary" :disabled="form.busy" @click="form.pick">
          <DeviceIcon name="add" :size="20" />{{ form.busy ? '正在选择和统计…' : '选择文件夹' }}
        </button>
        <small>仅限本机「{{ link.deviceName }}」 · 当前账号 {{ account }}</small>
      </section>

      <FolderConsent v-else-if="form.stage === 'confirm'" v-model:autostart="form.autostart"
                     :form="form" :name="link.deviceName" />

      <FolderControls v-else :link="link" :form="form" />
    </template>
  </DesktopPage>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import SpaceFolder from '@/components/space/SpaceFolder.vue'
import { useUserStore } from '@/stores/user'
import { link, pairing } from './entry.js'
import { listDevices } from './devicesApi.js'
import { useFolderSetup } from './folders/setup.js'
import DesktopPage from './DesktopPage.vue'
import DeviceIcon from './DeviceIcon.vue'
import DesktopDialog from './DesktopDialog.vue'
import FolderConsent from './folders/FolderConsent.vue'
import FolderControls from './folders/FolderControls.vue'

defineOptions({ name: 'DesktopFolders' })
const user = useUserStore()
const fromDevices = useRouter().options.history.state?.back === '/desktop/devices'
const account = computed(() => user.currentUser?.userAccount || user.currentUser?.userName || user.currentUser?.id)
const form = useFolderSetup(link, listDevices)
const pairButton = ref(null)
const pickButton = ref(null)
onBeforeUnmount(pairing.cancel)
watch(() => form.stage, (stage, previous) => {
  if (stage === 'choose' && previous === 'confirm') pickButton.value?.focus()
}, { flush: 'post' })
</script>
