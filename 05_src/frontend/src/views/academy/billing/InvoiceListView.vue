<script setup lang="ts">
/** embedded: 교육비 청구 화면의 탭 안에 넣을 때 (제목·이동 버튼 없이) */
defineProps<{ embedded?: boolean }>()
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NDataTable, NDatePicker, NDrawer, NDrawerContent, NInput, NInputNumber, NSelect, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { Banknote, CreditCard, Receipt, RefreshCw, Search, Send, Wallet } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import CopyField from '@/components/CopyField.vue'
import { PAYSSAM_STATE, syncPaySsamInvoice } from '@/api/payssam'
import { cancelInvoice, currentMonth, invoiceItemsText, listBillingMonths, listInvoices, recordOfflinePayment, sendInvoices, type InvoiceRow } from '@/api/billing'
import MessageSendConfirm from './MessageSendConfirm.vue'
import type { InvoiceStatus, PaymentMethod } from '@/api/types'
import { INVOICE_STATUS, PAYMENT_METHOD } from '@/utils/labels'
import { date, dayjs, fromNow, percent, won, wonCompact } from '@/utils/format'

/** 청구서 (FR-AC-061~063) */
const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const month = ref(currentMonth())
const status = ref<InvoiceStatus | null>(null)
const q = ref('')
const rows = ref<InvoiceRow[]>([])
const loading = ref(false)
const checked = ref<string[]>([])

async function load() {
  loading.value = true
  rows.value = await listInvoices({ month: month.value, status: status.value, q: q.value })
  loading.value = false
}
const months = ref<string[]>([currentMonth()])
onMounted(async () => {
  void load()
  months.value = await listBillingMonths()
})
watch([month, status], load)

const totals = computed(() => {
  const all = rows.value.filter((r) => r.status !== 'CANCELED')
  const billed = all.reduce((s, r) => s + r.total, 0)
  const paid = all.reduce((s, r) => s + r.paid, 0)
  return { billed, paid, unpaid: billed - paid, rate: billed ? (paid / billed) * 100 : 0, count: all.length, unpaidCount: all.filter((r) => r.status === 'UNPAID' || r.status === 'PARTIAL').length }
})

const statusOptions = (['UNPAID', 'PARTIAL', 'PAID', 'CANCELED'] as const).map((s) => ({ label: INVOICE_STATUS[s].label, value: s }))
const methodOptions = (['TRANSFER', 'CASH', 'CARD'] as const).map((m) => ({ label: PAYMENT_METHOD[m], value: m }))

const columns: DataTableColumns<InvoiceRow> = [
  { type: 'selection', disabled: (r) => r.status === 'PAID' || r.status === 'CANCELED' },
  { title: '청구 번호', key: 'invoiceNo', width: 150, render: (r) => h('span', { class: 'num muted' }, r.invoiceNo) },
  {
    title: '학생',
    key: 'studentName',
    // 삭제된 학생의 청구서(수납 기록)는 학생 연결 없이 남는다
    render: (r) =>
      r.studentId
        ? h('a', { class: 'link', onClick: () => router.push(`/students/${r.studentId}`) }, `${r.studentName} (${r.grade})`)
        : h('span', { class: 'muted' }, r.studentName),
  },
  { title: '내용', key: 'title', render: (r) => h('div', null, [h('div', null, r.title), h('div', { class: 'muted small' }, invoiceItemsText(r))]) },
  { title: '청구액', key: 'total', align: 'right', sorter: (a, b) => a.total - b.total, render: (r) => h('div', { class: 'num' }, [h('div', null, won(r.total)), r.discount ? h('div', { class: 'muted small' }, `할인 ${won(r.discount)}`) : null]) },
  { title: '납부액', key: 'paid', align: 'right', render: (r) => h('span', { class: 'num' }, won(r.paid)) },
  { title: '납부기한', key: 'dueDate', width: 110, render: (r) => h('div', null, [h('div', { class: 'num' }, date(r.dueDate, 'MM.DD')), r.overdueDays ? h('div', { class: 'overdue small' }, `${r.overdueDays}일 경과`) : null]) },
  {
    title: '발송',
    key: 'sentAt',
    width: 110,
    render: (r) =>
      h('div', null, [
        h('div', { class: 'muted small' }, r.sentAt ? fromNow(r.sentAt) : '미발송'),
        r.payssamState ? h('div', { class: `small payssam ${r.payssamState}` }, `결제선생 · ${PAYSSAM_STATE[r.payssamState].label}`) : null,
      ]),
  },
  { title: '상태', key: 'status', width: 92, render: (r) => h(StatusBadge, { tone: INVOICE_STATUS[r.status].tone, label: INVOICE_STATUS[r.status].label }) },
  {
    title: '',
    key: 'actions',
    width: 80,
    render: (r) => (r.status === 'UNPAID' || r.status === 'PARTIAL' ? h(NButton, { size: 'tiny', secondary: true, onClick: () => openPay(r) }, () => '수납') : null),
  },
]

