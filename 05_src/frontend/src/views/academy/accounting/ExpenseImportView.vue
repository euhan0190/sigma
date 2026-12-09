<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NCheckbox, NDataTable, NInput, NRadioButton, NRadioGroup, NSelect, NSteps, NStep, useMessage, type DataTableColumns } from 'naive-ui'
import { FileUp, Upload } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { PERSONAL_HINT, accountOptions, importExpenses, listMerchantRules, merchantKey, suggestAccount, type ImportRow, type PayMethod } from '@/api/accounting'
import { dayjs, won } from '@/utils/format'

/**
 * 회계 관리 > 카드 내역 가져오기.
 * 카드사 홈페이지에서 내려받은 이용 내역(엑셀 표 복사 또는 CSV)을 올리면 가맹점별로 계정과목을 추천하고,
 * 마트·식당·카페처럼 생활비로 보이는 건은 기본으로 뺀다. 고친 분류는 다음 가져오기부터 그대로 쓴다.
 */
const router = useRouter()
const message = useMessage()

interface Row {
  key: string
  include: boolean
  spentOn: string
  merchant: string
  amount: number
  account: string
  memo: string
  personal: boolean
}

const step = ref(1)
const payMethod = ref<PayMethod>('OWN_CARD')
const text = ref('')
const table = ref<string[][]>([])
const colDate = ref<number | null>(null)
const colMerchant = ref<number | null>(null)
const colAmount = ref<number | null>(null)
const headerRow = ref(true)
const rows = ref<Row[]>([])
const rules = ref(new Map<string, string>())
const learn = ref(true)
const importing = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)

onMounted(async () => {
  try {
    rules.value = new Map((await listMerchantRules()).map((r) => [r.merchantKey, r.account]))
  } catch {
    /* 규칙 없이도 키워드로 추천한다 */
  }
})

async function pickFile(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (/\.xlsx?$/i.test(file.name)) {
    message.warning('엑셀 파일은 엑셀에서 표를 복사해 아래 칸에 붙여 넣거나, "CSV로 저장"한 파일을 올려 주세요.')
    return
  }
  const buf = await file.arrayBuffer()
  // 카드사 CSV는 EUC-KR인 경우가 많다
  let s = new TextDecoder('utf-8').decode(buf)
  if (s.includes('�')) s = new TextDecoder('euc-kr').decode(buf)
  text.value = s
  parse()
}

/** 탭(엑셀 복사) 또는 쉼표(CSV) 구분. 따옴표 안의 쉼표는 그대로 */
function splitLine(line: string, sep: string): string[] {
  if (sep === '\t') return line.split('\t').map((c) => c.trim())
  const out: string[] = []
  let cur = ''
  let q = false
  for (let i = 0; i < line.length; i++) {
    const ch = line[i]
    if (ch === '"') {
      if (q && line[i + 1] === '"') {
        cur += '"'
        i++
      } else q = !q
    } else if (ch === sep && !q) {
      out.push(cur.trim())
      cur = ''
    } else cur += ch
  }
  out.push(cur.trim())
  return out
}

