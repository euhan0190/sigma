<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import { NAlert, NButton, NDataTable, NDatePicker, NDrawer, NDrawerContent, NForm, NFormItem, NInput, NInputNumber, NRadioButton, NRadioGroup, NSelect, NSwitch, NTabPane, NTabs, useMessage, type DataTableColumns } from 'naive-ui'
import { Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getTenantOverride, getTenantUsage, listPlanQuotas, savePlanQuota, saveTenantOverride, type OveragePolicy, type PlanQuota, type QuotaStatus, type TenantOverride, type TenantUsage, type TenantUsageRow } from '@/api/llmAdmin'
import { dayjs, num, won } from '@/utils/format'

/** 운영 콘솔 > AI 사용량·과금: 요금제별 월 포함 토큰·초과 정책, 학원별 사용량과 예외 설정 */
const message = useMessage()
const tab = ref<'tenants' | 'plans'>('tenants')
const k = (n: number | null) => (n === null ? '무제한' : `${num(Math.round(n / 1000))}K`)
const POLICY: Record<OveragePolicy, string> = { BLOCK: '차단', CHARGE: '초과 과금' }
const STATUS: Record<QuotaStatus, { tone: 'good' | 'warning' | 'serious' | 'critical' | 'neutral'; label: string }> = {
  OK: { tone: 'good', label: '정상' },
  NEAR: { tone: 'warning', label: '80% 넘음' },
  LIMIT: { tone: 'serious', label: '포함량 소진' },
  BLOCKED: { tone: 'critical', label: '차단 중' },
  DISABLED: { tone: 'neutral', label: 'AI 꺼짐' },
}

// ---------------------------------------------------------------- 요금제별 기본값
type PlanForm = { aiEnabled: boolean; unlimited: boolean; includedK: number | null; overagePolicy: OveragePolicy; overagePricePer1k: number | null; capK: number | null }
const plans = ref<PlanQuota[]>([])
const planForms = ref<Record<string, PlanForm>>({})
function applyPlans(list: PlanQuota[]) {
  plans.value = list
  planForms.value = Object.fromEntries(
    list.map((p) => [
      p.planCode,
      { aiEnabled: p.aiEnabled, unlimited: p.includedTokens === null, includedK: p.includedTokens === null ? null : p.includedTokens / 1000, overagePolicy: p.overagePolicy, overagePricePer1k: p.overagePricePer1k, capK: p.overageCapTokens === null ? null : p.overageCapTokens / 1000 },
    ]),
  )
}
const savingPlan = ref<string | null>(null)
async function savePlan(code: string) {
  const f = planForms.value[code]!
  if (!f.unlimited && (f.includedK === null || f.includedK < 0)) return message.warning('월 포함 토큰을 입력하세요.')
  if (f.overagePolicy === 'CHARGE' && (f.overagePricePer1k === null || f.overagePricePer1k < 0)) return message.warning('초과 단가를 입력하세요.')
  savingPlan.value = code
  try {
    applyPlans(
      await savePlanQuota(code, {
        aiEnabled: f.aiEnabled,
        includedTokens: f.unlimited ? null : Math.round(f.includedK! * 1000),
        overagePolicy: f.overagePolicy,
        overagePricePer1k: f.overagePolicy === 'CHARGE' ? f.overagePricePer1k! : 0,
        overageCapTokens: f.overagePolicy === 'CHARGE' && f.capK !== null ? Math.round(f.capK * 1000) : null,
      }),
    )
    message.success(`${code} 요금제 AI 한도를 저장했습니다. 예외 설정이 없는 학원에 바로 적용됩니다.`)
    void loadUsage()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    savingPlan.value = null
  }
}

