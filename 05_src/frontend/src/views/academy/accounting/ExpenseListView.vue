<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  NAlert,
  NButton,
  NDataTable,
  NDatePicker,
  NDrawer,
  NDrawerContent,
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NPopconfirm,
  NRadioButton,
  NRadioGroup,
  NSelect,
  NSlider,
  NSwitch,
  NTooltip,
  useMessage,
  type DataTableColumns,
} from 'naive-ui'
import { BookOpen, Download, Paperclip, Plus, Search, Table2, Trash2, Upload } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import AuthFile from '@/components/AuthFile.vue'
import GridEditor, { type GridColumn, type GridInitialRow } from '@/components/GridEditor.vue'
import {
  DEFAULT_SETTING,
  FLAGS,
  PAY_METHODS,
  PROOF_TYPES,
  accountOf,
  accountOptions,
  bulkSaveExpenses,
  createExpense,
  deleteExpense,
  deleteExpenseFile,
  downloadCsv,
  getAccountingSetting,
  listExpenses,
  liveFlags,
  loadExpenseFile,
  payOptions,
  proofOptions,
  setSpouseExcluded,
  updateExpense,
  uploadExpenseFiles,
  type AccountingSetting,
  type Expense,
  type ExpenseFlag,
  type ExpenseSave,
} from '@/api/accounting'
import { dayjs, won } from '@/utils/format'

/**
 * 회계 관리 > 지출 관리. 지출 한 건 = 간편장부 한 줄.
 * 입력하는 순간 계정과목·결제수단·증빙이 함께 붙고, 국세청 증빙 기준에 맞지 않는 건은 '확인 사항'으로 표시한다.
 */
const route = useRoute()
const router = useRouter()
const message = useMessage()

const year = ref(Number(route.query.year) || dayjs().year())
const month = ref<number>(Number(route.query.month) || 0) // 0 = 전체 월
const filter = ref<'ALL' | 'CHECK' | 'NO_FILE' | 'SPOUSE'>((route.query.filter as 'CHECK') || 'ALL')
const account = ref<string | null>((route.query.account as string) || null)
const keyword = ref('')
const rows = ref<Expense[]>([])
const setting = ref<AccountingSetting>(DEFAULT_SETTING)
const loading = ref(false)
const checked = ref<string[]>([])

watch([year, month, filter, account], () =>
  router.replace({ query: { year: String(year.value), month: month.value ? String(month.value) : undefined, filter: filter.value === 'ALL' ? undefined : filter.value, account: account.value || undefined } }),
)

