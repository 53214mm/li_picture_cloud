<template>
  <section class="dt-paper dt-consent" data-recall-wait @keydown.esc.prevent="form.cancel">
    <div class="dt-edge">
      <h2 ref="title" tabindex="-1">确认自动整理范围</h2>
      <span class="dt-badge dt-waiting">尚未授权</span>
    </div>
    <div class="dt-location">
      <small><DeviceIcon name="folder" :size="16" />{{ name }}</small>
      <strong dir="ltr">{{ form.estimate.path }}</strong>
    </div>
    <dl class="dt-stats">
      <div><dt>现有图片</dt><dd>{{ info.count }}</dd></div>
      <div><dt>预计用时</dt><dd>{{ info.duration }}</dd></div>
      <div><dt>预计识别费用</dt><dd>{{ info.cost }}</dd></div>
    </dl>
    <p class="dt-muted">按约 ¥0.0012 / 张估算。包含子文件夹中的截图、照片和设计图。<template v-if="form.estimate.capped">已达到估算上限，实际数量可能更多。</template></p>
    <div class="dt-privacy">
      <strong><DeviceIcon name="lock" :size="17" />截图缩小后经平台服务器转发给云模型识别，平台不保存图片</strong>
      <p>Windows 在本机识别文字。平台保存文字、描述和检索数据，用于找回。以后新增的图片也会整理。</p>
    </div>
    <label class="dt-check"><input v-model="autostart" :disabled="form.busy" type="checkbox" />登录 Windows 后自动启动</label>
    <div class="dt-actions">
      <button type="button" class="dt-button" :disabled="form.busy" @click="form.cancel">取消</button>
      <button type="button" class="dt-button dt-primary" :disabled="form.busy" @click="info.complete ? form.enable() : form.pick()">
        {{ form.busy ? '正在处理…' : info.complete ? '确认并开启整理' : '重新估算' }}
      </button>
    </div>
  </section>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue'
import { estimates } from './setup.js'
import DeviceIcon from '../DeviceIcon.vue'
const props = defineProps({ form: { type: Object, required: true }, name: { type: String, required: true } })
const autostart = defineModel('autostart', { type: Boolean, required: true })
const info = computed(() => estimates(props.form.estimate))
const title = ref(null)
onMounted(() => title.value?.focus())
</script>
