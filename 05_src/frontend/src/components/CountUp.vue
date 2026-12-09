<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'

const props = withDefaults(defineProps<{ value: number; decimals?: number; duration?: number; format?: (v: number) => string }>(), {
  decimals: 0,
  duration: 1100,
  format: undefined,
})

const shown = ref(0)
let frame = 0

function animate(from: number, to: number) {
  cancelAnimationFrame(frame)
  if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    shown.value = to
    return
  }
  const start = performance.now()
  const step = (t: number) => {
    const p = Math.min(1, (t - start) / props.duration)
    const eased = 1 - Math.pow(1 - p, 3)
    shown.value = from + (to - from) * eased
    if (p < 1) frame = requestAnimationFrame(step)
  }
  frame = requestAnimationFrame(step)
}

onMounted(() => animate(0, props.value))
watch(
  () => props.value,
  (to, from) => animate(from ?? 0, to),
)

function display(v: number) {
  if (props.format) return props.format(v)
  return v.toLocaleString('ko-KR', { minimumFractionDigits: props.decimals, maximumFractionDigits: props.decimals })
}
</script>

<template>
  <span>{{ display(shown) }}</span>
</template>