// 결제 안내 발송: 받는 사람별 메시지를 먼저 확인한 뒤 보낸다
const confirmSend = ref(false)
const sending = ref(false)
async function send(ids: string[]) {
  sending.value = true
  try {
    const n = await sendInvoices(ids)
    n === ids.length ? message.success(`${n}건의 결제 안내를 보냈습니다.`) : message.warning(`${ids.length}건 중 ${n}건을 보냈습니다. 보호자 연락처·메시지 포인트를 확인하세요.`)
    confirmSend.value = false
    checked.value = []
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '발송하지 못했습니다.')
  } finally {
    sending.value = false
  }
}

function cancel(r: InvoiceRow) {
  dialog.warning({
    title: '청구 취소',
    content: `${r.studentName} 학생의 ${r.title} 청구를 취소할까요?`,
    positiveText: '취소하기',
    negativeText: '닫기',
    onPositiveClick: async () => {
      try {
        await cancelInvoice(r.id)
        message.success('청구를 취소했습니다.')
        payTarget.value = null
        load()
      } catch (e) {
        message.error((e as Error).message)
      }
    },
  })
}

// 결제선생 결제 상태 확인: 콜백을 못 받았을 때 결제선생에서 읽어 수납에 반영한다
const syncing = ref(false)
async function syncPaySsam(r: InvoiceRow) {
  syncing.value = true
  try {
    const { state } = await syncPaySsamInvoice(r.id)
    message.success(`결제선생 상태: ${PAYSSAM_STATE[state].label}`)
    await load()
    const next = rows.value.find((x) => x.id === r.id)
    payTarget.value = next && (next.status === 'UNPAID' || next.status === 'PARTIAL') ? next : null
  } catch (e) {
    message.error(e instanceof Error ? e.message : '결제선생 상태를 확인하지 못했습니다.')
  } finally {
    syncing.value = false
  }
}