// ---------------------------------------------------------------- 학원별 사용량
const month = ref(dayjs().startOf('month').valueOf())
const usage = ref<TenantUsage | null>(null)
const loading = ref(false)
const q = ref('')
const statusFilter = ref<QuotaStatus | null>(null)
async function loadUsage() {
  loading.value = true
  try {
    usage.value = await getTenantUsage(dayjs(month.value).format('YYYY-MM'))
  } catch (e) {
    message.error(e instanceof Error ? e.message : '사용량을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(async () => {
  void loadUsage()
  applyPlans(await listPlanQuotas())
})
watch(month, loadUsage)

const rows = computed(() =>
  (usage.value?.rows ?? []).filter((r) => (!statusFilter.value || r.status === statusFilter.value) && (!q.value.trim() || r.tenantName.includes(q.value.trim()))),
)
const statusOptions = Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))
const columns: DataTableColumns<TenantUsageRow> = [
  {
    title: '학원',
    key: 'tenantName',
    minWidth: 180,
    render: (r) => h('span', [r.tenantName, r.hasOverride ? h('span', { class: 'ov' }, ' 예외') : null, r.usesOwnKey ? h('span', { class: 'own' }, ' 학원 키') : null]),
  },
  { title: '요금제', key: 'planName', width: 90 },
  { title: '호출', key: 'calls', width: 80, render: (r) => `${num(r.calls)}회`, sorter: (a, b) => a.calls - b.calls },
  { title: '사용 / 포함', key: 'usedTokens', width: 150, render: (r) => `${k(r.usedTokens)} / ${k(r.includedTokens)}`, sorter: (a, b) => a.usedTokens - b.usedTokens },
  {
    title: '사용률',
    key: 'rate',
    width: 80,
    render: (r) => (r.includedTokens ? `${Math.round((r.usedTokens / r.includedTokens) * 100)}%` : '-'),
  },
  { title: '정책', key: 'policy', width: 90, render: (r) => POLICY[r.policy] },
  { title: '초과', key: 'overageTokens', width: 90, render: (r) => (r.overageTokens ? k(r.overageTokens) : '-') },
  { title: '청구 예정', key: 'overageCharge', width: 110, render: (r) => (r.overageCharge ? won(r.overageCharge) : '-'), sorter: (a, b) => a.overageCharge - b.overageCharge },
  { title: '상태', key: 'status', width: 120, render: (r) => h(StatusBadge, { tone: STATUS[r.status].tone, label: STATUS[r.status].label }) },
  { title: '학원 키 사용(참고)', key: 'ownKeyTokens', width: 140, render: (r) => (r.ownKeyCalls ? `${num(r.ownKeyCalls)}회 · ${k(r.ownKeyTokens)}` : '-') },
]

