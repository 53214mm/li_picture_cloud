<template>
  <section class="dt-page">
    <RouterLink class="dt-back" :to="back"><DeviceIcon name="back" :size="16" />返回{{ backLabel }}</RouterLink>
    <header class="dt-title">
      <span><DeviceIcon :name="icon" :size="25" /></span>
      <div>
        <h1 tabindex="-1">{{ title }}</h1>
        <p>{{ description }}</p>
      </div>
    </header>
    <slot />
  </section>
</template>

<script setup>
import DeviceIcon from './DeviceIcon.vue'
import './desktop.css'

defineProps({
  title: { type: String, required: true },
  icon: { type: String, required: true },
  description: { type: String, required: true },
  back: { type: String, default: '/space/my' },
  backLabel: { type: String, default: '我的空间' }
})
</script>
