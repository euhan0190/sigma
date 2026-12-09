<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NCheckbox, NDataTable, NDatePicker, NInput, NInputNumber, NRadioButton, NRadioGroup, NSelect, NTabPane, NTabs, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { Check, Search, Undo2 } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import OverdueView from './OverdueView.vue'
import PaymentListView from './PaymentListView.vue'
import { cancelCollection, collectPayment, currentMonth, listCollections, setCashReceipt, type CollectRow, type CollectState } from '@/api/billing'
import type { PaymentMethod } from '@/api/types'
import { PAYMENT_METHOD } from '@/utils/labels'
import { date, dayjs, won } from '@/utils/format'
import { useAppStore } from '@/stores/app'

/**
 * 회계 관리 > 월별 수납. 탭: 월별 수납 · 미납 관리 · 수납 내역
 * 월을 고르면 학생별로 받아야 할 수강료가 나오고, 납부금액(기본 = 남은 수강료)을 고쳐 납부완료 처리한다.
 * 납부금액이 수강료보다 적으면 차액은 '수납 조정'으로 감액하고 완납으로 닫는다. 청구서가 없으면 그 달 청구서를 만들어 바로 수납한다.
 * 잘못 입력했으면 납부완료 취소로 미납으로 되돌린다. 현금영수증 발행 여부를 체크해 집계한다.
 */
const message = useMessage()
const dialog = useDialog()
const app = useAppStore()
const route = useRoute()
const router = useRouter()
const canPay = computed(() => app.can('PAYMENT_WRITE'))

type Tab = 'collect' | 'overdue' | 'payments'
const TABS: Tab[] = ['collect', 'overdue', 'payments']
const tab = computed<Tab>({
  get: () => {
    const q = route.query.tab as Tab
    if (TABS.includes(q) && (q !== 'collect' || canPay.value)) return q
    return canPay.value ? 'collect' : 'overdue'
  },
  set: (v) => router.replace({ query: { ...route.query, tab: v } }),
})
const HEAD: Record<Tab, { title: string; desc: string }> = {
  collect: { title: '월별 수납', desc: '월을 고르면 학생별로 받아야 할 수강료가 나옵니다. 납부금액을 확인·조정하고 납부완료 처리하세요.' },
  overdue: { title: '미납 관리', desc: '납부기한이 지난 청구를 확인하고 보호자에게 안내합니다.' },
  payments: { title: '수납 내역', desc: '온라인 결제와 현금·계좌 수납 내역입니다.' },
}

const month = ref(dayjs(`${currentMonth()}-01`).valueOf())
const monthText = computed(() => dayjs(month.value).format('YYYY-MM'))
const rows = ref<CollectRow[]>([])
const loading = ref(false)
/** 학생별 입력한 납부금액 */
const amounts = ref<Record<string, number | null>>({})
/** 학생별 현금영수증 체크 (납부완료 전) */
const receipts = ref<Record<string, boolean>>({})
const method = ref<PaymentMethod>('CASH')
const filter = ref<'ALL' | 'TODO' | 'DONE'>('TODO')
const keyword = ref('')
const busy = ref<string | null>(null)

const remaining = (r: CollectRow) => Math.max(0, r.tuition - r.adjusted - r.paid)
const done = (r: CollectRow) => r.state === 'PAID'

