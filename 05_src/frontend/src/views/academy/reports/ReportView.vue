<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import VueApexCharts from '@/components/apex'
import { NTabPane, NTabs } from 'naive-ui'
import { Banknote, PiggyBank, Receipt, Users } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StudentStudyReport from './StudentStudyReport.vue'
import { isReal } from '@/api/client'
import ChartCard from '@/components/ChartCard.vue'
import StatCard from '@/components/StatCard.vue'
import { getReports } from '@/api/admin'
import { useChartBase } from '@/composables/useChart'
import { PAYMENT_METHOD } from '@/utils/labels'
import type { PaymentMethod } from '@/api/types'
import { percent, won, wonCompact } from '@/utils/format'

/** 통계·리포트 (FR-AC-090~092) */
const r = ref<Awaited<ReturnType<typeof getReports>> | null>(null)
onMounted(async () => (r.value = await getReports()))
const { base, colors } = useChartBase()
const m = (s: string) => `${Number(s.slice(5))}월`

// 매출: 수납률(%) 추이 — 금액 차트와 축을 섞지 않고 따로 그린다
const rateOptions = computed(() =>
  base({
    chart: { type: 'line', height: 260 },
    colors: [colors.value[0]!],
    stroke: { width: 2.5, curve: 'smooth' },
    markers: { size: 4 },
    xaxis: { categories: r.value?.monthlySales.map((x) => m(x.month)) ?? [] },
    yaxis: { min: 70, max: 100, labels: { formatter: (v: number) => `${Math.round(v)}%` } },
    tooltip: { y: { formatter: (v: number) => `${v}%` } },
    annotations: { yaxis: [{ y: 95, borderColor: '#7f88a3', label: { text: '목표 95%', position: 'left', textAnchor: 'start', offsetX: 6, offsetY: 16, borderWidth: 0, style: { background: 'transparent', color: '#7f88a3' } } }] },
  }),
)
const billedOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 260 },
    plotOptions: { bar: { columnWidth: '55%', borderRadius: 4, borderRadiusApplication: 'end' } },
    stroke: { show: true, width: 2, colors: ['transparent'] },
    xaxis: { categories: r.value?.monthlySales.map((x) => m(x.month)) ?? [] },
    yaxis: { labels: { formatter: (v: number) => wonCompact(v) } },
    tooltip: { shared: true, intersect: false, y: { formatter: (v: number) => won(v) } },
  }),
)
const methodOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 240 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { horizontal: true, borderRadius: 4, borderRadiusApplication: 'end', barHeight: '55%' } },
    xaxis: { categories: r.value?.paymentMethods.map((p) => PAYMENT_METHOD[p.method as PaymentMethod]) ?? [], labels: { formatter: (v: string) => wonCompact(Number(v)) } },
    tooltip: { y: { formatter: (v: number) => won(v) } },
  }),
)

const methodTable = computed(() => [['수단', '금액'], ...(r.value?.paymentMethods.map((p) => [PAYMENT_METHOD[p.method as PaymentMethod], p.amount]) ?? [])])

// 학생
const gradeOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 260 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { columnWidth: '50%', borderRadius: 4, borderRadiusApplication: 'end' } },
    xaxis: { categories: r.value?.byGrade.map((g) => g.grade) ?? [] },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)
const enrolledOptions = computed(() =>
  base({
    chart: { type: 'area', height: 260 },
    colors: [colors.value[0]!],
    fill: { type: 'gradient', gradient: { opacityFrom: 0.4, opacityTo: 0.02 } },
    xaxis: { categories: r.value?.monthlyStudents.map((x) => m(x.month)) ?? [] },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)
const reasonOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 240 },
    colors: [colors.value[1]!],
    plotOptions: { bar: { horizontal: true, borderRadius: 4, borderRadiusApplication: 'end', barHeight: '55%' } },
    xaxis: { categories: r.value?.withdrawReasons.map((x) => x.reason) ?? [] },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)

// 운영
const fillOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 380 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { horizontal: true, borderRadius: 4, borderRadiusApplication: 'end', barHeight: '62%' } },
    xaxis: { categories: r.value?.classAttendance.map((c) => c.name) ?? [], max: 100, labels: { formatter: (v: string) => `${Math.round(Number(v))}%` } },
    tooltip: { y: { formatter: (v: number) => `${v.toFixed(1)}%` } },
    annotations: { xaxis: [{ x: 90, borderColor: '#fab219', label: { text: '마감 임박 90%', style: { background: 'transparent', color: '#c98500' } } }] },
  }),
)
const teacherOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 300 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { columnWidth: '50%', borderRadius: 4, borderRadiusApplication: 'end' } },
    xaxis: { categories: r.value?.teacherLoad.map((t) => `${t.name}(${t.subject})`) ?? [] },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)
const leadOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 300, stacked: false },
    plotOptions: { bar: { horizontal: true, borderRadius: 4, borderRadiusApplication: 'end', barHeight: '62%' } },
    stroke: { show: true, width: 2, colors: ['transparent'] },
    xaxis: { categories: r.value?.leadSources.map((l) => l.source) ?? [] },
    tooltip: { shared: true, intersect: false, y: { formatter: (v: number) => `${v}건` } },
  }),
)
</script>

