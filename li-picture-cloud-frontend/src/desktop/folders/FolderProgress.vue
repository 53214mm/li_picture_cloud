<template>
  <section class="dt-paper dt-progress" :data-recall-wait="failures.retrying ? '' : null">
    <div class="dt-edge">
      <h2>{{ link.deviceName }}</h2>
      <span class="dt-badge" :class="{ 'dt-waiting': offline || paused || quota }" role="status">{{ label }}</span>
    </div>
    <p dir="ltr" class="dt-location dt-path">{{ status.root }}</p>

    <dl class="dt-stats">
      <div v-for="(title, key) in counters" :key="key">
        <dt>{{ title }}</dt>
        <dd>{{ known ? status[key].toLocaleString('zh-CN') + ' 张' : '待统计' }}</dd>
      </div>
    </dl>
    <div v-if="known && total" class="dt-track" aria-hidden="true">
      <span :style="{ width: status.ready / total * 100 + '%' }"></span>
      <span :style="{ width: status.failed / total * 100 + '%' }"></span>
    </div>

    <p v-if="offline" class="dt-muted">以上是上次可用时的记录。</p>
    <p v-else-if="paused" class="dt-muted">新增图片会等待恢复整理。</p>
    <p v-else-if="!known" class="dt-muted">正在核对授权目录，统计完成后会显示张数。</p>
    <p v-else-if="quota" class="dt-muted">已整理的图片可以查找。</p>
    <p v-else class="dt-muted">已整理的图片可以立即查找。收起窗口后，托盘仍会继续整理。</p>

    <div v-if="offline" class="dt-callout dt-waiting dt-edge">
      <span>请检查磁盘与文件夹。已有文字、收藏和备注仍可查，不会把断盘当作删除。</span>
      <button type="button" class="dt-button" :disabled="form.busy" @click="form.recheck">重新检查</button>
    </div>
    <p v-if="paused" class="dt-callout dt-waiting">关闭自动整理（暂停）时，本机删除仍会同步给平台，不发送任何图片。</p>
    <p v-if="quota" class="dt-callout dt-waiting">今天的识别额度已用完。待处理图片会在额度恢复后继续整理。</p>
    <p v-if="status.ocrUnavailable || status.error === 'OCR_UNAVAILABLE'" class="dt-callout dt-waiting">
      本机文字识别暂不可用，部分文字线索可能查不到。
    </p>

    <p v-if="failures.notice" class="dt-callout" role="status">{{ failures.notice }}</p>
    <div v-if="known && status.failed" class="dt-failures">
      <div class="dt-edge dt-fail-summary">
        <div>
          <h3>{{ status.failed.toLocaleString('zh-CN') }} 张图片未整理成功</h3>
          <p v-if="failures.loading" role="status">正在读取本机明细…</p>
          <p v-else-if="!failures.list?.total">暂时无法读取失败明细。</p>
          <p v-else>
            {{ offline || paused || quota ? '恢复后可继续处理。' : '其他图片仍可继续整理。' }}清单仅在这台电脑显示。
            <template v-if="failures.list.total > 200">仅显示最新 200 项，重试会处理全部可重试项。</template>
          </p>
        </div>
        <button v-if="failures.canRetry" class="dt-button" type="button"
                :disabled="failures.retrying" @click="failures.retry">
          <DeviceIcon name="reload" :size="16" />重试 {{ failures.list.retryableTotal }} 项
        </button>
        <button v-else-if="!failures.loading && !failures.list?.total" type="button" class="dt-button"
                @click="failures.load">重新获取明细</button>
      </div>
      <ul v-if="failures.list?.total" aria-label="本机失败清单" :tabindex="failures.list.total > 3 ? 0 : null">
        <li v-for="(row, i) in failures.list.rows" :key="i" class="dt-edge">
          <div>
            <strong>
              <span v-if="row.location">{{ row.location }} / </span><bdi>{{ row.name }}</bdi>
            </strong>
            <p class="dt-muted">{{ row.reason }}</p>
          </div>
          <span class="dt-badge" :class="{ 'dt-waiting': !row.retryable }">{{ row.retryable ? '可重试' : '需处理' }}</span>
        </li>
      </ul>
    </div>

    <details class="dt-disclosure">
      <summary>识别方式与费用</summary>
      <p>截图缩小后经平台服务器转发给云模型识别，平台不保存图片。本机使用 Windows 识别文字。平台保存文字、描述和检索数据，识别费用按每张约 ¥0.0012 估算。</p>
    </details>
    <slot />
  </section>
