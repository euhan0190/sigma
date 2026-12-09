<script setup lang="ts">
/** embedded: 월별 수납 화면의 탭으로 넣을 때 */
defineProps<{ embedded?: boolean }>()
import { computed, onMounted, ref, watch } from 'vue'
import VueApexCharts from '@/components/apex'
import { NDataTable, NSelect, type DataTableColumns } from 'naive-ui'
import PageHeader from '@/components/PageHeader.vue'
import ChartCard from '@/components/ChartCard.vue'
import { currentMonth, listPayments } from '@/api/billing'
import type { PaymentMethod } from '@/api/types'
import { useChartBase } from '@/composables/useChart'
import { PAYMENT_METHOD } from '@/utils/labels'
import { date, dayjs, won, wonCompact } from '@/utils/format'

/** 수납 내역 (FR-AC-063) */
const month = ref(currentMonth())
const rows = ref<Awaited<ReturnType<typeof listPayments>>>([])
async function load() {
  rows.value = await listPayments(month.value)
}
onMounted(load)
watch(month, load)

const months = Array.from({ length: 3 }, (_, i) => dayjs().subtract(i, 'month').format('YYYY-MM'))

// 일별 수납액 (단일 계열 → 슬롯 1)
const { base, colors } = useChartBase()
const daily = computed(() => {
  const days = dayjs(`${month.value}-01`).daysInMonth()
  const arr = new Array(days).fill(0)
  for (const p of rows.value) arr[dayjs(p.paidAt).date() - 1] += p.amount
  return arr
})
const dailyOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 240 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { columnWidth: '62%', borderRadius: 3, borderRadiusApplication: 'end' } },
    xaxis: { categories: daily.value.map((_, i) => `${i + 1}일`), labels: { rotate: 0, hideOverlappingLabels: true } },
    yaxis: { labels: { formatter: (v: number) => wonCompact(v) } },
    tooltip: { y: { formatter: (v: number) => won(v) } },
  }),
)

// 결제 수단 비중 (5개 이하 → 도넛)
const METHODS: PaymentMethod[] = ['CARD', 'EASY_PAY', 'VIRTUAL_ACCOUNT', 'TRANSFER', 'CASH']
const byMethod = computed(() => METHODS.map((m) => rows.value.filter((p) => p.method === m).reduce((s, p) => s + p.amount, 0)))
const methodOptions = computed(() =>
  base({
    chart: { type: 'donut', height: 240 },
    labels: METHODS.map((m) => PAYMENT_METHOD[m]),
    legend: { show: true, position: 'bottom' },
    stroke: { width: 2 },
    plotOptions: { pie: { donut: { size: '70%', labels: { show: true, total: { show: true, label: '합계', formatter: () => wonCompact(byMethod.value.reduce((a, b) => a + b, 0)) } } } } },
    tooltip: { y: { formatter: (v: number) => won(v) } },
  }),
)
const methodTable = computed(() => [['수단', '금액(원)'], ...METHODS.map((m, i) => [PAYMENT_METHOD[m], byMethod.value[i] ?? 0])])

type Row = (typeof rows.value)[number]
const columns: DataTableColumns<Row> = [
  { title: '결제일시', key: 'paidAt', render: (r) => date(r.paidAt, 'MM.DD HH:mm') },
  { title: '학생', key: 'studentName' },
  { title: '청구', key: 'title', render: (r) => `${r.title} (${r.invoiceNo})` },
  { title: '수단', key: 'method', render: (r) => PAYMENT_METHOD[r.method] },
  { title: '구분', key: 'channel', render: (r) => (r.channel === 'ONLINE' ? '온라인' : '오프라인') },
  { title: '금액', key: 'amount', align: 'right', render: (r) => won(r.amount) },
  { title: '현금영수증', key: 'cashReceipt', align: 'center', width: 100, render: (r) => (r.cashReceipt ? '발행' : '') },
]
const receipt = computed(() => rows.value.filter((p) => p.cashReceipt && p.status === 'PAID'))
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader :bare="embedded" title="수납 내역" description="온라인 결제와 현금·계좌 수납 내역입니다.">
      <NSelect v-model:value="month" :options="months.map((m) => ({ label: dayjs(`${m}-01`).format('YYYY년 M월'), value: m }))" style="width: 150px" />
    </PageHeader>
    <div class="grid grid-3 top">
      <ChartCard class="span-2" title="일별 수납액" :subtitle="`합계 ${won(rows.reduce((s, p) => s + p.amount, 0))} · ${rows.length}건 · 현금영수증 ${won(receipt.reduce((s, p) => s + p.amount, 0))} (${receipt.length}건)`" :table="[['일', '수납액(원)'], ...daily.map((v, i) => [`${i + 1}일`, v])]">
        <VueApexCharts type="bar" height="240" :options="dailyOptions" :series="[{ name: '수납액', data: daily }]" />
      </ChartCard>
      <ChartCard title="결제 수단" :table="methodTable">
        <VueApexCharts type="donut" height="240" :options="methodOptions" :series="byMethod" />
      </ChartCard>
    </div>
    <section class="card rise">
      <NDataTable
        :data="rows"
        :pagination="{ pageSize: 12 }"
        :columns="columns"
      />
    </section>
  </div>
</template>

<style scoped>
.top {
  margin-bottom: 18px;
}
</style>
