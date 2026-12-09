<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  NAlert,
  NButton,
  NDataTable,
  NDatePicker,
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NModal,
  NRadioButton,
  NRadioGroup,
  NSwitch,
  NTabPane,
  NTabs,
  NTag,
  useDialog,
  useMessage,
  type DataTableColumns,
} from 'naive-ui'
import { ExternalLink, FileText, Plus, RefreshCw, Send } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  RECEIPT_STATUS,
  cancelCashReceipt,
  getCashReceiptSettings,
  issueCashReceipt,
  listCashReceipts,
  listReceiptCandidates,
  refreshCashReceipts,
  saveCashReceiptSettings,
  testCashReceiptSettings,
  type CashReceipt,
  type CashReceiptSettings,
  type ReceiptCandidate,
  type ReceiptType,
} from '@/api/cashReceipts'
import { currentMonth } from '@/api/billing'
import { date, dayjs, won } from '@/utils/format'
import { useAppStore } from '@/stores/app'

/**
 * 회계 관리 > 수납 > 현금영수증. 토스페이먼츠 현금영수증 API로 현장 수납(현금·계좌이체)에 현금영수증을 발급·취소한다.
 * 탭: 발급 대상(그 달 현장 수납) · 발급 내역 · 설정(토스페이먼츠 시크릿 키)
 */
const message = useMessage()
const dialog = useDialog()
const app = useAppStore()
const route = useRoute()
const router = useRouter()
const canIssue = computed(() => app.can('PAYMENT_WRITE'))
const canSetting = computed(() => app.can('SETTINGS_WRITE'))

type Tab = 'targets' | 'history' | 'settings'
const tab = computed<Tab>({
  get: () => (['targets', 'history', 'settings'].includes(route.query.tab as string) ? (route.query.tab as Tab) : 'targets'),
  set: (v) => router.replace({ query: { ...route.query, tab: v } }),
})

const month = ref(dayjs(`${currentMonth()}-01`).valueOf())
const monthText = computed(() => dayjs(month.value).format('YYYY-MM'))
const settings = ref<CashReceiptSettings | null>(null)
const candidates = ref<ReceiptCandidate[]>([])
const receipts = ref<CashReceipt[]>([])
const loading = ref(false)
const onlyTodo = ref(true)
const checked = ref<string[]>([])
const ready = computed(() => !!settings.value?.enabled && !!settings.value?.keyConfigured)