function parse() {
  const lines = text.value.replace(/\r/g, '').split('\n').filter((l) => l.trim())
  if (!lines.length) return message.warning('카드 이용 내역을 붙여 넣거나 CSV 파일을 올려 주세요.')
  const sep = lines[0].includes('\t') ? '\t' : ','
  table.value = lines.map((l) => splitLine(l, sep))
  // 머리글로 열 자동 찾기
  const headIdx = table.value.findIndex((r) => r.some((c) => /이용일|거래일|승인일|일자|날짜/.test(c)))
  const head = headIdx >= 0 ? table.value[headIdx] : null
  if (headIdx > 0) table.value = table.value.slice(headIdx)
  headerRow.value = !!head
  const find = (re: RegExp) => {
    const i = head ? head.findIndex((c) => re.test(c)) : -1
    return i >= 0 ? i : null
  }
  colDate.value = find(/이용일|거래일|승인일|일자|날짜/)
  colMerchant.value = find(/가맹점|이용처|상호|사용처|내용/)
  colAmount.value = find(/이용금액|승인금액|결제금액|금액/)
  if (!head) {
    // 머리글이 없으면 값 모양으로 추측
    const first = table.value[0]
    colDate.value = first.findIndex((c) => toDate(c) !== null)
    colAmount.value = first.findIndex((c, i) => i !== colDate.value && /^-?[\d,]+원?$/.test(c))
    colMerchant.value = first.findIndex((c, i) => i !== colDate.value && i !== colAmount.value && /[가-힣a-zA-Z]/.test(c))
    for (const k of [colDate, colAmount, colMerchant]) if (k.value === -1) k.value = null
  }
  step.value = 2
}

const columnOptions = computed(() => {
  const head = table.value[0] ?? []
  return head.map((c, i) => ({ label: `${i + 1}열: ${headerRow.value ? c : (c || '').slice(0, 14)}`, value: i }))
})

function toDate(v: string): string | null {
  const s = v.trim()
  let m = s.match(/^(\d{4})[.\-/년\s]*(\d{1,2})[.\-/월\s]*(\d{1,2})/)
  if (m) return dayjs(`${m[1]}-${m[2].padStart(2, '0')}-${m[3].padStart(2, '0')}`).isValid() ? `${m[1]}-${m[2].padStart(2, '0')}-${m[3].padStart(2, '0')}` : null
  m = s.match(/^(\d{4})(\d{2})(\d{2})$/)
  if (m) return `${m[1]}-${m[2]}-${m[3]}`
  m = s.match(/^(\d{2})[.\-/](\d{1,2})[.\-/](\d{1,2})/)
  if (m) return `20${m[1]}-${m[2].padStart(2, '0')}-${m[3].padStart(2, '0')}`
  return null
}

function build() {
  if (colDate.value == null || colMerchant.value == null || colAmount.value == null) return message.warning('날짜·가맹점·금액 열을 모두 골라 주세요.')
  const seen = new Map<string, number>()
  const out: Row[] = []
  for (const r of table.value.slice(headerRow.value ? 1 : 0)) {
    const spentOn = toDate(r[colDate.value] ?? '')
    const merchant = (r[colMerchant.value] ?? '').trim()
    const amount = Number((r[colAmount.value] ?? '').replace(/[^\d-]/g, ''))
    if (!spentOn || !merchant || !Number.isFinite(amount) || amount === 0) continue
    const base = `${spentOn}|${amount}|${merchantKey(merchant)}`
    const n = (seen.get(base) ?? 0) + 1
    seen.set(base, n)
    const personal = PERSONAL_HINT.test(merchant)
    out.push({ key: `${payMethod.value}|${base}|${n}`, include: amount > 0 && !personal, spentOn, merchant, amount, account: suggestAccount(merchant, rules.value), memo: '', personal })
  }
  if (!out.length) return message.warning('읽을 수 있는 내역이 없습니다. 열 선택을 확인하세요.')
  rows.value = out
  step.value = 3
}

const included = computed(() => rows.value.filter((r) => r.include))
const columns = computed<DataTableColumns<Row>>(() => [
  { title: '', key: 'include', width: 44, render: (r) => h(NCheckbox, { checked: r.include, disabled: r.amount < 0, 'onUpdate:checked': (v: boolean) => (r.include = v) }) },
  { title: '날짜', key: 'spentOn', width: 100 },
  { title: '가맹점', key: 'merchant', minWidth: 160, render: (r) => h('span', null, [r.merchant, r.personal ? h('span', { class: 'muted small' }, ' · 생활비로 보여 제외') : null, r.amount < 0 ? h('span', { class: 'muted small' }, ' · 취소 건') : null]) },
  { title: '금액', key: 'amount', width: 110, align: 'right', render: (r) => h('span', { class: 'num' }, won(r.amount)) },
  { title: '계정과목', key: 'account', width: 190, render: (r) => h(NSelect, { size: 'small', value: r.account, options: accountOptions, filterable: true, disabled: !r.include, 'onUpdate:value': (v: string) => (r.account = v) }) },
  { title: '메모 (산 물건)', key: 'memo', minWidth: 170, render: (r) => h(NInput, { size: 'small', value: r.memo, disabled: !r.include, placeholder: '예: 복사 용지', 'onUpdate:value': (v: string) => (r.memo = v) }) },
])

