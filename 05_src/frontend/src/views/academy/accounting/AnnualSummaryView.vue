<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NAlert, NButton, NFormItem, NInputNumber, NPopconfirm, NProgress, NSelect, NTabPane, NTabs, useMessage } from 'naive-ui'
import { Download, Lock, LockOpen } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  DEFAULT_SETTING,
  FLAGS,
  PAY_METHODS,
  PROOF_TYPES,
  downloadCsv,
  getAccountingSetting,
  getAccountingSummary,
  listExpenses,
  listFixedAssets,
  saveAccountingSetting,
  setYearClosed,
  type AccountingSetting,
  type AccountingSummary,
} from '@/api/accounting'
import { dayjs, won } from '@/utils/format'

/**
 * 회계 관리 > 연간 합계표.
 * 계정과목별 합계를 간편장부·필요경비 명세에 옮겨 적기 좋게 보여 주고, 신고 전에 확인할 항목을 모은다. 세액은 계산하지 않는다.
 */
const route = useRoute()
const router = useRouter()
const message = useMessage()

const tab = ref(String(route.query.tab ?? 'summary'))
watch(tab, (t) => router.replace({ query: { ...route.query, tab: t } }))
// 5월 신고 대상은 지난해
const year = ref(Number(route.query.year) || (dayjs().month() < 6 ? dayjs().year() - 1 : dayjs().year()))
const months = ref(12)
const data = ref<AccountingSummary | null>(null)
const setting = ref<AccountingSetting>({ ...DEFAULT_SETTING })
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    const [s, st] = await Promise.all([getAccountingSummary(year.value, months.value), getAccountingSetting()])
    data.value = s
    setting.value = st
  } catch (e) {
    message.error(e instanceof Error ? e.message : '합계표를 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)
watch([year, months], load)

const yearOptions = computed(() => (data.value?.years ?? [year.value]).map((y) => ({ label: `${y}년 귀속`, value: y })))
const monthsOptions = Array.from({ length: 12 }, (_, i) => ({ label: i === 11 ? '12개월(1년 내내)' : `${i + 1}개월`, value: i + 1 }))
const usedAccounts = computed(() => (data.value?.accounts ?? []).filter((a) => a.count > 0))
const profit = computed(() => (data.value ? data.value.income - data.value.totalDeductible : 0))
const entRate = computed(() => (data.value && data.value.entertainment.limit ? Math.min(100, Math.round((data.value.entertainment.used / data.value.entertainment.limit) * 100)) : 0))

const CHECKS = computed(() => {
  const f = new Map((data.value?.flags ?? []).map((x) => [x.flag, x]))
  return (['NOT_DEDUCTIBLE', 'PENALTY', 'EVENT_NO_NOTICE', 'ENT_SPOUSE', 'ASSET', 'SPOUSE', 'NO_FILE'] as const)
    .map((k) => ({ key: k, ...FLAGS[k], count: f.get(k)?.count ?? 0, amount: f.get(k)?.amount ?? 0 }))
})

function goExpenses(flag: string) {
  const filter = flag === 'NO_FILE' ? 'NO_FILE' : flag === 'SPOUSE' ? 'SPOUSE' : 'CHECK'
  router.push({ path: '/accounting/expenses', query: { year: String(year.value), filter } })
}

async function exportSummary() {
  if (!data.value) return
  const d = data.value
  const rows: (string | number)[][] = [
    [`${d.year}년 귀속 수입·필요경비 합계표 (장부 정리용 — 신고 전 세무사 확인 권장)`],
    [],
    ['구분', '건수', '지출액', '경비 반영액'],
    ['수입금액(교육비 수납)', '', d.income, ''],
    ...usedAccounts.value.map((a) => [a.label, a.count, a.amount, a.deductible]),
    ['감가상각비', '', '', d.depreciation],
    ['유형자산 처분손실', '', '', d.disposalLoss],
    ['필요경비 합계', '', d.expenseAmount, d.totalDeductible],
    ['수입 - 필요경비', '', '', profit.value],
    [],
    ['접대비(경조사비 포함) 사용액', '', '', d.entertainment.used],
    [`접대비 한도(${d.entertainment.months}개월 기준)`, '', '', d.entertainment.limit],
    [],
    ['월', '수입', '경비(감가상각 포함)'],
    ...d.months.map((m) => [`${m.month}월`, m.income, m.expense]),
  ]
  downloadCsv(`연간합계표_${d.year}.csv`, rows)
}

/** 간편장부 상세: 수입은 월 합계, 비용은 건별 */
async function exportLedger() {
  try {
    const [list, assets] = await Promise.all([listExpenses(`${year.value}-01-01`, `${year.value}-12-31`), listFixedAssets(year.value)])
    const rows: (string | number | null)[][] = [['일자', '계정과목', '거래내용', '거래처', '수입금액', '비용금액', '증빙', '결제수단', '비고']]
    for (const m of data.value?.months ?? []) if (m.income) rows.push([`${year.value}-${String(m.month).padStart(2, '0')}-말일`, '교육비 수입', `${m.month}월 수강료 수납 합계`, '원생', m.income, null, '', '', ''])
    for (const e of list.slice().sort((a, b) => a.spentOn.localeCompare(b.spentOn)))
      rows.push([e.spentOn, e.accountLabel, e.memo ?? '', e.merchant, null, e.deductible, PROOF_TYPES[e.proofType], PAY_METHODS[e.payMethod], [e.counterparty, e.businessRatio < 100 ? `사업비율 ${e.businessRatio}%(총 ${e.amount})` : '', e.deductible === 0 ? '불인정 위험으로 0 처리' : ''].filter(Boolean).join(' / ')])
    for (const a of assets) {
      const v = a.thisYear.depreciation + a.thisYear.disposalLoss
      if (v) rows.push([`${year.value}-12-31`, '감가상각비', `${a.name} (${a.usefulYears}년 정액법${a.thisYear.disposalLoss ? ', 처분손실 포함' : ''})`, '', null, v, PROOF_TYPES[a.proofType], '', `취득 ${a.acquiredOn} ${a.cost}원`])
    }
    downloadCsv(`간편장부_${year.value}.csv`, rows)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '내려받지 못했습니다.')
  }
}

// ---------------------------------------------------------------------
// 기준·마감
// ---------------------------------------------------------------------
const savingSetting = ref(false)
async function saveSetting() {
  savingSetting.value = true
  try {
    const { closedYears: _omit, ...body } = setting.value
    setting.value = await saveAccountingSetting(body)
    message.success('기준값을 저장했습니다.')
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    savingSetting.value = false
  }
}
async function toggleClose(closed: boolean) {
  try {
    setting.value = await setYearClosed(year.value, closed)
    message.success(closed ? `${year.value}년을 마감했습니다.` : `${year.value}년 마감을 풀었습니다.`)
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  }
}
const fmt = (v: number | null) => (v == null ? '' : v.toLocaleString())
const parse = (s: string) => Number(s.replace(/[^0-9]/g, ''))
</script>

<template>
  <div class="page">
    <PageHeader title="연간 합계표" description="5월 종합소득세 신고 때 간편장부·필요경비 명세에 옮겨 적을 계정과목별 합계입니다.">
      <NSelect v-model:value="year" :options="yearOptions" style="width: 130px" />
      <NButton secondary @click="exportLedger"><template #icon><Download :size="16" /></template>간편장부(건별)</NButton>
      <NButton type="primary" @click="exportSummary"><template #icon><Download :size="16" /></template>합계표 내려받기</NButton>
    </PageHeader>

    <NTabs v-model:value="tab" type="line" class="tabs">
      <NTabPane name="summary" tab="합계표">
        <NAlert v-if="data?.closed" type="info" class="mb">{{ year }}년은 마감한 연도입니다. 지출·고정자산을 고칠 수 없습니다.</NAlert>
        <template v-if="data">
          <section class="stats">
            <div class="card stat"><span class="muted small">수입금액 (교육비 수납)</span><b>{{ won(data.income) }}</b><span class="muted small">결제일 기준, 환불 차감</span></div>
            <div class="card stat"><span class="muted small">필요경비 합계</span><b>{{ won(data.totalDeductible) }}</b><span class="muted small">지출 {{ won(data.expenseDeductible) }} + 감가상각 {{ won(data.depreciation + data.disposalLoss) }}</span></div>
            <div class="card stat"><span class="muted small">수입 − 필요경비</span><b>{{ won(profit) }}</b><span class="muted small">세액이 아닌 장부상 차액</span></div>
            <div class="card stat">
              <span class="muted small">접대비(경조사비 포함) / 한도</span>
              <b>{{ won(data.entertainment.used) }}</b>
              <NProgress type="line" :percentage="entRate" :show-indicator="false" :status="entRate >= 100 ? 'error' : entRate >= 80 ? 'warning' : 'success'" />
              <span class="muted small">한도 {{ won(data.entertainment.limit) }}</span>
            </div>
          </section>

          <div class="grid2">
            <section class="card rise pad">
              <h3>계정과목별 합계</h3>
              <table class="tbl">
                <thead><tr><th>계정과목</th><th>건수</th><th>지출액</th><th>경비 반영액</th></tr></thead>
                <tbody>
                  <tr v-for="a in usedAccounts" :key="a.account">
                    <td><a class="link" @click="router.push({ path: '/accounting/expenses', query: { year: String(year), account: a.account } })">{{ a.label }}</a></td>
                    <td>{{ a.count }}</td>
                    <td>{{ won(a.amount) }}</td>
                    <td><b>{{ won(a.deductible) }}</b></td>
                  </tr>
                  <tr><td><a class="link" @click="router.push('/accounting/assets')">감가상각비</a></td><td></td><td></td><td><b>{{ won(data.depreciation) }}</b></td></tr>
                  <tr v-if="data.disposalLoss"><td>유형자산 처분손실</td><td></td><td></td><td><b>{{ won(data.disposalLoss) }}</b></td></tr>
                  <tr v-if="!usedAccounts.length"><td colspan="4" class="muted center">{{ year }}년에 입력한 지출이 없습니다.</td></tr>
                </tbody>
                <tfoot><tr><td>합계</td><td></td><td>{{ won(data.expenseAmount) }}</td><td>{{ won(data.totalDeductible) }}</td></tr></tfoot>
              </table>
            </section>

            <section class="card rise pad">
              <h3>신고 전 확인할 항목</h3>
              <ul class="checks">
                <li v-for="c in CHECKS" :key="c.key">
                  <StatusBadge :tone="c.count ? c.tone : 'good'" :label="c.label" />
                  <span class="grow">{{ c.count ? `${c.count}건 · ${won(c.amount)}` : '없음' }}</span>
                  <NButton v-if="c.count" size="tiny" quaternary @click="goExpenses(c.key)">보기</NButton>
                  <div v-if="c.count" class="muted small help">{{ c.help }}</div>
                </li>
              </ul>
              <div class="ent">
                <span class="muted small">접대비 한도 계산의 영업 개월 수 (개업 첫해·폐업한 해)</span>
                <NSelect v-model:value="months" :options="monthsOptions" size="small" style="width: 170px" />
              </div>
            </section>
          </div>

          <section class="card rise pad">
            <h3>월별 수입·경비</h3>
            <table class="tbl months">
              <thead><tr><th>월</th><th v-for="m in data.months" :key="m.month">{{ m.month }}월</th></tr></thead>
              <tbody>
                <tr><td>수입</td><td v-for="m in data.months" :key="m.month">{{ m.income ? won(m.income) : '-' }}</td></tr>
                <tr><td>경비</td><td v-for="m in data.months" :key="m.month">{{ m.expense ? won(m.expense) : '-' }}</td></tr>
                <tr><td>차액</td><td v-for="m in data.months" :key="m.month" :class="{ neg: m.income - m.expense < 0 }">{{ won(m.income - m.expense) }}</td></tr>
              </tbody>
            </table>
            <p class="muted small">감가상각비는 12개월로 나눠 보입니다. 교습소 밖의 수입(공부방 시절 수입 등)이 있으면 신고 때 함께 합산해야 합니다.</p>
          </section>
        </template>
        <p class="muted small">이 합계표는 장부 정리 도구이며 세무 신고 대리가 아닙니다. 세액 계산과 최종 신고 내용은 세무사 또는 국세청(126)에 확인하세요.</p>
      </NTabPane>

      <NTabPane name="settings" tab="기준·마감">
        <div class="grid2">
          <section class="card rise pad">
            <h3>세법 기준값</h3>
            <p class="muted small">세법이 바뀌면 여기서 고칩니다. 지출 관리의 확인 사항과 합계표에 바로 반영됩니다.</p>
            <NFormItem label="적격증빙이 필요한 금액 (이 금액 초과)"><NInputNumber v-model:value="setting.proofThreshold" :format="fmt" :parse="parse" :show-button="false" style="width: 200px"><template #suffix>원</template></NInputNumber></NFormItem>
            <NFormItem label="경조사비 청첩장·부고 인정 한도 (건당)"><NInputNumber v-model:value="setting.eventGiftLimit" :format="fmt" :parse="parse" :show-button="false" style="width: 200px"><template #suffix>원</template></NInputNumber></NFormItem>
            <NFormItem label="감가상각 대상 비품 (이 금액 초과)"><NInputNumber v-model:value="setting.assetThreshold" :format="fmt" :parse="parse" :show-button="false" style="width: 200px"><template #suffix>원</template></NInputNumber></NFormItem>
            <NFormItem label="접대비 기본 한도 (연, 중소기업)"><NInputNumber v-model:value="setting.entertainmentBase" :format="fmt" :parse="parse" :show-button="false" style="width: 200px"><template #suffix>원</template></NInputNumber></NFormItem>
            <NFormItem label="접대비 수입금액 비례 한도 (1/10000, 30 = 0.3%)"><NInputNumber v-model:value="setting.entertainmentRateBp" :min="0" :max="10000" style="width: 200px" /></NFormItem>
            <NAlert type="info" class="mb">정부 2026년 세법개정안에는 경조사비 청첩장·부고 인정 한도를 20만 원에서 30만 원으로 올리는 내용이 있습니다. 시행이 확정되면 그 연도부터 바꾸세요.</NAlert>
            <NButton type="primary" :loading="savingSetting" @click="saveSetting">저장</NButton>
          </section>
          <section class="card rise pad">
            <h3>연도 마감</h3>
            <p class="muted small">신고를 마친 연도는 마감해 지출·고정자산을 고치지 못하게 합니다. 고쳐야 하면 마감을 풀고, 수정신고가 필요한지 세무사와 상의하세요.</p>
            <div class="close-line">
              <b>{{ year }}년</b>
              <StatusBadge :tone="setting.closedYears.includes(year) ? 'neutral' : 'info'" :label="setting.closedYears.includes(year) ? '마감됨' : '입력 중'" />
              <NPopconfirm v-if="!setting.closedYears.includes(year)" @positive-click="toggleClose(true)">
                <template #trigger><NButton secondary><template #icon><Lock :size="15" /></template>마감</NButton></template>
                {{ year }}년 지출을 더 고치지 못하게 잠글까요?
              </NPopconfirm>
              <NPopconfirm v-else @positive-click="toggleClose(false)">
                <template #trigger><NButton quaternary><template #icon><LockOpen :size="15" /></template>마감 풀기</NButton></template>
                마감을 풀면 신고한 내용과 장부가 달라질 수 있습니다. 풀까요?
              </NPopconfirm>
            </div>
            <p v-if="setting.closedYears.length" class="muted small">마감한 연도: {{ setting.closedYears.join(', ') }}</p>
          </section>
        </div>
      </NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.tabs :deep(.n-tabs-nav) {
  margin-bottom: 14px;
}
.mb {
  margin-bottom: 12px;
}
.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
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
.grid2 {
  display: grid;
  grid-template-columns: minmax(0, 1.2fr) minmax(0, 1fr);
  gap: 12px;
  margin-bottom: 12px;
}
.pad {
  padding: 16px 20px;
}
.pad h3 {
  margin: 0 0 10px;
  font-size: 15px;
}
.tbl {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.tbl th,
.tbl td {
  padding: 6px 8px;
  border-bottom: 1px solid var(--border);
  text-align: right;
  white-space: nowrap;
}
.tbl th:first-child,
.tbl td:first-child {
  text-align: left;
}
.tbl tfoot td {
  font-weight: 800;
  border-top: 2px solid var(--border);
}
.tbl .center {
  text-align: center;
}
.months {
  display: block;
  overflow-x: auto;
}
.neg {
  color: var(--danger, #dc2626);
}
.checks {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 8px;
}
.checks li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.checks .help {
  flex-basis: 100%;
  padding-left: 4px;
}
.grow {
  flex: 1;
}
.ent {
  margin-top: 14px;
  display: grid;
  gap: 6px;
}
.close-line {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 10px 0;
}
@media (max-width: 1000px) {
  .grid2,
  .stats {
    grid-template-columns: 1fr 1fr;
  }
}
@media (max-width: 700px) {
  .grid2,
  .stats {
    grid-template-columns: 1fr;
  }
}
</style>