async function load() {
  loading.value = true
  try {
    const from = month.value ? dayjs(`${year.value}-${String(month.value).padStart(2, '0')}-01`) : dayjs(`${year.value}-01-01`)
    const to = month.value ? from.endOf('month') : dayjs(`${year.value}-12-31`)
    const [list, s] = await Promise.all([listExpenses(from.format('YYYY-MM-DD'), to.format('YYYY-MM-DD')), getAccountingSetting()])
    rows.value = list
    setting.value = s
    checked.value = []
  } catch (e) {
    message.error(e instanceof Error ? e.message : '지출 목록을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)
watch([year, month], load)

const closed = computed(() => setting.value.closedYears.includes(year.value))
const yearOptions = computed(() => {
  const now = dayjs().year()
  return [now + 1, now, now - 1, now - 2, now - 3, now - 4].map((y) => ({ label: `${y}년`, value: y }))
})
const monthOptions = [{ label: '전체 월', value: 0 }, ...Array.from({ length: 12 }, (_, i) => ({ label: `${i + 1}월`, value: i + 1 }))]

const CHECK_FLAGS: ExpenseFlag[] = ['NOT_DEDUCTIBLE', 'PENALTY', 'EVENT_NO_NOTICE', 'ASSET', 'SPOUSE', 'ENT_SPOUSE']
const shown = computed(() => {
  const k = keyword.value.trim()
  return rows.value.filter((r) => {
    if (account.value && r.account !== account.value) return false
    if (filter.value === 'CHECK' && !r.flags.some((f) => CHECK_FLAGS.includes(f))) return false
    if (filter.value === 'NO_FILE' && !r.flags.includes('NO_FILE')) return false
    if (filter.value === 'SPOUSE' && r.payMethod !== 'SPOUSE_CARD') return false
    if (k && !(r.merchant.includes(k) || (r.memo ?? '').includes(k) || (r.counterparty ?? '').includes(k))) return false
    return true
  })
})
const stats = computed(() => ({
  amount: rows.value.reduce((s, r) => s + r.amount, 0),
  deductible: rows.value.reduce((s, r) => s + r.deductible, 0),
  check: rows.value.filter((r) => r.flags.some((f) => CHECK_FLAGS.includes(f))).length,
  noFile: rows.value.filter((r) => r.flags.includes('NO_FILE')).length,
  spouse: rows.value.filter((r) => r.payMethod === 'SPOUSE_CARD').length,
}))

function flagBadges(flags: ExpenseFlag[]) {
  const list = flags.filter((f) => f !== 'RATIO')
  if (!list.length) return h(StatusBadge, { tone: 'good', label: '정상' })
  return h(
    'div',
    { class: 'flags' },
    list.map((f) => h(NTooltip, { style: 'max-width: 320px' }, { trigger: () => h('span', null, [h(StatusBadge, { tone: FLAGS[f].tone, label: FLAGS[f].label })]), default: () => FLAGS[f].help })),
  )
}

const columns = computed<DataTableColumns<Expense>>(() => [
  { type: 'selection' },
  { title: '날짜', key: 'spentOn', width: 100, sorter: (a, b) => a.spentOn.localeCompare(b.spentOn), render: (r) => dayjs(r.spentOn).format('MM.DD (dd)') },
  {
    title: '거래처·내용',
    key: 'merchant',
    minWidth: 180,
    render: (r) =>
      h('div', { class: 'cell2' }, [
        h('a', { class: 'link', onClick: () => openEdit(r) }, r.merchant),
        r.counterparty || r.memo ? h('span', { class: 'muted small' }, [r.counterparty, r.memo].filter(Boolean).join(' · ')) : null,
      ]),
  },
  { title: '계정과목', key: 'accountLabel', width: 140 },
  { title: '결제', key: 'payMethod', width: 96, render: (r) => PAY_METHODS[r.payMethod] },
  { title: '증빙', key: 'proofType', width: 130, render: (r) => h('span', null, [PROOF_TYPES[r.proofType], r.files.length ? h('span', { class: 'clip' }, [h(Paperclip, { size: 12 }), r.files.length]) : null]) },
  { title: '금액', key: 'amount', width: 110, align: 'right', sorter: (a, b) => a.amount - b.amount, render: (r) => h('span', { class: 'num' }, won(r.amount)) },
  {
    title: '경비 반영',
    key: 'deductible',
    width: 110,
    align: 'right',
    render: (r) => h('span', { class: ['num', r.deductible < r.amount ? 'dim' : ''] }, [won(r.deductible), r.businessRatio < 100 ? h('span', { class: 'muted small' }, ` (${r.businessRatio}%)`) : null]),
  },
  { title: '확인 사항', key: 'flags', minWidth: 160, render: (r) => flagBadges(r.flags) },
])

// ---------------------------------------------------------------------
// 입력·수정
// ---------------------------------------------------------------------
const drawer = ref(false)
const editing = ref<Expense | null>(null)
const saving = ref(false)
const form = ref<ExpenseSave & { date: number }>(blankForm())
const pending = ref<File[]>([])
const fileInput = ref<HTMLInputElement | null>(null)

function blankForm() {
  const d = dayjs().year() === year.value ? dayjs() : dayjs(`${year.value}-12-31`)
  return { date: d.valueOf(), spentOn: d.format('YYYY-MM-DD'), amount: 0, merchant: '', account: 'SUPPLIES', payMethod: 'OWN_CARD' as const, proofType: 'CARD' as const, businessRatio: 100, counterparty: null, memo: null, spouseExcluded: false }
}
function openNew() {
  editing.value = null
  form.value = blankForm()
  pending.value = []
  drawer.value = true
}
function openEdit(r: Expense) {
  editing.value = r
  form.value = { date: dayjs(r.spentOn).valueOf(), spentOn: r.spentOn, amount: r.amount, merchant: r.merchant, account: r.account, payMethod: r.payMethod, proofType: r.proofType, businessRatio: r.businessRatio, counterparty: r.counterparty, memo: r.memo, spouseExcluded: r.spouseExcluded }
  pending.value = []
  drawer.value = true
}

// 결제수단을 바꾸면 증빙 종류를 맞춰 준다 (카드 → 카드 전표, 경조사비 → 청첩장·부고)
watch(
  () => [form.value.payMethod, form.value.account] as const,
  ([pay, acc], [oldPay, oldAcc]) => {
    if (acc === 'EVENT_GIFT' && oldAcc !== 'EVENT_GIFT') form.value.proofType = 'EVENT_NOTICE'
    else if (pay !== oldPay) form.value.proofType = pay === 'OWN_CARD' || pay === 'SPOUSE_CARD' ? 'CARD' : pay === 'CASH' ? 'CASH_RECEIPT' : form.value.proofType
  },
)

const accDef = computed(() => accountOf(form.value.account))
const hints = computed(() => liveFlags(setting.value, form.value, (editing.value?.files.length ?? 0) + pending.value.length))
const deductiblePreview = computed(() => (hints.value.includes('NOT_DEDUCTIBLE') ? 0 : Math.floor((form.value.amount * form.value.businessRatio) / 100)))

function pickFiles(e: Event) {
  const input = e.target as HTMLInputElement
  pending.value = [...pending.value, ...Array.from(input.files ?? [])]
  input.value = ''
}

async function save() {
  if (!form.value.merchant.trim()) return message.warning('거래처(가맹점)를 입력하세요.')
  if (!form.value.amount || form.value.amount <= 0) return message.warning('금액을 입력하세요.')
  saving.value = true
  try {
    const body: ExpenseSave = { ...form.value, spentOn: dayjs(form.value.date).format('YYYY-MM-DD') }
    let saved = editing.value ? await updateExpense(editing.value.id, body) : await createExpense(body)
    if (pending.value.length) saved = await uploadExpenseFiles(saved.id, pending.value)
    message.success(editing.value ? '고쳤습니다.' : '등록했습니다.')
    if (saved.flags.includes('ASSET')) message.warning('100만 원을 넘는 비품입니다. 고정자산 화면에서 감가상각 자산으로 등록하세요.', { duration: 6000 })
    drawer.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

async function saveAndNext() {
  await save()
  if (!drawer.value) {
    const keep = { ...form.value }
    openNew()
    form.value.date = keep.date
    form.value.payMethod = keep.payMethod
    form.value.proofType = keep.proofType
  }
}

async function remove() {
  if (!editing.value) return
  try {
    await deleteExpense(editing.value.id)
    message.success('삭제했습니다.')
    drawer.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}

async function removeFile(fileId: string) {
  try {
    await deleteExpenseFile(fileId)
    if (editing.value) editing.value = { ...editing.value, files: editing.value.files.filter((f) => f.id !== fileId) }
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '파일을 지우지 못했습니다.')
  }
}

async function markSpouse(excluded: boolean) {
  const ids = rows.value.filter((r) => checked.value.includes(r.id) && r.payMethod === 'SPOUSE_CARD').map((r) => r.id)
  if (!ids.length) return message.warning('배우자 카드 결제 건을 골라 주세요.')
  try {
    await setSpouseExcluded(ids, excluded)
    message.success(`${ids.length}건을 표시했습니다.`)
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  }
}

// ---------------------------------------------------------------------
// 그리드 입력 (엑셀처럼 여러 건을 한 번에 입력·수정, 엑셀 범위 붙여넣기)
// ---------------------------------------------------------------------
const gridMode = ref(route.query.mode === 'grid')
const gridRows = ref<GridInitialRow[]>([])
const gridColumns: GridColumn[] = [
  { name: 'spentOn', label: '날짜', type: 'date', required: true, width: 110 },
  { name: 'amount', label: '금액', type: 'number', required: true, width: 110 },
  { name: 'merchant', label: '거래처(가맹점)', required: true, width: 160 },
  { name: 'account', label: '계정과목', type: 'select', options: accountOptions, required: true, width: 150 },
  { name: 'payMethod', label: '결제수단', type: 'select', options: payOptions, required: true, width: 110 },
  { name: 'proofType', label: '증빙 종류', type: 'select', options: proofOptions.map((o) => ({ label: PROOF_TYPES[o.value], value: o.value })), required: true, width: 140 },
  { name: 'businessRatio', label: '사업비율(%)', type: 'number', width: 84 },
  { name: 'counterparty', label: '상대방·관계', width: 130 },
  { name: 'memo', label: '메모', width: 200 },
]
const gridRo = [
  { name: 'deductible', label: '경비 반영' },
  { name: 'flags', label: '확인 사항' },
]
const gridDefaults = computed(() => ({
  spentOn: (dayjs().year() === year.value ? dayjs() : dayjs(`${year.value}-12-31`)).format('YYYY-MM-DD'),
  payMethod: 'OWN_CARD',
  proofType: 'CARD',
  businessRatio: '100',
}))
function toGridRow(r: Expense): GridInitialRow {
  return {
    id: r.id,
    vals: { spentOn: r.spentOn, amount: String(r.amount), merchant: r.merchant, account: r.account, payMethod: r.payMethod, proofType: r.proofType, businessRatio: String(r.businessRatio), counterparty: r.counterparty ?? '', memo: r.memo ?? '' },
    ro: { deductible: won(r.deductible), flags: r.flags.filter((f) => f !== 'RATIO').map((f) => FLAGS[f].label).join(', ') || '정상' },
  }
}
/** 그리드를 열거나 연·월을 바꿀 때만 다시 채운다 (저장 후 목록을 새로 불러와도 그리드의 저장 표시는 유지) */
function refillGrid() {
  gridRows.value = shown.value
    .slice()
    .sort((a, b) => a.spentOn.localeCompare(b.spentOn) || a.createdAt.localeCompare(b.createdAt))
    .map(toGridRow)
}
function openGrid() {
  refillGrid()
  gridMode.value = true
  router.replace({ query: { ...route.query, mode: 'grid' } })
}
function closeGrid() {
  gridMode.value = false
  router.replace({ query: { ...route.query, mode: undefined } })
}
watch([year, month], () => {
  if (gridMode.value) loadedThen(refillGrid)
})
let afterLoad: (() => void) | null = null
function loadedThen(fn: () => void) {
  afterLoad = fn
}
watch(loading, (on) => {
  if (!on && afterLoad) {
    afterLoad()
    afterLoad = null
  }
})
onMounted(() => {
  if (gridMode.value) loadedThen(refillGrid)
})
// 단건 입력과 같은 규칙: 결제수단에 맞춰 증빙 종류, 경조사비는 청첩장·부고
function gridCellChange(vals: Record<string, string>, name: string) {
  if (name === 'account' && vals.account === 'EVENT_GIFT') vals.proofType = 'EVENT_NOTICE'
  if (name === 'payMethod') {
    if (vals.payMethod === 'OWN_CARD' || vals.payMethod === 'SPOUSE_CARD') vals.proofType = 'CARD'
    else if (vals.payMethod === 'CASH') vals.proofType = 'CASH_RECEIPT'
  }
}

/** 간편장부 형식(날짜·거래내용·거래처·비용·증빙) CSV */
function exportCsv() {
  const head = ['일자', '계정과목', '거래내용', '거래처', '금액', '경비반영액', '사업사용비율(%)', '결제수단', '증빙', '상대방·관계', '확인사항', '첨부']
  const body = shown.value
    .slice()
    .sort((a, b) => a.spentOn.localeCompare(b.spentOn))
    .map((r) => [r.spentOn, r.accountLabel, r.memo ?? '', r.merchant, r.amount, r.deductible, r.businessRatio, PAY_METHODS[r.payMethod], PROOF_TYPES[r.proofType], r.counterparty ?? '', r.flags.map((f) => FLAGS[f].label).join('/'), r.files.length])
  downloadCsv(`지출장부_${year.value}${month.value ? '_' + month.value + '월' : ''}.csv`, [head, ...body])
}

/** 배우자 연말정산에서 뺄 목록 */
function exportSpouse() {
  const list = rows.value.filter((r) => r.payMethod === 'SPOUSE_CARD').sort((a, b) => a.spentOn.localeCompare(b.spentOn))
  if (!list.length) return message.info('배우자 카드 결제 건이 없습니다.')
  downloadCsv(`배우자카드_공제제외목록_${year.value}.csv`, [
    ['결제일', '가맹점', '금액', '계정과목', '공제 제외 완료'],
    ...list.map((r) => [r.spentOn, r.merchant, r.amount, r.accountLabel, r.spouseExcluded ? 'O' : '']),
    ['합계', '', list.reduce((s, r) => s + r.amount, 0), '', ''],
  ])
}
</script>

<template>
  <div class="page">
    <PageHeader title="지출 관리" description="교습소 운영에 쓴 지출을 증빙과 함께 기록합니다. 5월 종합소득세 신고 때 연간 합계표로 모아 봅니다.">
      <NButton secondary @click="router.push('/accounting/guide')"><template #icon><BookOpen :size="16" /></template>지출증빙 안내</NButton>
      <NButton secondary @click="router.push('/accounting/import')"><template #icon><Upload :size="16" /></template>카드 내역 가져오기</NButton>
      <NButton secondary @click="exportCsv"><template #icon><Download :size="16" /></template>장부 내려받기</NButton>
      <NButton v-if="!gridMode" secondary :disabled="closed" @click="openGrid"><template #icon><Table2 :size="16" /></template>그리드 입력</NButton>
      <NButton type="primary" :disabled="closed" @click="openNew"><template #icon><Plus :size="16" /></template>단건 입력</NButton>
    </PageHeader>

    <NAlert v-if="closed" type="info" class="mb" :show-icon="true">{{ year }}년은 신고를 마쳐 마감한 연도입니다. 고치려면 연간 합계표 &gt; 기준·마감에서 마감을 푸세요.</NAlert>

    <section class="stats">
      <div class="card stat"><span class="muted small">지출 합계</span><b>{{ won(stats.amount) }}</b><span class="muted small">{{ rows.length }}건</span></div>
      <div class="card stat"><span class="muted small">경비 반영 예상</span><b>{{ won(stats.deductible) }}</b><span class="muted small">비율·불인정 위험 반영</span></div>
      <button class="card stat clickable" :class="{ on: filter === 'CHECK' }" @click="filter = filter === 'CHECK' ? 'ALL' : 'CHECK'">
        <span class="muted small">확인 필요</span><b :class="{ warn: stats.check }">{{ stats.check }}건</b><span class="muted small">증빙·한도·고정자산</span>
      </button>
      <button class="card stat clickable" :class="{ on: filter === 'NO_FILE' }" @click="filter = filter === 'NO_FILE' ? 'ALL' : 'NO_FILE'">
        <span class="muted small">증빙 파일 미첨부</span><b :class="{ warn: stats.noFile }">{{ stats.noFile }}건</b><span class="muted small">홈택스에 안 남는 증빙</span>
      </button>
      <button class="card stat clickable" :class="{ on: filter === 'SPOUSE' }" @click="filter = filter === 'SPOUSE' ? 'ALL' : 'SPOUSE'">
        <span class="muted small">배우자 카드</span><b>{{ stats.spouse }}건</b><span class="muted small">연말정산 공제 제외 필요</span>
      </button>
    </section>

    <section class="card rise toolbar">
      <NSelect v-model:value="year" :options="yearOptions" size="small" style="width: 100px" />
      <NSelect v-model:value="month" :options="monthOptions" size="small" style="width: 100px" />
      <NRadioGroup v-model:value="filter" size="small">
        <NRadioButton value="ALL">전체</NRadioButton>
        <NRadioButton value="CHECK">확인 필요</NRadioButton>
        <NRadioButton value="NO_FILE">파일 미첨부</NRadioButton>
        <NRadioButton value="SPOUSE">배우자 카드</NRadioButton>
      </NRadioGroup>
      <NSelect v-model:value="account" :options="accountOptions" size="small" clearable placeholder="계정과목" style="width: 170px" />
      <NInput v-model:value="keyword" size="small" placeholder="거래처·메모" clearable style="width: 150px"><template #prefix><Search :size="14" /></template></NInput>
      <div class="grow" />
      <template v-if="filter === 'SPOUSE'">
        <NButton size="small" secondary :disabled="!checked.length || closed" @click="markSpouse(true)">배우자 공제 제외 완료 표시</NButton>
        <NButton size="small" quaternary :disabled="!checked.length || closed" @click="markSpouse(false)">표시 해제</NButton>
        <NButton size="small" secondary @click="exportSpouse"><template #icon><Download :size="14" /></template>공제 제외 목록</NButton>
      </template>
    </section>

    <GridEditor
      v-if="gridMode"
      class="rise"
      :columns="gridColumns"
      :ro-columns="gridRo"
      :rows="gridRows"
      :defaults="gridDefaults"
      :loading="loading && !gridRows.length"
      :readonly="closed"
      :on-cell-change="gridCellChange"
      :save="bulkSaveExpenses"
      @saved="load"
      @close="closeGrid"
    />

    <section v-else class="card rise">
      <NDataTable
        v-model:checked-row-keys="checked"
        :columns="columns"
        :data="shown"
        :loading="loading"
        :row-key="(r: Expense) => r.id"
        size="small"
        :pagination="{ pageSize: 50 }"
        :scroll-x="1150"
      />
    </section>

    <p class="muted small foot">
      확인 사항은 국세청 증빙 기준(3만 원 초과 적격증빙, 경조사비 건당 {{ won(setting.eventGiftLimit) }}, 비품 {{ won(setting.assetThreshold) }} 초과 감가상각)에 비춘 안내입니다.
      <a class="link" @click="router.push('/accounting/guide')">지출증빙 안내 보기</a> · 이 화면은 장부 정리 도구이며 신고 전 세무사 확인을 권합니다.
    </p>

    <NDrawer v-model:show="drawer" :width="520" placement="right">
      <NDrawerContent :title="editing ? '지출 수정' : '지출 입력'" closable>
        <NForm label-placement="top" :show-feedback="false" class="form">
          <div class="row2">
            <NFormItem label="날짜"><NDatePicker v-model:value="form.date" type="date" format="yyyy.MM.dd" :clearable="false" style="width: 100%" /></NFormItem>
            <NFormItem label="금액(원)">
              <NInputNumber v-model:value="form.amount" :min="0" :step="1000" :show-button="false" style="width: 100%" :format="(v: number | null) => (v == null ? '' : v.toLocaleString())" :parse="(s: string) => Number(s.replace(/[^0-9]/g, ''))" />
            </NFormItem>
          </div>
          <NFormItem label="거래처(가맹점)"><NInput v-model:value="form.merchant" placeholder="예: 쿠팡, ○○문구, 건물주 홍길동" maxlength="100" /></NFormItem>
          <NFormItem label="계정과목"><NSelect v-model:value="form.account" :options="accountOptions" filterable /></NFormItem>
          <div v-if="accDef" class="acc-help">
            <div><span class="muted">예시</span> {{ accDef.examples }}</div>
            <div><span class="muted">챙길 증빙</span> {{ accDef.proof }}</div>
            <div v-if="accDef.tip" class="tip">{{ accDef.tip }}</div>
          </div>
          <div class="row2">
            <NFormItem label="결제수단"><NSelect v-model:value="form.payMethod" :options="payOptions" /></NFormItem>
            <NFormItem label="증빙 종류"><NSelect v-model:value="form.proofType" :options="proofOptions" /></NFormItem>
          </div>
          <NFormItem v-if="form.account === 'EVENT_GIFT' || form.account === 'ENTERTAINMENT' || form.account === 'SALARY'" :label="form.account === 'SALARY' ? '받는 사람' : '상대방·관계'">
            <NInput v-model:value="form.counterparty" :placeholder="form.account === 'SALARY' ? '예: 보조강사 김○○' : '예: 원생 김○○ 학부모 부친상'" maxlength="100" />
          </NFormItem>
          <NFormItem :label="`사업 사용 비율 ${form.businessRatio}%`">
            <NSlider v-model:value="form.businessRatio" :min="10" :max="100" :step="10" :marks="{ 10: '10%', 50: '50%', 100: '100%' }" />
          </NFormItem>
          <NFormItem label="메모 (무엇을 샀는지)"><NInput v-model:value="form.memo" type="textarea" :autosize="{ minRows: 2, maxRows: 4 }" placeholder="예: 복사 용지 10박스, 중2 문제집 15권" maxlength="500" /></NFormItem>
          <NFormItem v-if="form.payMethod === 'SPOUSE_CARD'" label="배우자 연말정산 카드 공제에서 뺐나요?">
            <NSwitch v-model:value="form.spouseExcluded"><template #checked>제외 완료</template><template #unchecked>아직</template></NSwitch>
          </NFormItem>

          <NFormItem label="증빙 파일 (영수증 사진·청첩장 캡처·PDF)">
            <div class="files">
              <div v-for="f in editing?.files ?? []" :key="f.id" class="file">
                <AuthFile :file-name="f.fileName" :content-type="f.contentType" :load="() => loadExpenseFile(f.id)" />
                <NPopconfirm @positive-click="removeFile(f.id)"><template #trigger><NButton size="tiny" quaternary :disabled="closed"><Trash2 :size="13" /></NButton></template>이 파일을 지울까요?</NPopconfirm>
              </div>
              <div v-for="(f, i) in pending" :key="i" class="pending">
                <Paperclip :size="13" />{{ f.name }}
                <NButton size="tiny" quaternary @click="pending.splice(i, 1)"><Trash2 :size="13" /></NButton>
              </div>
              <input ref="fileInput" type="file" accept="image/*,.pdf,.heic" multiple hidden @change="pickFiles" />
              <NButton size="small" dashed @click="fileInput?.click()"><template #icon><Paperclip :size="14" /></template>파일 추가</NButton>
            </div>
          </NFormItem>

          <div class="hints">
            <div class="ded">경비 반영 예상 <b>{{ won(deductiblePreview) }}</b></div>
            <NAlert v-for="f in hints.filter((x) => x !== 'RATIO')" :key="f" :type="FLAGS[f].tone === 'critical' ? 'error' : FLAGS[f].tone === 'info' ? 'info' : 'warning'" :title="FLAGS[f].label" class="hint">{{ FLAGS[f].help }}</NAlert>
            <NAlert v-if="!hints.filter((x) => x !== 'RATIO').length" type="success" title="증빙 기준에 맞습니다" class="hint">증빙은 5년간 보관하세요.</NAlert>
          </div>
        </NForm>
        <template #footer>
          <div class="footer">
            <NPopconfirm v-if="editing" @positive-click="remove"><template #trigger><NButton quaternary type="error" :disabled="closed">삭제</NButton></template>이 지출을 삭제할까요? 첨부 파일도 함께 지워집니다.</NPopconfirm>
            <div class="grow" />
            <NButton v-if="!editing" :loading="saving" :disabled="closed" @click="saveAndNext">저장 후 계속 입력</NButton>
            <NButton type="primary" :loading="saving" :disabled="closed" @click="save">저장</NButton>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.mb {
  margin-bottom: 12px;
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
  text-align: left;
  font: inherit;
  color: inherit;
}
.stat b {
  font-size: 18px;
}
.stat b.warn {
  color: var(--warning, #d97706);
}
.clickable {
  cursor: pointer;
  border: 1px solid var(--border);
}
.clickable.on {
  outline: 2px solid var(--primary, #2563eb);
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
:deep(.flags) {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
:deep(.cell2) {
  display: grid;
  gap: 2px;
}
:deep(.clip) {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: 6px;
  color: var(--text-2, #64748b);
  font-size: 12px;
}
:deep(.dim) {
  color: var(--text-2, #64748b);
}
.form {
  display: grid;
  gap: 14px;
}
.row2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.acc-help {
  display: grid;
  gap: 4px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--surface-2, #f8fafc);
  font-size: 12.5px;
}
.acc-help .tip {
  color: var(--warning, #b45309);
}
.files {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  width: 100%;
}
.file {
  display: flex;
  align-items: flex-start;
  gap: 2px;
}
.pending {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12.5px;
  padding: 4px 8px;
  border: 1px dashed var(--border);
  border-radius: 8px;
}
.hints {
  display: grid;
  gap: 8px;
}
.ded b {
  font-size: 16px;
  margin-left: 6px;
}
.footer {
  display: flex;
  gap: 8px;
  width: 100%;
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
</style>