// ---------------------------------------------------------------- 학원 예외 설정
const editing = ref<TenantUsageRow | null>(null)
const ov = ref<{ aiEnabled: 'PLAN' | 'ON' | 'OFF'; includedK: number | null; overagePolicy: OveragePolicy | null; overagePricePer1k: number | null; capK: number | null; memo: string }>({
  aiEnabled: 'PLAN',
  includedK: null,
  overagePolicy: null,
  overagePricePer1k: null,
  capK: null,
  memo: '',
})
const savingOv = ref(false)
const planOf = computed(() => plans.value.find((p) => p.planCode === editing.value?.planCode) ?? null)
async function openOverride(r: TenantUsageRow) {
  editing.value = r
  const o = await getTenantOverride(r.tenantId)
  ov.value = {
    aiEnabled: o.aiEnabled === null ? 'PLAN' : o.aiEnabled ? 'ON' : 'OFF',
    includedK: o.includedTokens === null ? null : o.includedTokens / 1000,
    overagePolicy: o.overagePolicy,
    overagePricePer1k: o.overagePricePer1k,
    capK: o.overageCapTokens === null ? null : o.overageCapTokens / 1000,
    memo: o.memo ?? '',
  }
}
async function saveOverride(clear = false) {
  const r = editing.value!
  const v = ov.value
  const body: TenantOverride = clear
    ? { aiEnabled: null, includedTokens: null, overagePolicy: null, overagePricePer1k: null, overageCapTokens: null, memo: null }
    : {
        aiEnabled: v.aiEnabled === 'PLAN' ? null : v.aiEnabled === 'ON',
        includedTokens: v.includedK === null ? null : Math.round(v.includedK * 1000),
        overagePolicy: v.overagePolicy,
        overagePricePer1k: v.overagePricePer1k,
        overageCapTokens: v.capK === null ? null : Math.round(v.capK * 1000),
        memo: v.memo.trim() || null,
      }
  savingOv.value = true
  try {
    await saveTenantOverride(r.tenantId, body)
    message.success(clear ? `${r.tenantName}: 예외를 지우고 요금제 기본값을 씁니다.` : `${r.tenantName} 예외 설정을 저장했습니다.`)
    editing.value = null
    await loadUsage()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    savingOv.value = false
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="AI 사용량·과금" description="학원별 월 AI 사용량(토큰)과 한도, 초과 과금을 관리합니다. 월은 매달 1일(한국 시간)에 초기화됩니다." />

    <NTabs v-model:value="tab" type="line" class="card rise tabs">
      <NTabPane name="tenants" tab="학원별 사용량">
        <div class="toolbar">
          <NDatePicker v-model:value="month" type="month" :is-date-disabled="(t: number) => t > Date.now()" style="width: 150px" />
          <NInput v-model:value="q" clearable placeholder="학원 검색" style="max-width: 220px">
            <template #prefix><Search :size="14" /></template>
          </NInput>
          <NSelect v-model:value="statusFilter" clearable placeholder="상태 전체" :options="statusOptions" style="width: 150px" />
        </div>
        <div v-if="usage" class="grid grid-3 totals">
          <div class="stat"><span class="muted">AI 호출</span><b>{{ num(usage.totals.calls) }}회</b></div>
          <div class="stat"><span class="muted">사용 토큰</span><b>{{ k(usage.totals.usedTokens) }}</b></div>
          <div class="stat"><span class="muted">초과 청구 예정</span><b>{{ won(usage.totals.overageCharge) }}</b></div>
        </div>
        <p class="muted small">사용·초과·청구는 운영사 공용 키 호출만 셉니다(학원 키 사용분은 학원이 공급자에 직접 내므로 참고로만 표시). 청구 예정 금액은 (초과 토큰 ÷ 1,000 × 단가, 상한까지)를 올림한 값입니다. 구독 청구서에 자동으로 더하지 않으니 정산 때 참고하세요. 행을 누르면 학원별 예외를 설정합니다.</p>
        <NDataTable
          size="small"
          :columns="columns"
          :data="rows"
          :loading="loading"
          :bordered="false"
          :scroll-x="1140"
          :pagination="{ pageSize: 20 }"
          :row-props="(r: TenantUsageRow) => ({ style: 'cursor: pointer', onClick: () => openOverride(r) })"
        />
      </NTabPane>

      <NTabPane name="plans" tab="요금제별 기본값">
        <NAlert type="info" :bordered="false" class="block">
          학원은 요금제 값을 따르고, 학원별 예외를 두면 그 값이 먼저 적용됩니다. <b>차단</b>이면 포함량을 다 쓴 학원은 다음 달까지 문항을 만들 수 없고,
          <b>초과 과금</b>이면 상한까지 계속 쓰고 초과분을 청구합니다.
        </NAlert>
        <div class="grid grid-3">
          <section v-for="p in plans" :key="p.planCode" class="plan">
            <header class="between">
              <strong>{{ p.planName }}</strong>
              <NSwitch v-model:value="planForms[p.planCode]!.aiEnabled"><template #checked>AI 사용</template><template #unchecked>AI 끔</template></NSwitch>
            </header>
            <NForm label-placement="top" size="small" :show-feedback="false" class="form" :disabled="!planForms[p.planCode]!.aiEnabled">
              <NFormItem label="월 포함 토큰 (천 단위)">
                <div class="row full">
                  <NInputNumber v-model:value="planForms[p.planCode]!.includedK" :min="0" :step="100" :disabled="planForms[p.planCode]!.unlimited" style="flex: 1"><template #suffix>K</template></NInputNumber>
                  <NSwitch v-model:value="planForms[p.planCode]!.unlimited" size="small" /><span class="small">무제한</span>
                </div>
              </NFormItem>
              <NFormItem label="포함량을 넘으면">
                <NRadioGroup v-model:value="planForms[p.planCode]!.overagePolicy" size="small" :disabled="planForms[p.planCode]!.unlimited">
                  <NRadioButton value="BLOCK">차단</NRadioButton>
                  <NRadioButton value="CHARGE">초과 과금</NRadioButton>
                </NRadioGroup>
              </NFormItem>
              <template v-if="planForms[p.planCode]!.overagePolicy === 'CHARGE' && !planForms[p.planCode]!.unlimited">
                <NFormItem label="초과 단가 (원 / 1K 토큰)">
                  <NInputNumber v-model:value="planForms[p.planCode]!.overagePricePer1k" :min="0" :precision="2" style="width: 100%"><template #suffix>원</template></NInputNumber>
                </NFormItem>
                <NFormItem label="초과 상한 (비우면 상한 없음)">
                  <NInputNumber v-model:value="planForms[p.planCode]!.capK" :min="0" :step="100" clearable style="width: 100%"><template #suffix>K</template></NInputNumber>
                </NFormItem>
              </template>
            </NForm>
            <NButton type="primary" size="small" block :loading="savingPlan === p.planCode" @click="savePlan(p.planCode)">저장</NButton>
          </section>
        </div>
      </NTabPane>
    </NTabs>

    <NDrawer :show="!!editing" width="min(440px, 100vw)" @update:show="(v: boolean) => !v && (editing = null)">
      <NDrawerContent v-if="editing" :title="`${editing.tenantName} · AI 예외 설정`" closable>
        <div class="muted small block">
          요금제 {{ editing.planName }} 기본값:
          <template v-if="planOf">{{ planOf.aiEnabled ? `월 ${k(planOf.includedTokens)}, ${POLICY[planOf.overagePolicy]}${planOf.overagePolicy === 'CHARGE' ? ` ${planOf.overagePricePer1k}원/1K, 상한 ${k(planOf.overageCapTokens)}` : ''}` : 'AI 끔' }}</template>
          <br />이번 달 사용 {{ k(editing.usedTokens) }} · 비운 항목은 요금제 값을 씁니다.
        </div>
        <NForm label-placement="top" :show-feedback="false" class="form">
          <NFormItem label="AI 사용">
            <NRadioGroup v-model:value="ov.aiEnabled" size="small">
              <NRadioButton value="PLAN">요금제 값</NRadioButton>
              <NRadioButton value="ON">사용</NRadioButton>
              <NRadioButton value="OFF">사용 안 함</NRadioButton>
            </NRadioGroup>
          </NFormItem>
          <NFormItem label="월 포함 토큰 (천 단위)">
            <NInputNumber v-model:value="ov.includedK" :min="0" :step="100" clearable placeholder="요금제 값" style="width: 100%"><template #suffix>K</template></NInputNumber>
          </NFormItem>
          <NFormItem label="포함량을 넘으면">
            <NSelect v-model:value="ov.overagePolicy" clearable placeholder="요금제 값" :options="[{ label: '차단', value: 'BLOCK' }, { label: '초과 과금', value: 'CHARGE' }]" />
          </NFormItem>
          <NFormItem label="초과 단가 (원 / 1K 토큰)">
            <NInputNumber v-model:value="ov.overagePricePer1k" :min="0" :precision="2" clearable placeholder="요금제 값" style="width: 100%"><template #suffix>원</template></NInputNumber>
          </NFormItem>
          <NFormItem label="초과 상한 (천 단위)">
            <NInputNumber v-model:value="ov.capK" :min="0" :step="100" clearable placeholder="요금제 값" style="width: 100%"><template #suffix>K</template></NInputNumber>
          </NFormItem>
          <NFormItem label="메모">
            <NInput v-model:value="ov.memo" type="textarea" :rows="3" maxlength="300" placeholder="예: 11월 프로모션으로 한도 2배" />
          </NFormItem>
        </NForm>
        <template #footer>
          <div class="between" style="width: 100%">
            <NButton quaternary type="error" :disabled="!editing.hasOverride || savingOv" @click="saveOverride(true)">예외 지우기</NButton>
            <div class="row">
              <NButton @click="editing = null">취소</NButton>
              <NButton type="primary" :loading="savingOv" @click="saveOverride()">저장</NButton>
            </div>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.totals {
  margin-bottom: 8px;
}
.stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--surface-2);
}
.stat b {
  font-size: 18px;
}
.small {
  font-size: 12px;
}
.block {
  margin-bottom: 14px;
}
.plan {
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.full {
  width: 100%;
}
:deep(.own) {
  font-size: 11px;
  font-weight: 700;
  color: var(--good);
}
:deep(.ov) {
  font-size: 11px;
  font-weight: 700;
  color: var(--brand);
}
</style>
