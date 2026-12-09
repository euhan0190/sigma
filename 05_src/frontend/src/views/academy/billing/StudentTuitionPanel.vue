<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NCollapseTransition, NDatePicker, NEmpty, NForm, NFormItem, NInput, NInputNumber, NModal, NPopconfirm, NSelect, useMessage } from 'naive-ui'
import { CalendarX, History, Pencil, Plus, Trash2 } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  createStudentTuition,
  currentMonth,
  deleteStudentTuition,
  discountAmountOf,
  endStudentTuition,
  estimateStudentInvoice,
  listDiscountPolicies,
  listStudentTuitions,
  listTuitionHistory,
  updateStudentTuition,
  type StudentTuitionInput,
  type StudentTuitionList,
  type StudentTuitionRow,
} from '@/api/billing'
import { listStudentClassOptions, type ClassOption } from '@/api/academy'
import type { DiscountPolicy } from '@/api/types'
import type { TuitionHistory } from '@/api/types'
import { date, dayjs, won } from '@/utils/format'

/**
 * 학생별 수강료 관리 (FR-AC-060). 학생 상세·수강료 화면에서 함께 쓴다.
 * 항목마다 금액·개별 할인·청구 기간을 정하고, 월 일괄 청구는 이 항목을 기준으로 청구서를 만든다.
 */
const props = defineProps<{ studentId: string }>()
const emit = defineEmits<{ changed: [] }>()
const message = useMessage()

const data = ref<StudentTuitionList>({ items: [], enrolledClasses: [] })
const rows = computed(() => data.value.items)
const estimate = ref<Awaited<ReturnType<typeof estimateStudentInvoice>>>(null)
const classes = ref<ClassOption[]>([])
async function load() {
  try {
    ;[data.value, estimate.value] = await Promise.all([listStudentTuitions(props.studentId), estimateStudentInvoice(props.studentId)])
    if (showHistory.value) history.value = await listTuitionHistory(props.studentId)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수강료를 불러오지 못했습니다.')
  }
}
// 개별 할인을 정할 때 고를 수 있는 임의 할인 정책 (켜진 것만)
const manualPolicies = ref<DiscountPolicy[]>([])
onMounted(async () => {
  await load()
  classes.value = await listStudentClassOptions().catch(() => [])
  manualPolicies.value = (await listDiscountPolicies().catch(() => [])).filter((d) => d.kind === 'MANUAL' && d.active)
})
const policyOptions = computed(() =>
  manualPolicies.value.map((d) => ({ label: `${d.name} (${d.type === 'RATE' ? `${d.value}%` : won(d.value)})`, value: d.id })),
)
function applyPolicy(id: string | null) {
  const d = manualPolicies.value.find((x) => x.id === id)
  if (!d) return
  form.value.discount = discountAmountOf(d, form.value.amount)
  form.value.discountReason = d.name
}
watch(() => props.studentId, load)

// 변경 이력
const showHistory = ref(false)
const history = ref<TuitionHistory[]>([])
async function toggleHistory() {
  showHistory.value = !showHistory.value
  if (showHistory.value) history.value = await listTuitionHistory(props.studentId)
}
const ACTION = { CREATE: '등록', UPDATE: '수정', END: '청구 종료', DELETE: '삭제' } as const

const active = computed(() => rows.value.filter((r) => r.state === 'ACTIVE'))
const monthly = computed(() => {
  const amount = active.value.reduce((s, r) => s + r.amount, 0)
  const discount = active.value.reduce((s, r) => s + r.discount, 0)
  return { amount, discount, net: amount - discount }
})
const missing = computed(() => data.value.enrolledClasses.filter((c) => !active.value.some((r) => r.classGroupId === c.id)))
const STATE = { ACTIVE: { tone: 'good', label: '청구 중' }, SCHEDULED: { tone: 'info', label: '예정' }, ENDED: { tone: 'neutral', label: '종료' } } as const
const monthLabel = (m: string) => dayjs(`${m}-01`).format('YYYY.MM')
const toMonth = (ts: number) => dayjs(ts).format('YYYY-MM')
const toTs = (m: string) => dayjs(`${m}-01`).valueOf()

