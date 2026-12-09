<script setup lang="ts">
import { computed, type Component } from 'vue'
import VueApexCharts from '@/components/apex'
import CountUp from './CountUp.vue'
import { useChartBase } from '@/composables/useChart'

/**
 * KPI 카드: 큰 숫자(카운트업) + 보조 설명 + 추세 스파크라인.
 * 스파크라인은 숫자를 보조하는 장식이 아니라 같은 지표의 최근 추이이며, 값은 툴팁으로 확인할 수 있다.
 */
const props = withDefaults(
  defineProps<{
    label: string
    value: number
    decimals?: number
    unit?: string
    format?: (v: number) => string
    icon: Component
    accent?: string
    delta?: string
    deltaTone?: 'good' | 'bad' | 'neutral'
    hint?: string
    trend?: number[]
    trendLabels?: string[]
    trendName?: string
    seriesSlot?: number
  }>(),
  { decimals: 0, unit: '', format: undefined, accent: '#7c74ff', delta: '', deltaTone: 'neutral', hint: '', trend: undefined, trendLabels: undefined, trendName: '', seriesSlot: 0 },
)

const { base, colors } = useChartBase()
const color = computed(() => colors.value[props.seriesSlot] ?? colors.value[0]!)
const options = computed(() =>
  base({
    chart: { type: 'area', sparkline: { enabled: true }, animations: { enabled: true, speed: 900 } },
    colors: [color.value],
    stroke: { width: 2, curve: 'smooth' },
    fill: { type: 'gradient', gradient: { shadeIntensity: 1, opacityFrom: 0.45, opacityTo: 0, stops: [0, 95] } },
    tooltip: { fixed: { enabled: false }, x: { show: !!props.trendLabels }, marker: { show: false } },
    labels: props.trendLabels,
    xaxis: { categories: props.trendLabels },
  }),
)
const series = computed(() => [{ name: props.trendName || props.label, data: props.trend ?? [] }])
</script>

<template>
  <div class="card stat rise">
    <div class="glow" :style="{ background: accent }" />
    <div class="top">
      <div class="icon" :style="{ background: `${accent}22`, color: accent }">
        <component :is="icon" :size="18" />
      </div>
      <span class="label">{{ label }}</span>
    </div>
    <div class="value">
      <CountUp :value="value" :decimals="decimals" :format="format" />
      <small v-if="unit">{{ unit }}</small>
    </div>
    <div class="foot">
      <span v-if="delta" class="delta" :class="deltaTone">{{ delta }}</span>
      <span class="muted hint">{{ hint }}</span>
    </div>
    <div v-if="trend?.length" class="spark">
      <VueApexCharts type="area" height="56" :options="options" :series="series" />
    </div>
    <slot />
  </div>
</template>

<style scoped>
.stat {
  overflow: hidden;
  padding-bottom: 12px;
  transition:
    transform 0.25s ease,
    box-shadow 0.25s ease;
}
.stat:hover {
  transform: translateY(-2px);
  box-shadow: var(--glow);
}
.glow {
  position: absolute;
  width: 160px;
  height: 160px;
  border-radius: 50%;
  filter: blur(60px);
  opacity: 0.18;
  top: -70px;
  right: -50px;
  pointer-events: none;
}
.top {
  display: flex;
  align-items: center;
  gap: 10px;
}
.icon {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
}
.label {
  font-size: 13px;
  color: var(--text-2);
  font-weight: 600;
}
.value {
  margin-top: 14px;
  font-size: 30px;
  font-weight: 800;
  letter-spacing: -0.03em;
  line-height: 1.1;
}
.value small {
  font-size: 15px;
  font-weight: 700;
  color: var(--text-2);
  margin-left: 3px;
}
.foot {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  font-size: 12.5px;
  min-height: 20px;
}
.delta {
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
}
.delta.good {
  color: var(--good-text);
  background: color-mix(in srgb, var(--good) 14%, transparent);
}
.delta.bad {
  color: var(--critical-text);
  background: color-mix(in srgb, var(--critical) 14%, transparent);
}
.delta.neutral {
  color: var(--text-2);
  background: var(--surface-2);
}
.spark {
  margin: 8px -20px -12px;
}
</style>