// 오프라인 수납 등록 (FR-AC-063)
const payTarget = ref<InvoiceRow | null>(null)
const payForm = ref({ method: 'TRANSFER' as PaymentMethod, amount: 0, at: Date.now() })
function openPay(r: InvoiceRow) {
  payTarget.value = r
  payForm.value = { method: 'TRANSFER', amount: r.total - r.paid, at: Date.now() }
}
async function pay() {
  try {
    await recordOfflinePayment(payTarget.value!.id, payForm.value.method, payForm.value.amount, new Date(payForm.value.at).toISOString())
    message.success('수납을 등록했습니다.')
    payTarget.value = null
    load()
  } catch (e) {
    message.error((e as Error).message)
  }
}
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader :bare="embedded" title="청구서" description="월별 청구서와 납부 상태를 확인하고, 보낼 메시지를 확인한 뒤 결제 안내를 보냅니다.">
      <NButton v-if="!embedded" secondary @click="router.push('/billing/individual')"><template #icon><Receipt :size="16" /></template>개별 청구</NButton>
      <NButton v-if="!embedded" secondary @click="router.push('/billing/batch')"><template #icon><Receipt :size="16" /></template>월 일괄 청구</NButton>
    </PageHeader>

    <div class="grid grid-4 kpis">
      <StatCard label="청구액" :value="totals.billed" :format="(v: number) => wonCompact(v)" unit="원" :icon="Receipt" accent="#7c74ff" :hint="`${totals.count}건`" />
      <StatCard label="수납액" :value="totals.paid" :format="(v: number) => wonCompact(v)" unit="원" :icon="Wallet" accent="#22d3ee" :hint="`수납률 ${percent(totals.rate)}`" />
      <StatCard label="미수금" :value="totals.unpaid" :format="(v: number) => wonCompact(v)" unit="원" :icon="Banknote" accent="#e66767" :hint="`${totals.unpaidCount}건`" />
      <StatCard label="수납률" :value="totals.rate" :decimals="1" unit="%" :icon="Wallet" accent="#3987e5">
        <div class="progress"><div :style="{ width: `${totals.rate}%` }" /></div>
      </StatCard>
    </div>

    <section class="card rise">
      <div class="filters">
        <NSelect v-model:value="month" :options="months.map((m) => ({ label: dayjs(`${m}-01`).format('YYYY년 M월'), value: m }))" style="width: 150px" />
        <NSelect
          v-model:value="status"
          :options="statusOptions"
          placeholder="상태"
          clearable
          style="width: 120px"
        />
        <NInput v-model:value="q" placeholder="학생 이름·청구 번호" clearable style="max-width: 220px" @keyup.enter="load" @clear="load">
          <template #prefix><Search :size="16" /></template>
        </NInput>
        <div class="spacer" />
        <NButton type="primary" :disabled="!checked.length" @click="confirmSend = true"><template #icon><Send :size="16" /></template>결제 안내 발송 {{ checked.length ? `(${checked.length})` : '' }}</NButton>
      </div>
      <NDataTable
        v-model:checked-row-keys="checked"
        :columns="columns"
        :data="rows"
        :loading="loading"
        :row-key="(r: InvoiceRow) => r.id"
        :pagination="{ pageSize: 12 }"
        :scroll-x="1050"
      />
    </section>

    <NDrawer :show="!!payTarget" :width="420" @update:show="(v: boolean) => !v && (payTarget = null)">
      <NDrawerContent v-if="payTarget" title="수납 등록" closable>
        <div class="pay-head">
          <div class="muted small">{{ payTarget.invoiceNo }}</div>
          <h3>{{ payTarget.studentName }} · {{ payTarget.title }}</h3>
          <div class="between">
            <span class="muted">남은 금액</span>
            <b class="big">{{ won(payTarget.total - payTarget.paid) }}</b>
          </div>
        </div>
        <div v-if="payTarget.payssamState" class="payssam-box">
          <div class="between">
            <span><CreditCard :size="15" /> 결제선생 청구서</span>
            <StatusBadge :tone="PAYSSAM_STATE[payTarget.payssamState].tone" :label="PAYSSAM_STATE[payTarget.payssamState].label" />
          </div>
          <CopyField v-if="payTarget.payssamUrl" :value="payTarget.payssamUrl" />
          <div class="between">
            <span class="muted small">{{ payTarget.payssamSentAt ? `${fromNow(payTarget.payssamSentAt)} 발송` : '' }}<template v-if="payTarget.payssamState === 'W'"> · 현장 수납·청구 취소 시 자동 파기</template></span>
            <NButton size="small" secondary :loading="syncing" @click="syncPaySsam(payTarget)"><template #icon><RefreshCw :size="14" /></template>결제 상태 확인</NButton>
          </div>
        </div>
        <div class="form">
          <label>결제 수단</label>
          <NSelect v-model:value="payForm.method" :options="methodOptions" />
          <label>금액</label>
          <NInputNumber v-model:value="payForm.amount" :min="1" :max="payTarget.total - payTarget.paid" :step="10000" style="width: 100%">
            <template #suffix>원</template>
          </NInputNumber>
          <label>수납일</label>
          <NDatePicker v-model:value="payForm.at" type="datetime" />
        </div>
        <template #footer>
          <NButton quaternary type="error" @click="cancel(payTarget)">청구 취소</NButton>
          <div class="spacer" />
          <NButton type="primary" @click="pay">수납 등록</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>
    <MessageSendConfirm v-model:show="confirmSend" kind="INVOICE_SEND" :ids="checked" :sending="sending" @confirm="send" />
  </div>
</template>

<style scoped>
.kpis {
  margin-bottom: 18px;
}
.filters {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.spacer {
  flex: 1;
}
.progress {
  height: 6px;
  border-radius: 6px;
  background: var(--surface-2);
  overflow: hidden;
  margin-top: 10px;
}
.progress div {
  height: 100%;
  background: var(--brand-grad);
}
:deep(.link) {
  cursor: pointer;
  font-weight: 600;
}
:deep(.link:hover) {
  color: var(--brand);
}
:deep(.small) {
  font-size: 12px;
}
:deep(.payssam) {
  font-weight: 600;
  color: var(--brand);
}
:deep(.payssam.F) {
  color: var(--good-text);
}
:deep(.payssam.D),
:deep(.payssam.C) {
  color: var(--text-2);
}
.payssam-box {
  display: grid;
  gap: 10px;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid var(--border);
  margin-bottom: 18px;
}
.payssam-box span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
:deep(.overdue) {
  color: var(--critical-text);
  font-weight: 600;
}
.pay-head {
  padding: 16px;
  border-radius: 14px;
  background: var(--surface-2);
  margin-bottom: 18px;
}
.pay-head h3 {
  margin: 4px 0 12px;
}
.big {
  font-size: 22px;
}
.form {
  display: grid;
  gap: 8px;
}
.form label {
  font-size: 12.5px;
  color: var(--text-2);
  margin-top: 6px;
}
.small {
  font-size: 12px;
}
</style>
