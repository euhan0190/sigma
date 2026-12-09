<script setup lang="ts">
import { computed, h, onMounted, reactive, ref } from 'vue'
import { NAlert, NButton, NDataTable, NDrawer, NDrawerContent, NForm, NFormItem, NInput, NInputNumber, NModal, NRadioButton, NRadioGroup, NSwitch, useMessage, type DataTableColumns } from 'naive-ui'
import { Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { chargePoints } from '@/api/integrations'
import { getPointPrices, getTenantLedger, listTenantPoints, savePointPrices, saveTenantPolicy, type LedgerRow, type PointPrices, type TenantPoints, type TenantPrices } from '@/api/messagePoints'
import { dayjs, num } from '@/utils/format'

/**
 * 운영 콘솔 > 메시지 포인트: 학원별 메시지 포인트 충전·차감·내역, 1건당 차감 포인트(기본·학원별),
 * 학원마다 운영사 공용 알림톡 채널을 쓸 수 있는지.
 */
const message = useMessage()

// ---------------------------------------------------------------- 기본 단가
const prices = reactive<PointPrices>({ alimtalk: 1, sms: 1, lms: 1 })
const pricesUpdatedAt = ref<string | null>(null)
const savingPrices = ref(false)
async function loadPrices() {
  const r = await getPointPrices()
  Object.assign(prices, r.prices)
  pricesUpdatedAt.value = r.updatedAt
}
async function submitPrices() {
  if ([prices.alimtalk, prices.sms, prices.lms].some((v) => v === null || v < 0)) return message.warning('1건당 포인트를 0 이상으로 입력하세요.')
  savingPrices.value = true
  try {
    const r = await savePointPrices({ ...prices })
    pricesUpdatedAt.value = r.updatedAt
    message.success('기본 단가를 저장했습니다. 학원별 단가가 없는 학원의 다음 발송부터 적용됩니다.')
    void load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    savingPrices.value = false
  }
}

// ---------------------------------------------------------------- 학원 목록
const rows = ref<TenantPoints[]>([])
const loading = ref(false)
const q = ref('')
const filter = ref<'ALL' | 'LOW' | 'BLOCKED' | 'CUSTOM'>('ALL')
const LOW = 100
const isCustom = (p: TenantPrices) => p.alimtalk !== null || p.sms !== null || p.lms !== null
const filtered = computed(() =>
  rows.value
    .filter((r) => !q.value || r.tenantName.includes(q.value.trim()))
    .filter((r) => (filter.value === 'LOW' ? r.balance < LOW : filter.value === 'BLOCKED' ? !r.useSharedChannel : filter.value === 'CUSTOM' ? isCustom(r.prices) : true)),
)
const totals = computed(() => ({
  balance: rows.value.reduce((s, r) => s + r.balance, 0),
  used: rows.value.reduce((s, r) => s + r.usedThisMonth, 0),
  charged: rows.value.reduce((s, r) => s + r.chargedThisMonth, 0),
  low: rows.value.filter((r) => r.balance < LOW).length,
}))
async function load() {
  loading.value = true
  try {
    rows.value = await listTenantPoints()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학원 목록을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(() => {
  void load()
  void loadPrices()
})

/** 공용 알림톡 허용을 표에서 바로 바꾼다 (학원별 단가는 그대로) */
const toggling = ref<string | null>(null)
async function toggleShared(r: TenantPoints, value: boolean) {
  toggling.value = r.tenantId
  try {
    await saveTenantPolicy(r.tenantId, { useSharedChannel: value, prices: r.prices })
    r.useSharedChannel = value
    message.success(`${r.tenantName}: 공용 알림톡 ${value ? '허용' : '차단'}`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    toggling.value = null
  }
}

const priceText = (own: number | null, def: number) => (own === null ? `${def}` : `${own}*`)
const channelBadge = (r: TenantPoints) =>
  r.channelStatus === 'CONNECTED'
    ? h(StatusBadge, { tone: 'good', label: '학원 채널' })
    : r.useSharedChannel
      ? h(StatusBadge, { tone: 'info', label: '공용 채널' })
      : h(StatusBadge, { tone: 'critical', label: '알림톡 불가' })

const columns = computed<DataTableColumns<TenantPoints>>(() => [
  { title: '학원', key: 'tenantName', minWidth: 160, render: (r) => h('div', [h('b', r.tenantName), h('div', { class: 'muted small' }, r.planCode ?? '요금제 없음')]) },
  { title: '잔액', key: 'balance', width: 110, align: 'right', sorter: (a, b) => a.balance - b.balance, render: (r) => h('b', { class: r.balance < LOW ? 'low' : '' }, `${num(r.balance)}P`) },
  { title: '이번 달 사용', key: 'usedThisMonth', width: 110, align: 'right', sorter: (a, b) => a.usedThisMonth - b.usedThisMonth, render: (r) => `${num(r.usedThisMonth)}P` },
  { title: '이번 달 충전', key: 'chargedThisMonth', width: 110, align: 'right', render: (r) => `${num(r.chargedThisMonth)}P` },
  {
    title: '1건 (알림톡·SMS·LMS)',
    key: 'prices',
    width: 160,
    align: 'center',
    render: (r) => h('span', { class: isCustom(r.prices) ? 'custom' : 'muted' }, [priceText(r.prices.alimtalk, prices.alimtalk), priceText(r.prices.sms, prices.sms), priceText(r.prices.lms, prices.lms)].join(' · ') + 'P'),
  },
  { title: '알림톡 발송', key: 'channel', width: 120, render: channelBadge },
  {
    title: '공용 알림톡 허용',
    key: 'useSharedChannel',
    width: 130,
    align: 'center',
    render: (r) => h(NSwitch, { value: r.useSharedChannel, loading: toggling.value === r.tenantId, 'onUpdate:value': (v: boolean) => toggleShared(r, v) }),
  },
  { title: '최근 사용', key: 'lastUsedAt', width: 110, render: (r) => (r.lastUsedAt ? dayjs(r.lastUsedAt).fromNow() : '-') },
  {
    title: '',
    key: 'actions',
    width: 210,
    render: (r) =>
      h('div', { class: 'actions' }, [
        h(NButton, { size: 'small', type: 'primary', secondary: true, onClick: () => openCharge(r) }, () => '충전·차감'),
        h(NButton, { size: 'small', onClick: () => openPolicy(r) }, () => '단가'),
        h(NButton, { size: 'small', quaternary: true, onClick: () => openLedger(r) }, () => '내역'),
      ]),
  },
])

// ---------------------------------------------------------------- 충전·차감
const charging = ref<TenantPoints | null>(null)
const chargeForm = reactive({ kind: 'CHARGE' as 'CHARGE' | 'DEDUCT', amount: 1000 as number | null, memo: '' })
const chargeBusy = ref(false)
function openCharge(r: TenantPoints) {
  charging.value = r
  Object.assign(chargeForm, { kind: 'CHARGE', amount: 1000, memo: '' })
}
async function submitCharge() {
  const t = charging.value!
  if (!chargeForm.amount || chargeForm.amount <= 0) return message.warning('포인트를 1 이상 입력하세요.')
  const amount = chargeForm.kind === 'CHARGE' ? chargeForm.amount : -chargeForm.amount
  if (amount < 0 && -amount > t.balance) return message.warning(`잔액(${num(t.balance)}P)보다 많이 차감할 수 없습니다.`)
  chargeBusy.value = true
  try {
    const r = await chargePoints(t.tenantId, amount, chargeForm.memo.trim() || (amount > 0 ? '운영자 충전' : '운영자 차감'))
    message.success(`${t.tenantName}: ${amount > 0 ? '충전' : '차감'} ${num(Math.abs(amount))}P · 잔액 ${num(r.balance)}P`)
    charging.value = null
    void load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  } finally {
    chargeBusy.value = false
  }
}

// ---------------------------------------------------------------- 학원별 단가·공용 채널
const policyOf = ref<TenantPoints | null>(null)
const policyForm = reactive({ useSharedChannel: true, custom: false, alimtalk: 1 as number | null, sms: 1 as number | null, lms: 1 as number | null })
const policyBusy = ref(false)
function openPolicy(r: TenantPoints) {
  policyOf.value = r
  Object.assign(policyForm, {
    useSharedChannel: r.useSharedChannel,
    custom: isCustom(r.prices),
    alimtalk: r.prices.alimtalk ?? prices.alimtalk,
    sms: r.prices.sms ?? prices.sms,
    lms: r.prices.lms ?? prices.lms,
  })
}
async function submitPolicy() {
  const t = policyOf.value!
  if (policyForm.custom && [policyForm.alimtalk, policyForm.sms, policyForm.lms].some((v) => v === null || v < 0)) return message.warning('1건당 포인트를 0 이상으로 입력하세요.')
  policyBusy.value = true
  try {
    await saveTenantPolicy(t.tenantId, {
      useSharedChannel: policyForm.useSharedChannel,
      prices: policyForm.custom ? { alimtalk: policyForm.alimtalk, sms: policyForm.sms, lms: policyForm.lms } : { alimtalk: null, sms: null, lms: null },
    })
    message.success(`${t.tenantName} 메시지 설정을 저장했습니다. 다음 발송부터 적용됩니다.`)
    policyOf.value = null
    void load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    policyBusy.value = false
  }
}

// ---------------------------------------------------------------- 내역
const ledgerOf = ref<TenantPoints | null>(null)
const ledger = ref<LedgerRow[]>([])
const TYPE: Record<LedgerRow['type'], string> = { CHARGE: '충전', GRANT: '지급', USE: '사용', REFUND: '환원', EXPIRE: '소멸' }
async function openLedger(r: TenantPoints) {
  ledgerOf.value = r
  ledger.value = []
  try {
    ledger.value = (await getTenantLedger(r.tenantId)).rows
  } catch (e) {
    message.error(e instanceof Error ? e.message : '내역을 불러오지 못했습니다.')
  }
}
const ledgerColumns: DataTableColumns<LedgerRow> = [
  { title: '일시', key: 'createdAt', width: 130, render: (r) => dayjs(r.createdAt).format('MM-DD HH:mm') },
  { title: '구분', key: 'type', width: 64, render: (r) => (r.type === 'USE' && !r.refType ? '차감' : TYPE[r.type]) },
  { title: '포인트', key: 'amount', width: 90, align: 'right', render: (r) => h('span', { class: r.amount < 0 ? 'minus' : 'plus' }, `${r.amount > 0 ? '+' : ''}${num(r.amount)}`) },
  { title: '잔액', key: 'balanceAfter', width: 90, align: 'right', render: (r) => num(r.balanceAfter) },
  { title: '내용', key: 'memo', ellipsis: { tooltip: true }, render: (r) => r.memo ?? '' },
]
</script>

<template>
  <div class="page">
    <PageHeader title="메시지 포인트" description="학원별 메시지 포인트를 충전·차감하고, 1건당 차감 포인트와 공용 알림톡 채널 사용 여부를 정합니다." />

    <section class="card rise prices">
      <div class="between">
        <div>
          <h3>1건당 차감 포인트 (기본)</h3>
          <p class="muted small">학원별 단가를 따로 정하지 않은 학원에 적용됩니다. 알림톡이 실패해 문자로 대신 보내도 알림톡 단가로 차감하며, 실패한 건은 자동으로 돌려줍니다. 학원 휴대폰으로 보내는 문자는 차감하지 않습니다.</p>
        </div>
        <span v-if="pricesUpdatedAt" class="muted small">최근 변경 {{ dayjs(pricesUpdatedAt).format('YYYY-MM-DD HH:mm') }}</span>
      </div>
      <div class="price-row">
        <label>알림톡 <NInputNumber v-model:value="prices.alimtalk" :min="0" :max="1000" size="small"><template #suffix>P</template></NInputNumber></label>
        <label>SMS (90byte 이하) <NInputNumber v-model:value="prices.sms" :min="0" :max="1000" size="small"><template #suffix>P</template></NInputNumber></label>
        <label>LMS (장문) <NInputNumber v-model:value="prices.lms" :min="0" :max="1000" size="small"><template #suffix>P</template></NInputNumber></label>
        <NButton type="primary" :loading="savingPrices" @click="submitPrices">저장</NButton>
      </div>
    </section>

    <div class="stats">
      <div class="card stat"><span class="muted">전체 잔액</span><b>{{ num(totals.balance) }}P</b></div>
      <div class="card stat"><span class="muted">이번 달 사용</span><b>{{ num(totals.used) }}P</b></div>
      <div class="card stat"><span class="muted">이번 달 충전</span><b>{{ num(totals.charged) }}P</b></div>
      <div class="card stat"><span class="muted">잔액 {{ LOW }}P 미만</span><b :class="{ low: totals.low }">{{ totals.low }}곳</b></div>
    </div>

    <section class="card rise">
      <div class="toolbar">
        <NInput v-model:value="q" placeholder="학원 이름" clearable size="small" class="search">
          <template #prefix><Search :size="14" /></template>
        </NInput>
        <NRadioGroup v-model:value="filter" size="small">
          <NRadioButton value="ALL">전체</NRadioButton>
          <NRadioButton value="LOW">잔액 부족</NRadioButton>
          <NRadioButton value="BLOCKED">공용 알림톡 차단</NRadioButton>
          <NRadioButton value="CUSTOM">학원별 단가</NRadioButton>
        </NRadioGroup>
        <span class="muted small">* 표시는 학원별 단가</span>
      </div>
      <NDataTable :columns="columns" :data="filtered" :loading="loading" :row-key="(r: TenantPoints) => r.tenantId" :scroll-x="1200" size="small" :pagination="{ pageSize: 20 }" />
    </section>

    <!-- 충전·차감 -->
    <NModal :show="!!charging" preset="card" :title="`${charging?.tenantName ?? ''} 포인트 충전·차감`" style="width: 420px" @update:show="(v: boolean) => !v && (charging = null)">
      <NForm label-placement="top" @submit.prevent="submitCharge">
        <p class="muted small">현재 잔액 <b>{{ num(charging?.balance ?? 0) }}P</b></p>
        <NFormItem label="구분">
          <NRadioGroup v-model:value="chargeForm.kind">
            <NRadioButton value="CHARGE">충전 (+)</NRadioButton>
            <NRadioButton value="DEDUCT">차감 (−)</NRadioButton>
          </NRadioGroup>
        </NFormItem>
        <NFormItem label="포인트"><NInputNumber v-model:value="chargeForm.amount" :min="1" :max="1000000" :step="100" style="width: 100%"><template #suffix>P</template></NInputNumber></NFormItem>
        <NFormItem label="메모 (내역에 표시)"><NInput v-model:value="chargeForm.memo" :maxlength="100" placeholder="예: 10월 충전 (입금 확인)" /></NFormItem>
        <NButton type="primary" block attr-type="submit" :loading="chargeBusy">{{ chargeForm.kind === 'CHARGE' ? '충전' : '차감' }}</NButton>
      </NForm>
    </NModal>

    <!-- 학원별 단가·공용 채널 -->
    <NModal :show="!!policyOf" preset="card" :title="`${policyOf?.tenantName ?? ''} 메시지 설정`" style="width: 460px" @update:show="(v: boolean) => !v && (policyOf = null)">
      <NForm label-placement="top">
        <NFormItem label="운영사 공용 알림톡 채널 사용">
          <div class="col">
            <NSwitch v-model:value="policyForm.useSharedChannel" />
            <span class="muted small">학원 카카오톡 채널이 연결되지 않았을 때 공용 채널로 알림톡을 보냅니다. 끄면 학원 채널이 연결될 때까지 알림톡을 보낼 수 없습니다(문자는 가능).</span>
          </div>
        </NFormItem>
        <NAlert v-if="policyOf?.channelStatus === 'CONNECTED'" type="info" :bordered="false" class="mb">학원 채널({{ policyOf.channelId }})이 연결되어 있어 학원 채널로 보냅니다.</NAlert>
        <NFormItem label="1건당 차감 포인트">
          <div class="col">
            <NSwitch v-model:value="policyForm.custom"><template #checked>학원별 단가</template><template #unchecked>기본 단가 사용</template></NSwitch>
            <div class="price-row">
              <label>알림톡 <NInputNumber v-model:value="policyForm.alimtalk" :disabled="!policyForm.custom" :min="0" :max="1000" size="small"><template #suffix>P</template></NInputNumber></label>
              <label>SMS <NInputNumber v-model:value="policyForm.sms" :disabled="!policyForm.custom" :min="0" :max="1000" size="small"><template #suffix>P</template></NInputNumber></label>
              <label>LMS <NInputNumber v-model:value="policyForm.lms" :disabled="!policyForm.custom" :min="0" :max="1000" size="small"><template #suffix>P</template></NInputNumber></label>
            </div>
            <span v-if="!policyForm.custom" class="muted small">기본 단가: 알림톡 {{ prices.alimtalk }}P · SMS {{ prices.sms }}P · LMS {{ prices.lms }}P</span>
          </div>
        </NFormItem>
        <NButton type="primary" block :loading="policyBusy" @click="submitPolicy">저장</NButton>
      </NForm>
    </NModal>

    <!-- 내역 -->
    <NDrawer :show="!!ledgerOf" :width="560" @update:show="(v: boolean) => !v && (ledgerOf = null)">
      <NDrawerContent :title="`${ledgerOf?.tenantName ?? ''} 포인트 내역 (최근 100건)`" closable>
        <NDataTable :columns="ledgerColumns" :data="ledger" size="small" :row-key="(r: LedgerRow) => r.id" />
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.prices h3 {
  margin: 0 0 4px;
  font-size: 15px;
}
.price-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px 16px;
  margin-top: 12px;
}
.price-row label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
.price-row :deep(.n-input-number) {
  width: 100px;
}
.stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: 12px;
  margin: 16px 0;
}
.stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
}
.stat b {
  font-size: 20px;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}
.search {
  width: 200px;
}
.col {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.mb {
  margin-bottom: 12px;
}
.small {
  font-size: 12px;
}
:deep(.low) {
  color: var(--danger, #d03050);
}
:deep(.custom) {
  color: var(--brand);
  font-weight: 700;
}
:deep(.minus) {
  color: var(--danger, #d03050);
}
:deep(.plus) {
  color: var(--brand);
}
:deep(.actions) {
  display: flex;
  gap: 6px;
}
</style>
