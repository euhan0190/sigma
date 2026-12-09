<script setup lang="ts">
import { isReal } from '@/api/client'
import { computed, onMounted, ref } from 'vue'
import VueApexCharts from '@/components/apex'
import { Building, CircleAlert, GraduationCap, TrendingUp } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getPlatformDashboard } from '@/api/platform'
import { useChartBase } from '@/composables/useChart'
import { TENANT_STATUS } from '@/utils/labels'
import { date, num, percent, won, wonCompact } from '@/utils/format'

/** 플랫폼 운영 현황 (FR-PA-001) */
const d = ref<Awaited<ReturnType<typeof getPlatformDashboard>> | null>(null)
onMounted(async () => (d.value = await getPlatformDashboard()))
const { base, colors, mode } = useChartBase()
const months = computed(() => d.value?.mrrSeries.map((m) => `${Number(m.month.slice(5))}월`) ?? [])

const mrrOptions = computed(() =>
  base({
    chart: { type: 'area', height: 300, dropShadow: { enabled: mode.value === 'dark', top: 8, blur: 14, opacity: 0.25 } },
    colors: [colors.value[0]!],
    fill: { type: 'gradient', gradient: { opacityFrom: 0.45, opacityTo: 0.02 } },
    stroke: { width: 2.5 },
    xaxis: { categories: months.value },
    yaxis: { labels: { formatter: (v: number) => wonCompact(v) } },
    tooltip: { y: { formatter: (v: number) => won(v) } },
  }),
)
const flowOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 260 },
    plotOptions: { bar: { columnWidth: '55%', borderRadius: 4, borderRadiusApplication: 'end' } },
    stroke: { show: true, width: 2, colors: ['transparent'] },
    xaxis: { categories: months.value },
    yaxis: { labels: { formatter: (v: number) => wonCompact(v) } },
    tooltip: { shared: true, intersect: false, y: { formatter: (v: number) => won(v) } },
  }),
)
const planOptions = computed(() =>
  base({
    chart: { type: 'donut', height: 260 },
    labels: d.value?.byPlan.map((p) => p.plan) ?? [],
    legend: { show: true, position: 'bottom' },
    stroke: { width: 2, colors: [mode.value === 'dark' ? '#121a2e' : '#ffffff'] },
    plotOptions: { pie: { donut: { size: '68%', labels: { show: true, total: { show: true, label: '학원', formatter: () => `${d.value?.byPlan.reduce((s, p) => s + p.count, 0)}개` } } } } },
    tooltip: { y: { formatter: (v: number) => `${v}개 학원` } },
  }),
)
</script>

<template>
  <div class="page">
    <PageHeader title="운영 현황" :description="isReal('platform') ? 'Sigma 구독 사업 지표 · MRR은 이용 중 구독(체험 제외) 기준' : 'Sigma 구독 사업 지표 (예시 데이터)'" />
    <div v-if="d" class="grid grid-4 kpis">
      <StatCard label="MRR" :value="d.mrr" :format="(v: number) => wonCompact(v)" unit="원" :icon="TrendingUp" accent="#7c74ff" :delta="`${d.mrrGrowth >= 0 ? '+' : ''}${percent(d.mrrGrowth)}`" :delta-tone="d.mrrGrowth >= 0 ? 'good' : 'bad'" hint="전월 대비" :trend="d.mrrSeries.map((m) => m.mrr)" :trend-labels="months" trend-name="MRR" />
      <StatCard label="ARR" :value="d.arr" :format="(v: number) => wonCompact(v)" unit="원" :icon="TrendingUp" accent="#22d3ee" />
      <StatCard label="가입 학원" :value="d.tenants" unit="개" :icon="Building" accent="#16b364" :hint="`이용 학생 ${num(d.totalStudents)}명`" />
      <StatCard label="월 이탈률 (MRR)" :value="d.churnRate" :decimals="2" unit="%" :icon="CircleAlert" accent="#e66767" :hint="`결제 실패 ${d.pastDue.length}곳`" />
    </div>
    <div v-if="d" class="grid grid-3">
      <ChartCard class="span-2" title="MRR 추이" subtitle="최근 12개월" :table="[['월', 'MRR'], ...d.mrrSeries.map((m) => [m.month, m.mrr])]">
        <VueApexCharts type="area" height="300" :options="mrrOptions" :series="[{ name: 'MRR', data: d.mrrSeries.map((m) => m.mrr) }]" />
      </ChartCard>
      <ChartCard title="요금제별 학원" :table="[['요금제', '학원', 'MRR'], ...d.byPlan.map((p) => [p.plan, p.count, p.mrr])]">
        <VueApexCharts type="donut" height="260" :options="planOptions" :series="d.byPlan.map((p) => p.count)" />
      </ChartCard>
      <ChartCard class="span-2" title="신규·이탈 MRR" :table="[['월', '신규', '이탈'], ...d.mrrSeries.map((m) => [m.month, m.newMrr, m.churnedMrr])]">
        <VueApexCharts type="bar" height="260" :options="flowOptions" :series="[{ name: '신규 MRR', data: d.mrrSeries.map((m) => m.newMrr) }, { name: '이탈 MRR', data: d.mrrSeries.map((m) => m.churnedMrr) }]" />
      </ChartCard>
      <section class="card rise">
        <h3 class="card-title">상태별 학원</h3>
        <div v-for="s in d.byStatus" :key="s.status" class="list-row">
          <StatusBadge :tone="TENANT_STATUS[s.status].tone" :label="TENANT_STATUS[s.status].label" />
          <b class="num" style="margin-left: auto">{{ s.count }}</b>
        </div>
        <h3 class="card-title sub"><GraduationCap :size="15" /> 최근 가입</h3>
        <div v-for="t in d.recent" :key="t.id" class="list-row">
          <div>
            <strong>{{ t.name }}</strong>
            <div class="muted small">{{ t.region }} · {{ date(t.joinedOn) }}</div>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.kpis {
  margin-bottom: 18px;
}
.sub {
  margin-top: 18px;
  display: flex;
  gap: 6px;
  align-items: center;
}
.small {
  font-size: 12px;
}
</style>