async function doImport() {
  if (!included.value.length) return message.warning('가져올 내역을 골라 주세요.')
  importing.value = true
  try {
    const body: ImportRow[] = included.value.map((r) => ({ spentOn: r.spentOn, amount: r.amount, merchant: r.merchant, account: r.account, payMethod: payMethod.value, proofType: 'CARD', memo: r.memo || null, importKey: r.key }))
    let created = 0
    let skipped = 0
    for (let i = 0; i < body.length; i += 500) {
      const res = await importExpenses(body.slice(i, i + 500), learn.value)
      created += res.created
      skipped += res.skipped
    }
    message.success(`${created}건을 등록했습니다.${skipped ? ` 이미 가져온 ${skipped}건은 건너뛰었습니다.` : ''}`)
    router.push('/accounting/expenses')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '가져오지 못했습니다.')
  } finally {
    importing.value = false
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="카드 내역 가져오기" description="카드사 이용 내역을 한 번에 올려 교습소 지출만 골라 장부에 넣습니다. 같은 내역을 다시 올려도 중복으로 들어가지 않습니다." />

    <NSteps :current="step" size="small" class="steps">
      <NStep title="내역 붙여 넣기" />
      <NStep title="열 확인" />
      <NStep title="교습소 지출 고르기" />
    </NSteps>

    <section v-if="step === 1" class="card rise pad">
      <div class="line">
        <span class="label">어느 카드인가요?</span>
        <NRadioGroup v-model:value="payMethod">
          <NRadioButton value="OWN_CARD">본인 카드</NRadioButton>
          <NRadioButton value="SPOUSE_CARD">배우자 카드</NRadioButton>
        </NRadioGroup>
      </div>
      <NAlert v-if="payMethod === 'SPOUSE_CARD'" type="warning" class="mb">
        배우자 카드는 홈택스 사업용 카드로 등록되지 않아 자동 집계가 안 됩니다. 가져온 건은 배우자 연말정산 신용카드 공제에서 빼야 이중공제가 되지 않습니다(지출 관리 &gt; 배우자 카드에서 목록을 내려받을 수 있습니다). 접대비·경조사비는 본인 카드로 결제해야 인정받기 쉽습니다.
      </NAlert>
      <NAlert v-else type="info" class="mb">본인 카드를 홈택스에 "사업용 신용카드"로 등록해 두면 국세청에도 사용 내역이 자동으로 모입니다. 여기에는 장부 정리를 위해 교습소 지출만 골라 넣습니다.</NAlert>
      <p class="muted small">카드사 홈페이지 &gt; 이용내역 조회 &gt; 엑셀 내려받기 후, 엑셀에서 표 전체(머리글 포함)를 복사해 붙여 넣으세요. CSV 파일도 올릴 수 있습니다.</p>
      <NInput v-model:value="text" type="textarea" :autosize="{ minRows: 10, maxRows: 18 }" placeholder="이용일	가맹점명	이용금액&#10;2026.03.02	쿠팡	45,800&#10;2026.03.05	○○문구	12,000" />
      <div class="actions">
        <input ref="fileInput" type="file" accept=".csv,.txt,.xls,.xlsx" hidden @change="pickFile" />
        <NButton secondary @click="fileInput?.click()"><template #icon><FileUp :size="16" /></template>CSV 파일 올리기</NButton>
        <div class="grow" />
        <NButton type="primary" :disabled="!text.trim()" @click="parse">다음</NButton>
      </div>
    </section>

    <section v-else-if="step === 2" class="card rise pad">
      <p>읽은 줄 {{ table.length }}개. 날짜·가맹점·금액이 들어 있는 열을 확인하세요.</p>
      <div class="cols">
        <label>날짜 열<NSelect v-model:value="colDate" :options="columnOptions" /></label>
        <label>가맹점 열<NSelect v-model:value="colMerchant" :options="columnOptions" /></label>
        <label>금액 열<NSelect v-model:value="colAmount" :options="columnOptions" /></label>
        <NCheckbox v-model:checked="headerRow">첫 줄은 머리글</NCheckbox>
      </div>
      <table class="preview">
        <tbody>
          <tr v-for="(r, i) in table.slice(0, 6)" :key="i">
            <td v-for="(c, j) in r" :key="j" :class="{ hl: j === colDate || j === colMerchant || j === colAmount }">{{ c }}</td>
          </tr>
        </tbody>
      </table>
      <div class="actions">
        <NButton @click="step = 1">이전</NButton>
        <div class="grow" />
        <NButton type="primary" @click="build">다음</NButton>
      </div>
    </section>

    <template v-else>
      <section class="card rise toolbar">
        <span>전체 {{ rows.length }}건 중 <b>{{ included.length }}건</b> 선택 · {{ won(included.reduce((s, r) => s + r.amount, 0)) }}</span>
        <NButton size="small" quaternary @click="rows.forEach((r) => (r.include = r.amount > 0))">모두 선택</NButton>
        <NButton size="small" quaternary @click="rows.forEach((r) => (r.include = false))">모두 해제</NButton>
        <div class="grow" />
        <NCheckbox v-model:checked="learn">고친 분류를 다음에도 쓰기</NCheckbox>
      </section>
      <NAlert type="warning" class="mb">교습소 운영에 쓴 것만 고르세요. 생활용품·가족 식비 같은 가사 경비를 섞으면 나중에 부인되고 가산세가 붙습니다. 쿠팡 등 온라인 구매는 주문 내역(산 물건)을 메모에 적어 두면 사업 관련성을 설명하기 쉽습니다.</NAlert>
      <section class="card rise">
        <NDataTable :columns="columns" :data="rows" :row-key="(r: Row) => r.key" size="small" :pagination="{ pageSize: 100 }" :scroll-x="900" />
      </section>
      <div class="actions">
        <NButton @click="step = 2">이전</NButton>
        <div class="grow" />
        <NButton type="primary" :loading="importing" @click="doImport"><template #icon><Upload :size="16" /></template>{{ included.length }}건 장부에 넣기</NButton>
      </div>
    </template>
  </div>
</template>

<style scoped>
.steps {
  margin-bottom: 16px;
  max-width: 640px;
}
.pad {
  padding: 18px 20px;
  display: grid;
  gap: 12px;
}
.line {
  display: flex;
  align-items: center;
  gap: 12px;
}
.label {
  font-weight: 600;
}
.mb {
  margin-bottom: 12px;
}
.actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}
.grow {
  flex: 1;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 12px 16px;
  margin-bottom: 12px;
}
.cols {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 220px)) auto;
  gap: 12px;
  align-items: end;
}
.cols label {
  display: grid;
  gap: 4px;
  font-size: 13px;
}
.preview {
  border-collapse: collapse;
  font-size: 12.5px;
  overflow-x: auto;
  display: block;
}
.preview td {
  border: 1px solid var(--border);
  padding: 4px 8px;
  white-space: nowrap;
}
.preview td.hl {
  background: color-mix(in srgb, var(--primary, #2563eb) 12%, transparent);
}
</style>