</template>

<script setup>
import { computed } from 'vue'
import DeviceIcon from '../DeviceIcon.vue'
import { hasQuotaWait, useFailures } from './failures.js'

const { link, form } = defineProps({ link: { type: Object, required: true }, form: { type: Object, required: true } })
const status = computed(() => link.status || {})
const counters = { ready: '可查', pending: '待处理', failed: '失败' }
const known = computed(() => !status.value.scanning && Object.keys(counters).every(key =>
  Number.isSafeInteger(status.value[key]) && status.value[key] >= 0))
const total = computed(() => status.value.ready + status.value.pending + status.value.failed)
const paused = computed(() => status.value.sourceStatus === 'PAUSED')
const offline = computed(() => status.value.sourceStatus === 'UNAVAILABLE')
const quota = computed(() => hasQuotaWait(status.value))
const failures = useFailures(link, form.recheck)
const label = computed(() => {
  if (offline.value) return '来源暂不可用'
  if (paused.value) return '已暂停'
  if (!known.value) return '正在统计'
  if (quota.value) return '等待额度恢复'
  if (status.value.pending) return '整理中'
  return status.value.failed ? '有图片整理失败' : '已整理'
})
</script>

<style scoped>
.dt-page .dt-path { font-size: clamp(14px, 1.8vw, 16px); font-weight: 550; }
.dt-track {
  display: flex; justify-content: space-between; height: 8px; margin: 16px 0;
  background: #e5e9e8; border-radius: 6px; overflow: hidden;
}
.dt-track span:first-child { background: #3c786f; }
.dt-track span:last-child { background: var(--dt-alert); }
.dt-page .dt-progress .dt-callout { margin: 14px 0 0; }
.dt-page .dt-progress .dt-callout > span { flex: 1 1 280px; }
.dt-failures { margin-top: 14px; padding-inline: 16px; border: 1px solid #e6d7c8; border-radius: 13px; }
.dt-fail-summary { padding: 11px 16px; margin-inline: -16px; background: #fbf0e7; color: #833b26; border-radius: 12px 12px 0 0; }
.dt-fail-summary:only-child { border-radius: 12px; }
.dt-fail-summary div, .dt-failures li div { flex: 1 1 250px; min-width: 0; }
.dt-page .dt-failures p { font-size: 13px; margin-top: 3px; color: var(--dt-sub); }
.dt-failures ul { margin: 0; list-style: none; padding: 0; max-height: 320px; overflow: auto; }
.dt-failures ul:focus-visible { outline: 3px solid #2263a6; }
.dt-failures li { gap: 14px; padding: 10px 0; font-size: 14px; }
.dt-failures li + li { border-top: 1px solid var(--dt-rule); }
.dt-failures strong { font-weight: 600; }
.dt-failures strong span { color: var(--dt-sub); font-weight: 400; }
.dt-disclosure { margin-top: 12px; font-size: 14px; }
.dt-disclosure summary { width: fit-content; cursor: pointer; color: var(--dt-action); font-weight: 550; line-height: 36px; }
.dt-page .dt-disclosure p { background: #e5f0eb; color: #214e48; padding: 10px 13px; border-radius: 10px; }
@media (max-width: 460px) {
  .dt-page .dt-progress .dt-location { padding: 11px 12px; }
  .dt-failures li { gap: 5px; align-items: flex-start; }
}
</style>
