<template>
  <span class="folder" :class="icon" aria-hidden="true">
    <svg viewBox="0 0 86 65">
      <path fill="currentColor" d="M6 50V14Q6 6 14 6h18q3 0 6 3l6 6h28q7 0 7 7v28z" />
      <rect x="12" y="15" width="61" height="40" rx="4" transform="rotate(-6 12 15)" fill="var(--paper)" />
      <rect x="11" y="17" width="62" height="40" rx="4" transform="rotate(3 11 17)" fill="#fffefa" />
      <path d="M3 28q0-6 6-6h68q6 0 6 6l-4 27q-1 6-7 6H14q-6 0-7-6z" fill="var(--cover)" />
      <path d="M14 60h58" stroke="currentColor" stroke-width="2" stroke-linecap="round" opacity=".3" />
    </svg>
    <SpaceIcon :name="icon" />
  </span>
</template>
<script setup>
import SpaceIcon from './SpaceIcon.vue'
defineProps({ icon: { type: String, required: true } })
</script>
<style scoped>
.folder { position: relative; width: 82px; flex: none; display: grid; place-items: center; color: #375e86; --paper: #dce8f3; --cover: #a5c8e5; }
.crown { color: #326965; --paper: #d3e7e2; --cover: #9ac6bd; }
.team { color: #85502b; --paper: #fae8d4; --cover: #eac298; }
.folder > svg:first-child { width: 100%; filter: drop-shadow(0 4px 3px #203c5a16); }
.folder .space-icon { position: absolute; top: 47%; width: 25%; height: 32%; }
</style>