<template>
  <div class="page">
    <PageHeader title="통계·리포트" description="매출, 학생, 운영 지표와 학생별 학습 리포트를 확인합니다." />
    <NTabs v-if="r" type="segment" animated class="tabs">
      <NTabPane name="sales" tab="매출">
        <div class="grid grid-4 kpis">
          <StatCard label="이번 달 청구" :value="r.billed" :format="(v: number) => wonCompact(v)" unit="원" :icon="Receipt" accent="#7c74ff" />
          <StatCard label="이번 달 수납" :value="r.paid" :format="(v: number) => wonCompact(v)" unit="원" :icon="PiggyBank" accent="#22d3ee" :hint="r.billed ? `수납률 ${percent((r.paid / r.billed) * 100)}` : '청구 없음'" />
          <StatCard label="미수금" :value="r.billed - r.paid" :format="(v: number) => wonCompact(v)" unit="원" :icon="Banknote" accent="#e66767" />
          <StatCard label="할인 총액" :value="r.discount" :format="(v: number) => wonCompact(v)" unit="원" :icon="Banknote" accent="#fab219" />
        </div>
        <div class="grid grid-2">
          <ChartCard title="월별 청구·수납액" :table="[['월', '청구', '수납'], ...r.monthlySales.map((x) => [x.month, x.billed, x.paid])]">
            <VueApexCharts type="bar" height="260" :options="billedOptions" :series="[{ name: '청구액', data: r.monthlySales.map((x) => x.billed) }, { name: '수납액', data: r.monthlySales.map((x) => x.paid) }]" />
          </ChartCard>
          <ChartCard title="월별 수납률" subtitle="이번 달은 진행 중" :table="[['월', '수납률'], ...r.monthlySales.map((x) => [x.month, x.billed ? percent((x.paid / x.billed) * 100) : '-'])]">
            <VueApexCharts type="line" height="260" :options="rateOptions" :series="[{ name: '수납률', data: r.monthlySales.map((x) => (x.billed ? Number(((x.paid / x.billed) * 100).toFixed(1)) : null)) }]" />
          </ChartCard>
          <ChartCard title="이번 달 결제 수단별 수납액" :table="methodTable">
            <VueApexCharts type="bar" height="240" :options="methodOptions" :series="[{ name: '수납액', data: r.paymentMethods.map((p) => p.amount) }]" />
          </ChartCard>
        </div>
      </NTabPane>
      <NTabPane name="students" tab="학생">
        <div class="grid grid-4 kpis">
          <StatCard label="재원생" :value="r.byGrade.reduce((s, g) => s + g.count, 0)" unit="명" :icon="Users" accent="#7c74ff" />
          <StatCard label="2과목 이상 수강" :value="r.multiClassStudents" unit="명" :icon="Users" accent="#22d3ee" />
          <StatCard label="6개월 신규" :value="r.monthlyStudents.reduce((s, x) => s + x.joined, 0)" unit="명" :icon="Users" accent="#16b364" />
          <StatCard label="6개월 퇴원" :value="r.monthlyStudents.reduce((s, x) => s + x.left, 0)" unit="명" :icon="Users" accent="#e66767" />
        </div>
        <div class="grid grid-3">
          <ChartCard title="학년별 재원생" :table="[['학년', '인원'], ...r.byGrade.map((g) => [g.grade, g.count])]">
            <VueApexCharts type="bar" height="260" :options="gradeOptions" :series="[{ name: '재원생', data: r.byGrade.map((g) => g.count) }]" />
          </ChartCard>
          <ChartCard title="재원생 추이" :table="[['월', '재원생'], ...r.monthlyStudents.map((x) => [x.month, x.enrolled])]">
            <VueApexCharts type="area" height="260" :options="enrolledOptions" :series="[{ name: '재원생', data: r.monthlyStudents.map((x) => x.enrolled) }]" />
          </ChartCard>
          <ChartCard title="퇴원 사유" :table="[['사유', '인원'], ...r.withdrawReasons.map((x) => [x.reason, x.count])]">
            <VueApexCharts type="bar" height="240" :options="reasonOptions" :series="[{ name: '퇴원', data: r.withdrawReasons.map((x) => x.count) }]" />
          </ChartCard>
        </div>
      </NTabPane>
      <NTabPane v-if="isReal('learning')" name="study" tab="학생 학습">
        <StudentStudyReport />
      </NTabPane>
      <NTabPane name="ops" tab="운영">
        <div class="grid grid-2">
          <ChartCard title="반별 충원율" subtitle="정원 대비 수강생" :table="[['반', '충원율', '출석률'], ...r.classAttendance.map((c) => [c.name, percent(c.fill, 0), percent(c.rate)])]">
            <VueApexCharts type="bar" height="380" :options="fillOptions" :series="[{ name: '충원율', data: r.classAttendance.map((c) => Number(c.fill.toFixed(1))) }]" />
          </ChartCard>
          <div class="stack">
            <ChartCard title="강사별 담당 학생" :table="[['강사', '학생', '반'], ...r.teacherLoad.map((t) => [t.name, t.students, t.classes])]">
              <VueApexCharts type="bar" height="300" :options="teacherOptions" :series="[{ name: '담당 학생', data: r.teacherLoad.map((t) => t.students) }]" />
            </ChartCard>
          </div>
          <ChartCard title="유입 경로별 상담·등록" :table="[['경로', '문의', '등록'], ...r.leadSources.map((l) => [l.source, l.total, l.converted])]">
            <VueApexCharts type="bar" height="300" :options="leadOptions" :series="[{ name: '문의', data: r.leadSources.map((l) => l.total) }, { name: '등록', data: r.leadSources.map((l) => l.converted) }]" />
          </ChartCard>
        </div>
      </NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.tabs :deep(.n-tabs-nav) {
  max-width: 360px;
  margin-bottom: 18px;
}
.kpis {
  margin-bottom: 18px;
}
.stack {
  display: grid;
  gap: 18px;
}
</style>
