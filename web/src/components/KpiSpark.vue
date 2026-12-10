<script setup>
import { computed } from 'vue'

const props = defineProps({
  geometry: { type: Object, required: true },
  color: { type: String, required: true }
})

const gid = `kpi-spark-${Math.random().toString(36).slice(2, 10)}`
const fill = computed(() => `url(#${gid})`)
</script>

<template>
  <svg class="kpi-spark" viewBox="0 0 88 26" preserveAspectRatio="none" aria-hidden="true">
    <defs>
      <linearGradient :id="gid" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" :style="{ stopColor: color, stopOpacity: 0.22 }" />
        <stop offset="100%" :style="{ stopColor: color, stopOpacity: 0 }" />
      </linearGradient>
    </defs>
    <path :d="geometry.areaPath" :fill="fill" />
    <path
      :d="geometry.linePath"
      fill="none"
      :stroke="color"
      stroke-width="1.5"
      stroke-linejoin="round"
      stroke-linecap="round"
      vector-effect="non-scaling-stroke"
    />
  </svg>
</template>

<style scoped>
.kpi-spark {
  width: 84px;
  height: 28px;
  flex-shrink: 0;
  overflow: visible;
}
</style>