async function load() {
  loading.value = true
  try {
    const [s, c, r] = await Promise.all([getCashReceiptSettings(), listReceiptCandidates(monthText.value), listCashReceipts(monthText.value)])
    settings.value = s
    candidates.value = c
    receipts.value = r
    checked.value = []
  } catch (e) {
    message.error(e instanceof Error ? e.message : '불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)
watch(month, load)

const issued = (c: ReceiptCandidate) => !!c.receipt && c.receipt.status !== 'CANCELED'
const shownCandidates = computed(() => (onlyTodo.value ? candidates.value.filter((c) => !issued(c)) : candidates.value))
const stats = computed(() => ({
  targets: candidates.value.length,
  todo: candidates.value.filter((c) => !issued(c)).length,
  todoAmount: candidates.value.filter((c) => !issued(c)).reduce((s, c) => s + c.amount, 0),
  issuedAmount: receipts.value.filter((r) => r.status !== 'FAILED' && r.status !== 'CANCELED').reduce((s, r) => s + r.amount - r.canceledAmount, 0),
}))

const METHOD: Record<string, string> = { CASH: '현금', TRANSFER: '계좌이체' }
const statusBadge = (r: CashReceipt) => h(StatusBadge, { tone: RECEIPT_STATUS[r.status].tone, label: RECEIPT_STATUS[r.status].label })

const candidateColumns = computed<DataTableColumns<ReceiptCandidate>>(() => [
  { type: 'selection', disabled: (c) => issued(c) || !canIssue.value },
  { title: '수납일', key: 'paidAt', width: 100, render: (c) => date(c.paidAt, 'MM.DD (dd)') },
  { title: '학생', key: 'studentName', width: 110 },
  { title: '내용', key: 'title', minWidth: 160, render: (c) => h('div', { class: 'cell2' }, [h('span', null, c.title), h('span', { class: 'muted small' }, c.invoiceNo)]) },
  { title: '수단', key: 'method', width: 84, render: (c) => METHOD[c.method] ?? c.method },
  { title: '금액', key: 'amount', width: 110, align: 'right', render: (c) => h('span', { class: 'num' }, won(c.amount)) },
  { title: '받는 번호', key: 'guardianPhone', width: 150, render: (c) => c.guardianPhone ?? h('span', { class: 'muted small' }, '자진발급(010-000-1234)') },
  {
    title: '현금영수증',
    key: 'receipt',
    width: 150,
    render: (c) =>
      c.receipt
        ? h('div', { class: 'cell2' }, [statusBadge(c.receipt), c.receipt.issueNumber ? h('span', { class: 'muted small' }, `승인 ${c.receipt.issueNumber}`) : null])
        : c.manualIssued
          ? h(StatusBadge, { tone: 'neutral', label: '수기 발행 표시' })
          : h('span', { class: 'muted small' }, '미발급'),
  },
  {
    title: '',
    key: 'actions',
    width: 90,
    render: (c) =>
      issued(c) || !canIssue.value
        ? null
        : h(NButton, { size: 'small', type: 'primary', ghost: true, disabled: !ready.value, onClick: () => openIssue(c) }, { default: () => '발급' }),
  },
])

const historyColumns = computed<DataTableColumns<CashReceipt>>(() => [
  { title: '요청일시', key: 'requestedAt', width: 130, render: (r) => date(r.requestedAt, 'MM.DD HH:mm') },
  { title: '거래 내용', key: 'orderName', minWidth: 160, render: (r) => h('div', { class: 'cell2' }, [h('span', null, r.orderName), h('span', { class: 'muted small' }, r.studentName ?? '수납 건 없이 발급')]) },
  { title: '용도', key: 'type', width: 84 },
  { title: '번호', key: 'identity', width: 170 },
  {
    title: '금액',
    key: 'amount',
    width: 120,
    align: 'right',
    render: (r) => h('div', { class: 'cell2 right' }, [h('span', { class: 'num' }, won(r.amount)), r.canceledAmount ? h('span', { class: 'muted small' }, `취소 ${won(r.canceledAmount)}`) : null]),
  },
  {
    title: '상태',
    key: 'status',
    width: 170,
    render: (r) =>
      h('div', { class: 'cell2' }, [
        h('div', { class: 'row-gap' }, [statusBadge(r), r.testMode ? h(NTag, { size: 'small', type: 'warning', bordered: false }, { default: () => '테스트' }) : null]),
        r.issueNumber ? h('span', { class: 'muted small' }, `승인번호 ${r.issueNumber}`) : r.status === 'REQUESTED' ? h('span', { class: 'muted small' }, '국세청 승인 대기 (1~2일)') : null,
        r.failureMessage ? h('span', { class: 'err small' }, r.failureMessage) : null,
      ]),
  },
  {
    title: '',
    key: 'actions',
    width: 150,
    render: (r) =>
      h('div', { class: 'row-gap' }, [
        r.receiptUrl ? h(NButton, { size: 'tiny', quaternary: true, tag: 'a', href: r.receiptUrl, target: '_blank' }, { icon: () => h(ExternalLink, { size: 13 }), default: () => '영수증' }) : null,
        ['REQUESTED', 'ISSUED', 'PARTIAL_CANCELED'].includes(r.status) && canIssue.value
          ? h(NButton, { size: 'tiny', type: 'error', ghost: true, disabled: !ready.value, onClick: () => openCancel(r) }, { default: () => '취소' })
          : null,
      ]),
  },
])

// ---------------------------------------------------------------------
// 발급
// ---------------------------------------------------------------------
const issueModal = ref(false)
const issuing = ref(false)
const issueTarget = ref<ReceiptCandidate | null>(null)
const issueForm = ref({ type: '소득공제' as ReceiptType, identity: '', amount: 0 as number | null, orderName: '' })

function openIssue(c: ReceiptCandidate | null) {
  issueTarget.value = c
  issueForm.value = { type: settings.value?.defaultType ?? '소득공제', identity: '', amount: c ? c.amount : null, orderName: c ? c.title : '' }
  issueModal.value = true
}

async function submitIssue() {
  const f = issueForm.value
  if (!issueTarget.value && (!f.amount || !f.orderName.trim())) return message.warning('금액과 거래 내용을 입력하세요.')
  if (f.type === '지출증빙' && !f.identity.trim()) return message.warning('지출증빙용은 사업자등록번호를 입력하세요.')
  issuing.value = true
  try {
    const r = await issueCashReceipt({
      paymentId: issueTarget.value?.paymentId ?? null,
      amount: f.amount || null,
      orderName: f.orderName.trim() || null,
      type: f.type,
      identity: f.identity.trim() || null,
    })
    message.success(`현금영수증 발급을 요청했습니다 (${won(r.amount)})${r.testMode ? ' · 테스트 키라 국세청에는 발급되지 않습니다' : ''}.`)
    issueModal.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '발급하지 못했습니다.')
    await load()
  } finally {
    issuing.value = false
  }
}

/** 선택한 수납을 기본 설정(기본 용도·보호자 휴대폰)으로 한꺼번에 발급 */
function issueChecked() {
  const list = candidates.value.filter((c) => checked.value.includes(c.paymentId) && !issued(c))
  if (!list.length) return message.warning('발급할 수납을 골라 주세요.')
  dialog.info({
    title: '선택 발급',
    content: `${list.length}건 ${won(list.reduce((s, c) => s + c.amount, 0))}을 ${settings.value?.defaultType ?? '소득공제'}용으로 발급합니다. 보호자 휴대폰이 없는 건은 자진발급 번호로 발급합니다.`,
    positiveText: '발급',
    negativeText: '취소',
    onPositiveClick: async () => {
      let ok = 0
      const errors: string[] = []
      for (const c of list) {
        try {
          await issueCashReceipt({ paymentId: c.paymentId })
          ok++
        } catch (e) {
          errors.push(`${c.studentName}: ${e instanceof Error ? e.message : '실패'}`)
        }
      }
      if (errors.length) message.error(`${ok}건 발급 요청 · ${errors.length}건 실패 — ${errors.slice(0, 3).join(' / ')}`, { duration: 8000 })
      else message.success(`${ok}건 발급을 요청했습니다.`)
      await load()
    },
  })
}

// ---------------------------------------------------------------------
// 취소
// ---------------------------------------------------------------------
const cancelModal = ref(false)
const canceling = ref(false)
const cancelTarget = ref<CashReceipt | null>(null)
const cancelAmount = ref<number | null>(null)
function openCancel(r: CashReceipt) {
  cancelTarget.value = r
  cancelAmount.value = r.amount - r.canceledAmount
  cancelModal.value = true
}
async function submitCancel() {
  const r = cancelTarget.value!
  const left = r.amount - r.canceledAmount
  if (!cancelAmount.value || cancelAmount.value <= 0 || cancelAmount.value > left) return message.warning(`1원 ~ ${won(left)} 사이로 입력하세요.`)
  canceling.value = true
  try {
    await cancelCashReceipt(r.id, cancelAmount.value === left ? null : cancelAmount.value)
    message.success('현금영수증을 취소했습니다.')
    cancelModal.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '취소하지 못했습니다.')
  } finally {
    canceling.value = false
  }
}

const refreshing = ref(false)
async function refresh() {
  refreshing.value = true
  try {
    const r = await refreshCashReceipts(monthText.value)
    message.success(r.checked ? `승인 대기 ${r.checked}건 중 ${r.updated}건의 결과를 반영했습니다.` : '승인 대기 중인 건이 없습니다.')
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '새로고침하지 못했습니다.')
  } finally {
    refreshing.value = false
  }
}

