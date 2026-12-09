<script setup lang="ts">
/** embedded: 월별 수납 화면의 탭으로 넣을 때 */
defineProps<{ embedded?: boolean }>()
import { computed, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import VueApexCharts from '@/components/apex'
import { NButton, NDataTable, useMessage, type DataTableColumns } from 'naive-ui'
import { BellRing } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { listOverdue, remindInvoices, type OverdueRow } from '@/api/billing'
import MessageSendConfirm from './MessageSendConfirm.vue'
import { useChartBase } from '@/composables/useChart'
import { fromNow, maskPhone, num, won, wonCompact } from '@/utils/format'

/** 미납 관리 (FR-AC-064) */
const router = useRouter()
const message = useMessage()
const rows = ref<OverdueRow[]>([])
const checked = ref<string[]>([])
async function load() {
  rows.value = await listOverdue()
}
onMounted(load)

const tone = (days: number) => (days >= 30 ? 'critical' : days >= 7 ? 'serious' : days > 0 ? 'warning' : 'neutral')
const label = (days: number) => (days >= 30 ? `${days}일 · 장기` : days > 0 ? `${days}일 경과` : '기한 전')

// 연체 기간별 금액 (순서 있는 구간 → 단일 색)
const AGING = [
  { label: '기한 전', test: (d: number) => d === 0 },
  { label: '1~6일', test: (d: number) => d >= 1 && d < 7 },
  { label: '7~29일', test: (d: number) => d >= 7 && d < 30 },
  { label: '30일 이상', test: (d: number) => d >= 30 },
]
const aging = computed(() => AGING.map((a) => ({ label: a.label, amount: rows.value.filter((r) => a.test(r.days)).reduce((s, r) => s + r.amount, 0), count: rows.value.filter((r) => a.test(r.days)).length })))
const { base, colors } = useChartBase()
const agingOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 230 },
    colors: [colors.value[7]!],
    plotOptions: { bar: { columnWidth: '50%', borderRadius: 4, borderRadiusApplication: 'end' } },
    xaxis: { categories: aging.value.map((a) => a.label) },
    yaxis: { labels: { formatter: (v: number) => wonCompact(v) } },
    tooltip: { y: { formatter: (v: number) => won(v) } },
  }),
)

const columns: DataTableColumns<OverdueRow> = [
  { type: 'selection' },
  { title: '학생', key: 'name', render: (r) => h('a', { class: 'link', onClick: () => router.push(`/students/${r.studentId}`) }, `${r.name} (${r.grade})`) },
  { title: '수강 반', key: 'classes', ellipsis: { tooltip: true } },
  { title: '보호자', key: 'guardianName', render: (r) => h('div', null, [h('div', null, r.guardianName), h('div', { class: 'muted small' }, maskPhone(r.guardianPhone))]) },
  { title: '미납액', key: 'amount', align: 'right', sorter: (a, b) => a.amount - b.amount, render: (r) => h('b', { class: 'num' }, won(r.amount)) },
  { title: '건수', key: 'invoices', width: 64, align: 'center' },
  { title: '연체', key: 'days', sorter: (a, b) => a.days - b.days, render: (r) => h(StatusBadge, { tone: tone(r.days), label: label(r.days) }) },
  { title: '최근 독촉', key: 'lastRemindedAt', render: (r) => h('span', { class: 'muted small' }, r.lastRemindedAt ? fromNow(r.lastRemindedAt) : '없음') },
]

// 미납 안내: 받는 사람별 메시지를 먼저 확인한 뒤 보낸다
const confirmIds = ref<string[]>([])
const confirmShow = ref(false)
const sending = ref(false)
function remind(ids: string[]) {
  confirmIds.value = ids
  confirmShow.value = true
}
async function sendRemind(ids: string[]) {
  sending.value = true
  try {
    const n = await remindInvoices(ids)
    n === ids.length ? message.success(`${n}명의 보호자에게 미납 안내를 보냈습니다.`) : message.warning(`${ids.length}명 중 ${n}명에게 보냈습니다. 보호자 연락처·메시지 포인트를 확인하세요.`)
    confirmShow.value = false
    checked.value = []
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '발송하지 못했습니다.')
  } finally {
    sending.value = false
  }
}
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader :bare="embedded" title="미납 관리" description="납부기한이 지난 청구를 확인하고 보호자에게 안내합니다.">
      <NButton type="primary" :disabled="!checked.length" @click="remind(checked)"><template #icon><BellRing :size="16" /></template>선택 {{ checked.length }}명 독촉</NButton>
    </PageHeader>
    <div class="grid grid-3 top">
      <ChartCard class="span-2" title="연체 기간별 미수금" :table="[['구간', '인원', '금액(원)'], ...aging.map((a) => [a.label, a.count, a.amount])]">
        <VueApexCharts type="bar" height="230" :options="agingOptions" :series="[{ name: '미수금', data: aging.map((a) => a.amount) }]" />
      </ChartCard>
      <section class="card rise sum">
        <span class="muted">총 미수금</span>
        <b class="big">{{ won(rows.reduce((s, r) => s + r.amount, 0)) }}</b>
        <span class="muted">{{ num(rows.length) }}명 · 장기(30일+) {{ rows.filter((r) => r.days >= 30).length }}명</span>
        <NButton secondary block style="margin-top: 16px" @click="remind(rows.filter((r) => r.days > 0).map((r) => r.studentId))">기한 지난 전원에게 독촉</NButton>
        <p class="muted small">자동 독촉: 기한 3일 경과 시 매일 10:00 (학원 설정에서 변경)</p>
      </section>
    </div>
    <section class="card rise">
      <NDataTable v-model:checked-row-keys="checked" :columns="columns" :data="rows" :row-key="(r: OverdueRow) => r.studentId" :pagination="{ pageSize: 12 }" :scroll-x="980" />
    </section>
    <MessageSendConfirm v-model:show="confirmShow" kind="INVOICE_REMIND" :ids="confirmIds" :sending="sending" @confirm="sendRemind" />
  </div>
</template>

<style scoped>
.top {
  margin-bottom: 18px;
}
.sum {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 6px;
}
.big {
  font-size: 30px;
  font-weight: 800;
  color: var(--critical-text);
}
.small {
  font-size: 12px;
}
:deep(.link) {
  cursor: pointer;
  font-weight: 600;
}
:deep(.small) {
  font-size: 12px;
}
</style>
