<template>
  <p v-if="link.paired && link.status?.pending > 0" class="local-progress">
    <span v-if="!platformHint">这台电脑还有图片待整理。查找只覆盖已整理的内容，稍后可以再查。</span>
    <RouterLink to="/desktop/folders">查看本机进度</RouterLink>
  </p>
</template>

<script setup>
import { RouterLink } from 'vue-router'
import { link } from '../entry.js'

defineOptions({ name: 'DesktopRecallHint' })
defineProps({ platformHint: String })
</script>

<style scoped>
.local-progress { margin-block: .75rem; line-height: 1.6; overflow-wrap: anywhere; }
.local-progress a { text-decoration: underline; text-underline-offset: .2em; }
</style>