// ---------------------------------------------------------------------
// 설정
// ---------------------------------------------------------------------
const form = ref({ enabled: false, defaultType: '소득공제' as ReceiptType, secretKey: '' })
const savingSettings = ref(false)
const testing = ref(false)
watch(settings, (s) => {
  if (s) form.value = { enabled: s.enabled, defaultType: s.defaultType, secretKey: '' }
})
async function saveSettings() {
  savingSettings.value = true
  try {
    settings.value = await saveCashReceiptSettings({ enabled: form.value.enabled, defaultType: form.value.defaultType, secretKey: form.value.secretKey.trim() || null })
    message.success('저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    savingSettings.value = false
  }
}
async function testSettings() {
  testing.value = true
  try {
    const r = await testCashReceiptSettings()
    if (r.ok) message.success(r.message)
    else message.error(r.message)
    settings.value = await getCashReceiptSettings()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '연결 테스트에 실패했습니다.')
  } finally {
    testing.value = false
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="현금영수증" description="현장에서 받은 현금·계좌이체 수납에 토스페이먼츠로 현금영수증을 발급·취소합니다." />

    <NAlert v-if="settings && !ready" type="warning" class="mb" title="현금영수증 발급 설정이 필요합니다">
      설정 탭에서 토스페이먼츠 시크릿 키를 등록하고 사용으로 켜세요.
      <a v-if="canSetting" class="link" @click="tab = 'settings'">설정으로 가기</a>
    </NAlert>
    <NAlert v-else-if="settings?.testMode" type="info" class="mb" title="테스트 키로 연결되어 있습니다">
      지금 발급하는 현금영수증은 토스페이먼츠 테스트 환경에서만 처리되고 국세청에는 발급되지 않습니다. 실제 발급은 운영 키(live_sk_…)로 바꾸세요.
    </NAlert>

    <section class="stats">
      <div class="card stat"><span class="muted small">이달 현장 수납</span><b>{{ stats.targets }}건</b></div>
      <div class="card stat"><span class="muted small">미발급</span><b :class="{ warn: stats.todo }">{{ stats.todo }}건</b><span class="muted small">{{ won(stats.todoAmount) }}</span></div>
      <div class="card stat"><span class="muted small">이달 발급액</span><b>{{ won(stats.issuedAmount) }}</b><span class="muted small">취소분 제외</span></div>
    </section>

    <NTabs v-model:value="tab" type="line" class="tabs">
      <NTabPane name="targets" tab="발급 대상">
        <section class="card rise toolbar">
          <NDatePicker v-model:value="month" type="month" format="yyyy년 M월" :clearable="false" size="small" style="width: 140px" />
          <NRadioGroup v-model:value="onlyTodo" size="small">
            <NRadioButton :value="true">미발급만</NRadioButton>
            <NRadioButton :value="false">전체</NRadioButton>
          </NRadioGroup>
          <div class="grow" />
          <NButton v-if="canIssue" size="small" type="primary" :disabled="!ready || !checked.length" @click="issueChecked">
            <template #icon><Send :size="14" /></template>선택 발급 ({{ checked.length }})
          </NButton>
        </section>
        <section class="card rise">
          <NDataTable
            v-model:checked-row-keys="checked"
            :columns="candidateColumns"
            :data="shownCandidates"
            :loading="loading"
            :row-key="(c: ReceiptCandidate) => c.paymentId"
            size="small"
            :pagination="{ pageSize: 50 }"
            :scroll-x="1000"
          />
        </section>
        <p class="muted small foot">카드 결제는 카드 전표가 증빙이라 현금영수증 대상이 아닙니다. 월별 수납에서 현금·계좌이체로 받은 건만 나옵니다.</p>
      </NTabPane>

      <NTabPane name="history" tab="발급 내역">
        <section class="card rise toolbar">
          <NDatePicker v-model:value="month" type="month" format="yyyy년 M월" :clearable="false" size="small" style="width: 140px" />
          <div class="grow" />
          <NButton v-if="canIssue" size="small" :loading="refreshing" :disabled="!ready" @click="refresh"><template #icon><RefreshCw :size="14" /></template>승인 결과 새로고침</NButton>
          <NButton v-if="canIssue" size="small" secondary :disabled="!ready" @click="openIssue(null)"><template #icon><Plus :size="14" /></template>따로 발급</NButton>
        </section>
        <section class="card rise">
          <NDataTable :columns="historyColumns" :data="receipts" :loading="loading" :row-key="(r: CashReceipt) => r.id" size="small" :pagination="{ pageSize: 50 }" :scroll-x="1000" />
        </section>
        <p class="muted small foot">토스페이먼츠는 발급 요청 후 1~2일 뒤 국세청 승인 여부를 확정합니다. '승인 결과 새로고침'으로 승인번호를 받아 오세요.</p>
      </NTabPane>

      <NTabPane v-if="canSetting" name="settings" tab="설정">
        <section class="card rise settings">
          <NForm label-placement="top" :show-feedback="false" class="form">
            <NFormItem label="현금영수증 발급 사용">
              <NSwitch v-model:value="form.enabled"><template #checked>사용</template><template #unchecked>사용 안 함</template></NSwitch>
            </NFormItem>
            <NFormItem label="토스페이먼츠 시크릿 키 (API 개별 연동 키)">
              <div class="key">
                <NInput v-model:value="form.secretKey" type="password" show-password-on="click" :placeholder="settings?.keyConfigured ? `등록됨 (…${settings.keyLast4}) · 바꿀 때만 입력` : 'test_sk_… 또는 live_sk_…'" />
                <div v-if="settings?.keyConfigured" class="muted small">
                  <NTag size="small" :type="settings.testMode ? 'warning' : 'success'" :bordered="false">{{ settings.testMode ? '테스트 키' : '운영 키' }}</NTag>
                  등록 {{ settings.keyUpdatedAt ? date(settings.keyUpdatedAt, 'YYYY.MM.DD HH:mm') : '' }}
                </div>
              </div>
            </NFormItem>
            <NFormItem label="기본 용도">
              <NRadioGroup v-model:value="form.defaultType">
                <NRadioButton value="소득공제">소득공제 (보호자 휴대폰)</NRadioButton>
                <NRadioButton value="지출증빙">지출증빙 (사업자번호)</NRadioButton>
              </NRadioGroup>
            </NFormItem>
            <div class="row-gap">
              <NButton type="primary" :loading="savingSettings" @click="saveSettings">저장</NButton>
              <NButton :loading="testing" :disabled="!settings?.keyConfigured" @click="testSettings">연결 테스트</NButton>
              <span v-if="settings?.lastTestMessage" :class="settings.status === 'OK' ? 'ok small' : 'err small'">{{ settings.lastTestMessage }}</span>
            </div>
          </NForm>
          <div class="guide">
            <h4><FileText :size="15" /> 키 받는 방법</h4>
            <ol>
              <li><a class="link" href="https://developers.tosspayments.com" target="_blank" rel="noopener">토스페이먼츠 개발자센터</a>에 로그인합니다.</li>
              <li><b>API 키</b> 메뉴에서 <b>API 개별 연동 키</b>의 <b>시크릿 키</b>를 복사합니다. 테스트는 <code>test_sk_…</code>, 실제 발급은 가맹점 계약 후 <code>live_sk_…</code> 입니다.</li>
              <li>결제위젯용 키(<code>test_gsk_…</code>)는 현금영수증 API에 쓸 수 없습니다.</li>
              <li>운영 키로 발급하려면 토스페이먼츠에서 현금영수증 가맹점으로 등록되어 있어야 합니다.</li>
            </ol>
            <p class="muted small">키는 암호화해 저장하며 화면에는 끝 4자리만 보여 줍니다.</p>
          </div>
        </section>
      </NTabPane>
    </NTabs>

    <NModal v-model:show="issueModal" preset="card" :title="issueTarget ? '현금영수증 발급' : '현금영수증 따로 발급'" style="width: 460px">
      <NForm label-placement="top" :show-feedback="false" class="form">
        <div v-if="issueTarget" class="target muted small">{{ issueTarget.studentName }} · {{ issueTarget.title }} · {{ METHOD[issueTarget.method] }} {{ won(issueTarget.amount) }}</div>
        <NFormItem label="용도">
          <NRadioGroup v-model:value="issueForm.type">
            <NRadioButton value="소득공제">소득공제</NRadioButton>
            <NRadioButton value="지출증빙">지출증빙</NRadioButton>
          </NRadioGroup>
        </NFormItem>
        <NFormItem :label="issueForm.type === '소득공제' ? '휴대폰 번호 또는 현금영수증 카드 번호' : '사업자등록번호'">
          <NInput
            v-model:value="issueForm.identity"
            :placeholder="issueForm.type === '소득공제' ? (issueTarget?.guardianPhone ? `비우면 보호자 휴대폰 (${issueTarget.guardianPhone})` : '비우면 자진발급 (010-000-1234)') : '숫자 10자리'"
          />
        </NFormItem>
        <NFormItem v-if="!issueTarget" label="거래 내용"><NInput v-model:value="issueForm.orderName" placeholder="예: 교재비 현금 수납" maxlength="100" /></NFormItem>
        <NFormItem label="금액(원)">
          <NInputNumber v-model:value="issueForm.amount" :min="1" :max="issueTarget?.amount" :show-button="false" style="width: 100%" :format="(v: number | null) => (v == null ? '' : v.toLocaleString())" :parse="(s: string) => Number(s.replace(/[^0-9]/g, ''))" />
        </NFormItem>
      </NForm>
      <template #footer>
        <div class="footer">
          <NButton @click="issueModal = false">닫기</NButton>
          <NButton type="primary" :loading="issuing" @click="submitIssue">발급</NButton>
        </div>
      </template>
    </NModal>

    <NModal v-model:show="cancelModal" preset="card" title="현금영수증 취소" style="width: 420px">
      <div v-if="cancelTarget" class="form">
        <div class="muted small">{{ cancelTarget.orderName }} · {{ cancelTarget.identity }} · 발급 {{ won(cancelTarget.amount) }}{{ cancelTarget.canceledAmount ? ` (취소 ${won(cancelTarget.canceledAmount)})` : '' }}</div>
        <NFormItem label="취소 금액 (일부만 취소하려면 금액을 줄이세요)" :show-feedback="false">
          <NInputNumber v-model:value="cancelAmount" :min="1" :max="cancelTarget.amount - cancelTarget.canceledAmount" :show-button="false" style="width: 100%" :format="(v: number | null) => (v == null ? '' : v.toLocaleString())" :parse="(s: string) => Number(s.replace(/[^0-9]/g, ''))" />
        </NFormItem>
      </div>
      <template #footer>
        <div class="footer">
          <NButton @click="cancelModal = false">닫기</NButton>
          <NButton type="error" :loading="canceling" @click="submitCancel">취소 발급</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.mb {
  margin-bottom: 12px;
}
.stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}
.stat {
  padding: 14px 16px;
  display: grid;
  gap: 4px;
}
.stat b {
  font-size: 18px;
}
.stat b.warn {
  color: var(--warning, #d97706);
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
.foot {
  margin-top: 10px;
}
:deep(.cell2) {
  display: grid;
  gap: 2px;
}
:deep(.cell2.right) {
  justify-items: end;
}
:deep(.row-gap),
.row-gap {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
:deep(.err),
.err {
  color: var(--critical, #dc2626);
}
.ok {
  color: var(--good-text, #15803d);
}
.settings {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 24px;
  padding: 20px;
}
.form {
  display: grid;
  gap: 14px;
}
.key {
  display: grid;
  gap: 6px;
  width: 100%;
}
.guide {
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--surface-2, #f8fafc);
  font-size: 13px;
}
.guide h4 {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 8px;
}
.guide ol {
  margin: 0 0 8px;
  padding-left: 18px;
  display: grid;
  gap: 6px;
}
.target {
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--surface-2, #f8fafc);
}
.footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
@media (max-width: 900px) {
  .settings {
    grid-template-columns: 1fr;
  }
}
</style>