async function load() {
  if (!canPay.value) return
  loading.value = true
  try {
    rows.value = await listCollections(monthText.value)
    amounts.value = Object.fromEntries(rows.value.map((r) => [r.studentId, remaining(r)]))
    receipts.value = {}
  } catch (e) {
    message.error(e instanceof Error ? e.message : '불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)
watch(month, load)

function replaceRow(updated: CollectRow) {
  const i = rows.value.findIndex((x) => x.studentId === updated.studentId)
  if (i >= 0) rows.value[i] = updated
  amounts.value[updated.studentId] = remaining(updated)
}

const shown = computed(() =>
  rows.value.filter((r) => {
    if (filter.value === 'TODO' && (done(r) || r.state === 'NO_TUITION')) return false
    if (filter.value === 'DONE' && !done(r)) return false
    const k = keyword.value.trim()
    return !k || r.name.includes(k) || r.studentNo.includes(k)
  }),
)
const summary = computed(() => {
  const billable = rows.value.filter((r) => r.state !== 'NO_TUITION')
  return {
    tuition: billable.reduce((s, r) => s + r.tuition, 0),
    paid: billable.reduce((s, r) => s + r.paid, 0),
    adjusted: billable.reduce((s, r) => s + r.adjusted, 0),
    todo: billable.filter((r) => !done(r)).length,
    done: billable.filter(done).length,
    receipt: billable.reduce((s, r) => s + r.cashReceiptAmount, 0),
    receiptCount: billable.filter((r) => r.cashReceipt).length,
  }
})

const STATE: Record<CollectState, { label: string; tone: 'good' | 'warning' | 'critical' | 'neutral' | 'info' }> = {
  NO_TUITION: { label: '수강료 없음', tone: 'neutral' },
  NOT_ISSUED: { label: '미납', tone: 'warning' },
  UNPAID: { label: '미납', tone: 'warning' },
  PARTIAL: { label: '일부 납부', tone: 'info' },
  PAID: { label: '납부완료', tone: 'good' },
}

function pay(r: CollectRow) {
  const amount = amounts.value[r.studentId] ?? 0
  const left = remaining(r)
  if (amount > left) return message.warning(`받을 금액(${won(left)})보다 많이 입력할 수 없습니다.`)
  const short = left - amount
  const receipt = amount > 0 && !!receipts.value[r.studentId]
  dialog.info({
    title: '납부완료 처리',
    content: `${r.name} · ${dayjs(month.value).format('M')}월 수강료 ${won(left)} 중 ${won(amount)}을(를) ${PAYMENT_METHOD[method.value]}(으)로 받고 납부완료 처리합니다.${receipt ? ' (현금영수증 발행)' : ''}${short > 0 ? ` 차액 ${won(short)}은 감액(수납 조정)됩니다.` : ''}`,
    positiveText: '납부완료',
    negativeText: '취소',
    onPositiveClick: async () => {
      busy.value = r.studentId
      try {
        replaceRow(await collectPayment({ month: monthText.value, studentId: r.studentId, amount, method: method.value, cashReceipt: receipt }))
        delete receipts.value[r.studentId]
        message.success(`${r.name} 납부완료 처리했습니다.`)
      } catch (e) {
        message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
      } finally {
        busy.value = null
      }
    },
  })
}

function cancel(r: CollectRow) {
  if (!r.invoiceId) return
  dialog.warning({
    title: '납부완료 취소',
    content: `${r.name} · ${dayjs(month.value).format('M')}월 납부(${won(r.paid)})${r.adjusted ? `와 수납 조정(-${won(r.adjusted)})` : ''}을 취소하고 미납으로 되돌립니다. 취소한 뒤 금액을 다시 입력해 납부완료 처리하세요.`,
    positiveText: '납부완료 취소',
    negativeText: '닫기',
    onPositiveClick: async () => {
      busy.value = r.studentId
      try {
        replaceRow(await cancelCollection(r.invoiceId!))
        message.success(`${r.name} 납부완료를 취소했습니다.`)
      } catch (e) {
        message.error(e instanceof Error ? e.message : '취소하지 못했습니다.')
      } finally {
        busy.value = null
      }
    },
  })
}

async function toggleReceipt(r: CollectRow, issued: boolean) {
  if (!done(r) && r.state !== 'PARTIAL') {
    receipts.value[r.studentId] = issued
    return
  }
  busy.value = r.studentId
  try {
    replaceRow(await setCashReceipt(r.invoiceId!, issued))
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  } finally {
    busy.value = null
  }
}

const methodOptions = (Object.keys(PAYMENT_METHOD) as PaymentMethod[]).map((value) => ({ value, label: PAYMENT_METHOD[value] }))

const columns = computed<DataTableColumns<CollectRow>>(() => [
  { title: '번호', key: 'studentNo', width: 70 },
  { title: '이름', key: 'name', width: 100 },
  { title: '학년', key: 'grade', width: 64 },
  { title: '수강 항목', key: 'items', ellipsis: { tooltip: true }, render: (r) => r.items || '-' },
  { title: '수강료', key: 'tuition', width: 120, align: 'right', render: (r) => (r.state === 'NO_TUITION' ? '-' : won(r.tuition)) },
  {
    title: '납부금액',
    key: 'amount',
    width: 170,
    render: (r) => {
      if (r.state === 'NO_TUITION') return '-'
      if (done(r)) return h('span', { class: 'paid' }, [won(r.paid), r.adjusted ? h('span', { class: 'muted small' }, ` (조정 -${won(r.adjusted)})`) : null])
      return h(
        NInputNumber,
        {
          value: amounts.value[r.studentId] ?? 0,
          min: 0,
          max: remaining(r),
          step: 10000,
          size: 'small',
          showButton: false,
          disabled: !canPay.value,
          format: (v: number | null) => (v === null ? '' : v.toLocaleString('ko-KR')),
          parse: (s: string) => Number(s.replace(/[^0-9]/g, '')) || 0,
          'onUpdate:value': (v: number | null) => (amounts.value[r.studentId] = v ?? 0),
        },
        { suffix: () => '원' },
      )
    },
  },
  {
    title: '현금영수증',
    key: 'cashReceipt',
    width: 96,
    align: 'center',
    render: (r) =>
      r.state === 'NO_TUITION'
        ? null
        : h(NCheckbox, {
            checked: done(r) || r.state === 'PARTIAL' ? r.cashReceipt : !!receipts.value[r.studentId],
            disabled: !canPay.value || busy.value === r.studentId,
            'onUpdate:checked': (v: boolean) => toggleReceipt(r, v),
          }),
  },
  { title: '상태', key: 'state', width: 100, render: (r) => h(StatusBadge, { tone: STATE[r.state].tone, label: r.state === 'PARTIAL' ? `일부 ${won(r.paid)}` : STATE[r.state].label }) },
  { title: '납부일', key: 'paidAt', width: 90, render: (r) => (r.paidAt ? date(r.paidAt, 'MM.DD') : '') },
  {
    title: '',
    key: 'action',
    width: 130,
    render: (r) => {
      if (r.state === 'NO_TUITION') return null
      if (done(r))
        return h(
          NButton,
          { size: 'small', secondary: true, disabled: !canPay.value, loading: busy.value === r.studentId, onClick: () => cancel(r) },
          { icon: () => h(Undo2, { size: 14 }), default: () => '납부완료 취소' },
        )
      return h(
        NButton,
        { size: 'small', type: 'primary', disabled: !canPay.value, loading: busy.value === r.studentId, onClick: () => pay(r) },
        { icon: () => h(Check, { size: 14 }), default: () => '납부완료' },
      )
    },
  },
])
</script>

<template>
  <div class="page">
    <PageHeader :title="HEAD[tab].title" :description="HEAD[tab].desc" />
    <NTabs v-model:value="tab" type="line" class="tabs">
      <NTabPane v-if="canPay" name="collect" tab="월별 수납">
        <section class="card rise toolbar">
          <NDatePicker v-model:value="month" type="month" format="yyyy년 M월" :clearable="false" style="width: 150px" />
          <NRadioGroup v-model:value="filter" size="small">
            <NRadioButton value="TODO">미납 {{ summary.todo }}</NRadioButton>
            <NRadioButton value="DONE">납부완료 {{ summary.done }}</NRadioButton>
            <NRadioButton value="ALL">전체</NRadioButton>
          </NRadioGroup>
          <NInput v-model:value="keyword" size="small" placeholder="이름·번호" clearable style="width: 150px"><template #prefix><Search :size="14" /></template></NInput>
          <div class="grow" />
          <span class="muted small">결제 수단</span>
          <NSelect v-model:value="method" :options="methodOptions" size="small" style="width: 120px" />
        </section>
        <section class="stats">
          <div class="card stat"><span class="muted small">수강료 합계</span><b>{{ won(summary.tuition) }}</b></div>
          <div class="card stat"><span class="muted small">납부액</span><b>{{ won(summary.paid) }}</b></div>
          <div class="card stat"><span class="muted small">수납 조정(감액)</span><b>{{ won(summary.adjusted) }}</b></div>
          <div class="card stat"><span class="muted small">남은 금액</span><b>{{ won(Math.max(0, summary.tuition - summary.paid - summary.adjusted)) }}</b></div>
          <div class="card stat">
            <span class="muted small">현금영수증 발행</span><b>{{ won(summary.receipt) }}</b><span class="muted small">{{ summary.receiptCount }}명</span>
          </div>
        </section>
        <section class="card rise">
          <NDataTable :columns="columns" :data="shown" :loading="loading" :row-key="(r: CollectRow) => r.studentId" size="small" :pagination="{ pageSize: 50 }" :scroll-x="1000" />
        </section>
      </NTabPane>
      <NTabPane name="overdue" tab="미납 관리">
        <OverdueView embedded />
      </NTabPane>
      <NTabPane name="payments" tab="수납 내역">
        <PaymentListView embedded />
      </NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.tabs :deep(.n-tabs-nav) {
  margin-bottom: 14px;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 12px 16px;
  margin-bottom: 12px;
}
.grow {
  flex: 1;
}
.stats {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}
.stat {
  padding: 14px 16px;
  display: grid;
  gap: 4px;
  align-content: start;
}
.stat b {
  font-size: 18px;
}
@media (max-width: 1100px) {
  .stats {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 720px) {
  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.paid {
  font-weight: 600;
}
</style>
