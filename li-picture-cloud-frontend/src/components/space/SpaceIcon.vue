<template>
  <svg class="space-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65"
       stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path :d="paths[name]" />
  </svg>
</template>
<script setup>
defineProps({ name: { type: String, required: true } })
const paths = {
  back: 'M20 12H4m7 7-7-7 7-7',
  open: 'M6 18 18 6M7 6h11v11',
  team: 'M3 20v-2a5 5 0 0 1 5-5h2a5 5 0 0 1 5 5v2M9 10a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7Zm7-7a3.5 3.5 0 0 1 0 7m1 3a5 5 0 0 1 4 5v2',
  crown: 'M3 6l5 4 4-7 4 7 5-4-3 10H6z M7 20h10',
  lock: 'M5 10h14v11H5z M8 10V7a4 4 0 1 1 8 0v3 M12 14v3',
  search: 'M10 17a7 7 0 1 0 0-14 7 7 0 1 0 0 14z M15 15l6 6',
  picture: 'M3 4h18v16H3z M3 17l5-5 5 5 4-4 4 4 M15 8h.1',
  document: 'M5 3h9l5 5v13H5zM14 3v6h5 M8 12h8m-8 4h5',
  edit: 'M4 16 17 3l4 4L8 20l-5 1z M14 6l4 4',
  delete: 'M3 6h18 M9 6V3h6v3 M6 6l1 15h10l1-15M10 10v7m4-7v7',
  share: 'M10 14a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-2 2 M14 10a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l2-2'
}
</script>
<style scoped>
.space-icon { width: 18px; height: 18px; flex: none; }
</style>