// ---------------------------------------------------------------------
// 등록·수정
// ---------------------------------------------------------------------
const modal = ref(false)
const editingId = ref<string | null>(null)
const saving = ref(false)
const form = ref({ classGroupId: null as string | null, name: '', amount: 0, discount: 0, discountReason: '', start: toTs(currentMonth()), end: null as number | null, memo: '' })

const classOptions = computed(() => {
  const mine = new Set(data.value.enrolledClasses.map((c) => c.id))
  return [...classes.value]
    .sort((a, b) => Number(mine.has(b.id)) - Number(mine.has(a.id)))
    .map((c) => ({ label: `${c.name}${mine.has(c.id) ? ' · 수강 중' : ''} (기본 ${won(c.tuition)})`, value: c.id }))
})
const classById = (id: string | null) => classes.value.find((c) => c.id === id) ?? data.value.enrolledClasses.find((c) => c.id === id)

function openCreate(classGroupId?: string) {
  editingId.value = null
  const cg = classGroupId ? classById(classGroupId) : undefined
  // 반을 지정하지 않아도 등록할 수 있다: 반 없이 시작하고, 반을 고르면 반 기본값을 채운다
  form.value = { classGroupId: cg?.id ?? null, name: cg ? `${cg.name} 수강료` : '월 수강료', amount: cg?.tuition ?? 0, discount: 0, discountReason: '', start: toTs(currentMonth()), end: null, memo: '' }
  modal.value = true
}

function openEdit(r: StudentTuitionRow) {
  editingId.value = r.id
  form.value = { classGroupId: r.classGroupId, name: r.name, amount: r.amount, discount: r.discount, discountReason: r.discountReason ?? '', start: toTs(r.startMonth), end: r.endMonth ? toTs(r.endMonth) : null, memo: r.memo ?? '' }
  modal.value = true
}

// 반을 고르면 항목명·금액을 반 기본값으로 채운다 (금액은 고칠 수 있다). 반을 비우면 반 없이 입력
function pickClass(id: string | null) {
  form.value.classGroupId = id
  const cg = classById(id)
  if (!cg) return
  form.value.name = `${cg.name} 수강료`
  form.value.amount = cg.tuition
}
const selectedDefault = computed(() => classById(form.value.classGroupId)?.tuition ?? null)

