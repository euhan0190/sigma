<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import VueApexCharts from '@/components/apex'
import { NButton } from 'naive-ui'
import PageHeader from '@/components/PageHeader.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatCard from '@/components/StatCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getAttendanceStats, type AttendanceStats } from '@/api/academy'
import { useChartBase } from '@/composables/useChart'
import { sequentialBlue } from '@/theme/palette'
import { percent } from '@/utils/format'
import { CalendarCheck, CircleX, Clock, UserX } from '@lucide/vue'

/** 출결 현황 (FR-AC-043) */
const router = useRouter()
const stats = ref<AttendanceStats | null>(null)
onMounted(async () => (stats.value = await getAttendanceStats()))

const { base, mode } = useChartBase()
// 히트맵: 출석률(크기) → 파랑 단일 색 램프
const heatSeries = computed(() =>
  (stats.value?.byClass ?? [])
    .map((c) => ({ name: c.className, data: c.rates.map((r, i) => ({ x: stats.value!.weeks[i]!, y: r ?? 0 })) }))
    .reverse(),
)
const heatOptions = computed(() =>
  base({
    chart: { type: 'heatmap', height: 460 },
    stroke: { width: 2, colors: [mode.value === 'dark' ? '#121a2e' : '#ffffff'] },
    dataLabels: { enabled: true, style: { fontSize: '11px', fontWeight: 600 }, formatter: (v: number) => (v ? `${Math.round(v)}` : '') },
    plotOptions: {
      heatmap: {
        radius: 4,
        enableShades: false,
        colorScale: {
          ranges: [
            { from: 0, to: 0.5, color: mode.value === 'dark' ? '#222c45' : '#eef0f5', name: '수업 없음', foreColor: 'transparent' },
            { from: 0.5, to: 85, color: sequentialBlue[1]!, name: '85% 미만', foreColor: '#0d366b' },
            { from: 85, to: 92, color: sequentialBlue[2]!, name: '85~92%', foreColor: '#0d366b' },
            { from: 92, to: 96, color: sequentialBlue[3]!, name: '92~96%', foreColor: '#ffffff' },
            { from: 96, to: 98.5, color: sequentialBlue[4]!, name: '96~98.5%', foreColor: '#ffffff' },
            { from: 98.5, to: 100, color: sequentialBlue[5]!, name: '98.5% 이상', foreColor: '#ffffff' },
          ],
        },
      },
    },
    legend: { show: true, position: 'bottom' },
    tooltip: { y: { formatter: (v: number) => (v ? `${v}%` : '수업 없음') } },
  }),
)
const heatTable = computed(() => [['반', ...(stats.value?.weeks ?? [])], ...(stats.value?.byClass.map((c) => [c.className, ...c.rates.map((r) => (r === null ? '-' : `${r}%`))]) ?? [])])
</script>

<template>
  <div class="page">
    <PageHeader title="출결현황(주간)" description="최근 30일·8주 기준 출결 통계입니다." />
    <div v-if="stats" class="grid grid-4 kpis">
      <StatCard label="30일 출석률" :value="stats.overallRate" :decimals="1" unit="%" :icon="CalendarCheck" accent="#22d3ee" />
      <StatCard label="지각" :value="stats.breakdown.LATE" unit="건" :icon="Clock" accent="#fab219" hint="최근 30일" />
      <StatCard label="결석" :value="stats.breakdown.ABSENT" unit="건" :icon="CircleX" accent="#e66767" hint="최근 30일" />
      <StatCard label="주의 학생" :value="stats.lowStudents.length" unit="명" :icon="UserX" accent="#ec835a" hint="결석 1회 이상" />
    </div>
    <div v-if="stats" class="grid grid-3">
      <ChartCard class="span-2" title="반별 주간 출석률" subtitle="색이 진할수록 출석률이 높습니다" :table="heatTable">
        <VueApexCharts type="heatmap" height="460" :options="heatOptions" :series="heatSeries" />
      </ChartCard>
      <section class="card rise">
        <div class="card-head">
          <div>
            <h3 class="card-title">출결 주의 학생</h3>
            <div class="card-sub">최근 30일 출석률이 낮은 순</div>
          </div>
        </div>
        <div v-for="s in stats.lowStudents" :key="s.id" class="list-row">
          <div class="grow">
            <strong class="link" @click="router.push(`/students/${s.id}`)">{{ s.name }}</strong>
            <span class="muted small"> {{ s.grade }} · {{ s.className }}</span>
            <div class="track"><div :style="{ width: `${s.rate}%` }" /></div>
          </div>
          <div class="right">
            <b class="num">{{ percent(s.rate, 0) }}</b>
            <StatusBadge :tone="s.absent >= 3 ? 'critical' : 'warning'" :label="`결석 ${s.absent}`" />
          </div>
        </div>
        <NButton block secondary style="margin-top: 12px" @click="router.push('/messages/send')">보호자에게 메시지 보내기</NButton>
      </section>
    </div>
  </div>
</template>

<style scoped>
.kpis {
  margin-bottom: 18px;
}
.grow {
  flex: 1;
}
.small {
  font-size: 12px;
}
.link {
  cursor: pointer;
}
.track {
  height: 6px;
  border-radius: 6px;
  background: var(--surface-2);
  margin-top: 6px;
  overflow: hidden;
}
.track div {
  height: 100%;
  background: #3987e5;
  border-radius: 6px;
}
.right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
}
</style>