async function save() {
  const f = form.value
  if (!f.name.trim()) return message.warning('항목명을 입력하세요.')
  const input: StudentTuitionInput = {
    classGroupId: f.classGroupId,
    name: f.name,
    amount: f.amount,
    discount: f.discount,
    discountReason: f.discountReason || null,
    startMonth: toMonth(f.start),
    endMonth: f.end ? toMonth(f.end) : null,
    memo: f.memo || null,
  }
  saving.value = true
  try {
    if (editingId.value) await updateStudentTuition(props.studentId, editingId.value, input)
    else await createStudentTuition(props.studentId, input)
    message.success(editingId.value ? '수강료를 수정했습니다. 다음 청구부터 적용됩니다.' : '수강료를 등록했습니다.')
    modal.value = false
    await load()
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

// ---------------------------------------------------------------------
// 청구 종료·삭제
// ---------------------------------------------------------------------
const endModal = ref(false)
const endTarget = ref<StudentTuitionRow | null>(null)
const endAt = ref(toTs(currentMonth()))
function openEnd(r: StudentTuitionRow) {
  endTarget.value = r
  endAt.value = toTs(r.startMonth > currentMonth() ? r.startMonth : currentMonth())
  endModal.value = true
}
async function saveEnd() {
  try {
    await endStudentTuition(props.studentId, endTarget.value!.id, toMonth(endAt.value))
    message.success(`${monthLabel(toMonth(endAt.value))}까지만 청구합니다.`)
    endModal.value = false
    await load()
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  }
}
async function remove(r: StudentTuitionRow) {
  try {
    await deleteStudentTuition(props.studentId, r.id)
    message.success('수강료 항목을 삭제했습니다.')
    await load()
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div class="panel">
    <div class="summary">
      <div><span class="muted">이번 달 수강료</span><b>{{ won(monthly.amount) }}</b></div>
      <div><span class="muted">개별 할인</span><b class="minus">{{ monthly.discount ? `-${won(monthly.discount)}` : '-' }}</b></div>
      <div v-if="estimate">
        <span class="muted">{{ dayjs(`${estimate.month}-01`).format('M') }}월 예상 청구액</span>
        <b>{{ won(estimate.total) }}</b>
        <small v-if="estimate.discount > monthly.discount && estimate.items.length" class="muted">자동 할인 포함</small>
      </div>
      <div v-else><span class="muted">월 청구 기준액</span><b>{{ won(monthly.net) }}</b></div>
      <NButton type="primary" size="small" @click="openCreate()"><template #icon><Plus :size="15" /></template>수강료 추가</NButton>
    </div>

    <div v-if="missing.length" class="warn">
      수강 중이지만 수강료가 없는 반:
      <a v-for="c in missing" :key="c.id" @click="openCreate(c.id)">{{ c.name }} 등록</a>
    </div>

    <NEmpty v-if="!rows.length" description="등록된 수강료가 없습니다. 이 학생은 월 일괄 청구에서 빠집니다." />
    <div v-for="r in rows" :key="r.id" class="item" :class="{ ended: r.state === 'ENDED' }">
      <div class="grow">
        <div class="row-line">
          <strong>{{ r.name }}</strong>
          <StatusBadge :tone="STATE[r.state].tone" :label="STATE[r.state].label" />
          <StatusBadge v-if="!r.classGroupId" tone="neutral" label="반 미지정" />
        </div>
        <div class="muted small">
          {{ monthLabel(r.startMonth) }} ~ {{ r.endMonth ? monthLabel(r.endMonth) : '계속' }}
          <template v-if="r.defaultAmount !== null && r.defaultAmount !== r.amount"> · 반 기본 {{ won(r.defaultAmount) }}</template>
          <template v-if="r.discount"> · 할인 사유: {{ r.discountReason }}</template>
          <template v-if="r.memo"> · {{ r.memo }}</template>
        </div>
      </div>
      <div class="amount">
        <div v-if="r.discount" class="muted small strike">{{ won(r.amount) }}</div>
        <b>{{ won(r.amount - r.discount) }}</b>
      </div>
      <div class="ops">
        <NButton quaternary size="small" title="수정" @click="openEdit(r)"><Pencil :size="15" /></NButton>
        <NButton v-if="r.state !== 'ENDED' && !r.endMonth" quaternary size="small" title="청구 종료" @click="openEnd(r)"><CalendarX :size="15" /></NButton>
        <NPopconfirm @positive-click="remove(r)">
          <template #trigger><NButton quaternary size="small" title="삭제"><Trash2 :size="15" /></NButton></template>
          이 항목을 삭제할까요? 이미 청구된 항목은 삭제할 수 없습니다.
        </NPopconfirm>
      </div>
    </div>
    <div class="history-head">
      <NButton text size="small" @click="toggleHistory"><template #icon><History :size="14" /></template>변경 이력 {{ showHistory ? '접기' : '보기' }}</NButton>
    </div>
    <NCollapseTransition :show="showHistory">
      <NEmpty v-if="!history.length" size="small" description="변경 이력이 없습니다" />
      <div v-for="(h, i) in history" :key="i" class="history muted small">
        <span class="h-at">{{ date(h.changedAt, 'YYYY.MM.DD HH:mm') }}</span>
        <b>{{ ACTION[h.action] }}</b>
        <span class="grow">{{ h.name }} · {{ won(h.amount - h.discount) }}<template v-if="h.discount"> (할인 {{ won(h.discount) }})</template> · {{ monthLabel(h.startMonth) }} ~ {{ h.endMonth ? monthLabel(h.endMonth) : '계속' }}</span>
        <span>{{ h.changedBy ?? '-' }}</span>
      </div>
    </NCollapseTransition>
    <p class="muted small note">금액을 바꾸면 다음 청구부터 적용됩니다. 이미 발행된 청구서는 바뀌지 않습니다. 형제·장기 수강 등 자동 할인은 청구할 때 추가로 적용됩니다.</p>

    <NModal v-model:show="modal" preset="card" :title="editingId ? '수강료 수정' : '수강료 추가'" style="max-width: 480px">
      <NForm label-placement="top">
        <NFormItem label="반 (선택)">
          <NSelect
            :value="form.classGroupId"
            :options="classOptions"
            filterable
            clearable
            :placeholder="classes.length ? '반 없이 입력 (반을 고르면 반 기본 수강료를 채웁니다)' : '등록된 반이 없습니다 — 반 없이 입력하세요'"
            :disabled="!!editingId"
            @update:value="pickClass"
          />
        </NFormItem>
        <NFormItem label="항목명 (청구서에 표시)"><NInput v-model:value="form.name" placeholder="예: 월 수강료, 주말 특강, 교재비" /></NFormItem>
        <div class="two">
          <NFormItem label="월 수강료">
            <NInputNumber v-model:value="form.amount" :step="10000" :min="0" style="width: 100%"><template #suffix>원</template></NInputNumber>
          </NFormItem>
          <NFormItem label="개별 할인">
            <NInputNumber v-model:value="form.discount" :step="10000" :min="0" :max="form.amount" style="width: 100%"><template #suffix>원</template></NInputNumber>
          </NFormItem>
        </div>
        <p v-if="selectedDefault !== null && selectedDefault !== form.amount" class="muted small hint">
          반 기본 수강료({{ won(selectedDefault) }})와 다릅니다.
          <a @click="form.amount = selectedDefault!">기본값으로</a>
        </p>
        <NFormItem v-if="policyOptions.length" label="할인 정책에서 선택 (선택)">
          <NSelect :value="null" :options="policyOptions" placeholder="임의 할인 정책을 고르면 할인액·사유가 채워집니다" clearable @update:value="applyPolicy" />
        </NFormItem>
        <NFormItem v-if="form.discount > 0" label="할인 사유"><NInput v-model:value="form.discountReason" placeholder="예: 성적 우수 장학" /></NFormItem>
        <div class="two">
          <NFormItem label="청구 시작 월"><NDatePicker v-model:value="form.start" type="month" style="width: 100%" /></NFormItem>
          <NFormItem label="청구 종료 월"><NDatePicker v-model:value="form.end" type="month" clearable placeholder="계속" style="width: 100%" /></NFormItem>
        </div>
        <NFormItem label="메모"><NInput v-model:value="form.memo" placeholder="선택" /></NFormItem>
        <div class="net">이 학생 월 청구액 <b>{{ won(Math.max(0, form.amount - form.discount)) }}</b></div>
      </NForm>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="modal = false">취소</NButton>
          <NButton type="primary" :loading="saving" @click="save">저장</NButton>
        </div>
      </template>
    </NModal>

    <NModal v-model:show="endModal" preset="card" title="청구 종료" style="max-width: 400px">
      <p class="muted small">{{ endTarget?.name }} — 선택한 월까지만 청구하고 그 뒤로는 일괄 청구에서 빠집니다.</p>
      <NDatePicker v-model:value="endAt" type="month" style="width: 100%" />
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="endModal = false">취소</NButton>
          <NButton type="primary" @click="saveEnd">종료</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.summary {
  display: flex;
  align-items: center;
  gap: 24px;
  flex-wrap: wrap;
  margin: 6px 0 12px;
}
.summary > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12.5px;
}
.summary b {
  font-size: 18px;
}
.summary > :last-child {
  margin-left: auto;
}
.minus {
  color: var(--critical-text);
}
.warn {
  padding: 10px 12px;
  border-radius: 10px;
  margin-bottom: 10px;
  font-size: 12.5px;
  background: color-mix(in srgb, var(--warning, #fab219) 14%, transparent);
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.warn a,
.hint a {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
}
.item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  border: 1px solid var(--border);
  margin-top: 8px;
}
.item.ended {
  opacity: 0.55;
}
.row-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.grow {
  flex: 1;
  min-width: 0;
}
.amount {
  text-align: right;
  white-space: nowrap;
}
.strike {
  text-decoration: line-through;
}
.ops {
  display: flex;
}
.small {
  font-size: 12.5px;
}
.note {
  margin-top: 12px;
}
.history-head {
  margin-top: 12px;
}
.history {
  display: flex;
  gap: 10px;
  padding: 6px 2px;
  border-bottom: 1px dashed var(--border);
}
.h-at {
  white-space: nowrap;
}
.two {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 12px;
}
.hint {
  margin: -8px 0 12px;
}
.net {
  text-align: right;
  font-size: 13px;
}
.net b {
  font-size: 18px;
  margin-left: 6px;
}
</style>
