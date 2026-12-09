<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NCheckbox, NDataTable, NDrawer, NDrawerContent, NForm, NFormItem, NInput, NInputNumber, NModal, NPopconfirm, NRadioButton, NRadioGroup, NSelect, NSwitch, NTabPane, NTabs, useMessage, type DataTableColumns } from 'naive-ui'
import { ArrowUpRight, CircleAlert, Pencil, Percent, Plus, Receipt, Search, Tag, Trash2, Wallet } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import StudentTuitionPanel from './StudentTuitionPanel.vue'
import {
  createDiscountPolicy,
  deleteDiscountPolicy,
  DISCOUNT_KIND,
  getTuitionSettings,
  listStudentTuitionSummaries,
  toggleDiscount,
  updateDiscountPolicy,
  updateTuition,
  type DiscountPolicyInput,
  type StudentTuitionSummary,
} from '@/api/billing'
import type { DiscountPolicy } from '@/api/types'
import { GRADES } from '@/utils/labels'
import { isReal } from '@/api/client'
import { won, wonCompact } from '@/utils/format'

/**
 * 교육비 관리 (FR-AC-060, 예전 이름 수강료 관리). 수강료는 학생별로 등록·관리하고, 반 수강료는 반 배정 시 채워 주는 기본값이다.
 */
const REAL = isReal('students')
const route = useRoute()
const router = useRouter()
const message = useMessage()
const tab = ref(String(route.query.tab ?? 'students'))
watch(tab, (t) => router.replace({ query: { ...route.query, tab: t } }))

// ---------------------------------------------------------------------
// 학생별 수강료
// ---------------------------------------------------------------------
const q = ref('')
const grade = ref<string | null>(null)
const onlyCustom = ref(false)
const rows = ref<StudentTuitionSummary[]>([])
const loading = ref(false)
async function loadStudents() {
  loading.value = true
  rows.value = await listStudentTuitionSummaries({ q: q.value, grade: grade.value })
  loading.value = false
}
onMounted(loadStudents)
watch(grade, loadStudents)

const visible = computed(() => rows.value.filter((r) => !onlyCustom.value || r.customized || r.missingClasses.length || !r.itemCount))
const totals = computed(() => ({
  students: rows.value.length,
  amount: rows.value.reduce((s, r) => s + r.amount, 0),
  discount: rows.value.reduce((s, r) => s + r.discount, 0),
  net: rows.value.reduce((s, r) => s + r.net, 0),
  custom: rows.value.filter((r) => r.customized).length,
  missing: rows.value.filter((r) => r.missingClasses.length || !r.itemCount).length,
}))

const selected = ref<StudentTuitionSummary | null>(null)
const drawer = ref(false)
function openStudent(r: StudentTuitionSummary) {
  selected.value = r
  drawer.value = true
}

const studentColumns: DataTableColumns<StudentTuitionSummary> = [
  { title: '학생', key: 'name', render: (r) => h('div', null, [h('strong', null, r.name), h('span', { class: 'muted small' }, ` ${r.grade}`)]) },
  { title: '수강 반', key: 'classes', ellipsis: { tooltip: true } },
  { title: '항목', key: 'itemCount', width: 60, align: 'center' },
  { title: '수강료', key: 'amount', align: 'right', render: (r) => won(r.amount) },
  { title: '개별 할인', key: 'discount', align: 'right', render: (r) => (r.discount ? h('span', { class: 'minus' }, `-${won(r.discount)}`) : '-') },
  { title: '월 청구 기준액', key: 'net', align: 'right', sorter: (a, b) => a.net - b.net, render: (r) => h('b', null, won(r.net)) },
  {
    title: '상태',
    key: 'flag',
    width: 130,
    render: (r) =>
      !r.itemCount
        ? h(StatusBadge, { tone: 'critical', label: '수강료 없음' })
        : r.missingClasses.length
          ? h(StatusBadge, { tone: 'warning', label: `미등록 반 ${r.missingClasses.length}` })
          : r.customized
            ? h(StatusBadge, { tone: 'info', label: '개별 설정' })
            : h(StatusBadge, { tone: 'neutral', label: '반 기본' }),
  },
]

// ---------------------------------------------------------------------
// 반 기본 수강료
// ---------------------------------------------------------------------
const settings = ref<Awaited<ReturnType<typeof getTuitionSettings>> | null>(null)
async function loadSettings() {
  settings.value = await getTuitionSettings()
}
onMounted(loadSettings)
type ClassRow = NonNullable<typeof settings.value>['classes'][number]

const editClass = ref<ClassRow | null>(null)
const editAmount = ref(0)
const applyToStudents = ref(false)
function openClass(r: ClassRow) {
  editClass.value = r
  editAmount.value = r.tuition
  applyToStudents.value = false
}
async function saveClass() {
  const r = editClass.value!
  const changed = await updateTuition(r.id, editAmount.value, applyToStudents.value)
  message.success(applyToStudents.value ? `기본 수강료를 바꾸고 학생 ${changed}명의 수강료도 함께 바꿨습니다.` : '기본 수강료를 바꿨습니다. 이후 새로 배정하는 학생부터 적용됩니다.')
  editClass.value = null
  await Promise.all([loadSettings(), loadStudents()])
}
const classColumns: DataTableColumns<ClassRow> = [
  { title: '반', key: 'name' },
  { title: '학년', key: 'grade', width: 70 },
  { title: '청구 방식', key: 'billingType', width: 90 },
  { title: '기본 수강료', key: 'tuition', align: 'right', render: (r) => won(r.tuition) },
  { title: '수강료 등록 학생', key: 'students', align: 'right', render: (r) => `${r.students}명` },
  { title: '기본값과 다른 학생', key: 'differs', align: 'right', render: (r) => (r.differs ? h('b', null, `${r.differs}명`) : '-') },
  { title: '', key: 'op', width: 70, render: (r) => h(NButton, { size: 'small', secondary: true, onClick: () => openClass(r) }, { default: () => '변경' }) },
]

async function toggle(id: string, active: boolean) {
  try {
    await toggleDiscount(id, active)
    settings.value!.discounts.find((x) => x.id === id)!.active = active
    message.success(active ? '켰습니다. 다음 월 일괄 청구부터 적용됩니다.' : '껐습니다. 이미 발행된 청구서는 그대로입니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '변경하지 못했습니다.')
  }
}

// 할인 정책 추가·수정·삭제
const discountModal = ref(false)
const discountEditing = ref<string | null>(null)
const discountForm = ref<DiscountPolicyInput>({ name: '', kind: 'MANUAL', type: 'AMOUNT', value: 10000 })
const discountSaving = ref(false)
const kindOptions = (Object.keys(DISCOUNT_KIND) as DiscountPolicy['kind'][]).map((k) => ({ label: `${DISCOUNT_KIND[k].label}${DISCOUNT_KIND[k].auto ? ' (자동)' : ''}`, value: k }))
function openDiscount(d?: DiscountPolicy) {
  discountEditing.value = d?.id ?? null
  discountForm.value = d ? { name: d.name, kind: d.kind, type: d.type, value: d.value } : { name: '', kind: 'MANUAL', type: 'AMOUNT', value: 10000 }
  discountModal.value = true
}
async function saveDiscount() {
  discountSaving.value = true
  try {
    if (discountEditing.value) await updateDiscountPolicy(discountEditing.value, discountForm.value)
    else await createDiscountPolicy(discountForm.value)
    message.success('할인 정책을 저장했습니다.')
    discountModal.value = false
    await loadSettings()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    discountSaving.value = false
  }
}
async function removeDiscount(d: DiscountPolicy) {
  try {
    await deleteDiscountPolicy(d.id)
    message.success(`${d.name}을(를) 삭제했습니다.`)
    await loadSettings()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="교육비 관리" description="학생마다 수강료·개별 할인·청구 기간을 등록합니다. 월 일괄 청구는 학생별 수강료를 기준으로 만들어집니다." />

    <NTabs v-model:value="tab" type="line" animated>
      <NTabPane name="students" tab="학생별 수강료">
        <div class="grid stats">
          <StatCard label="재원생 월 수강료" :value="totals.amount" :format="(v: number) => wonCompact(v)" unit="원" :icon="Receipt" accent="#7c74ff" :hint="`${totals.students}명`" />
          <StatCard label="개별 할인" :value="totals.discount" :format="(v: number) => wonCompact(v)" unit="원" :icon="Tag" accent="#e66767" :hint="`개별 설정 ${totals.custom}명`" />
          <StatCard label="월 청구 기준액" :value="totals.net" :format="(v: number) => wonCompact(v)" unit="원" :icon="Wallet" accent="#22d3ee" hint="자동 할인 적용 전" />
          <StatCard label="확인 필요" :value="totals.missing" unit="명" :icon="CircleAlert" accent="#fab219" hint="수강료 없음·미등록 반" />
        </div>
        <section class="card rise">
          <div class="toolbar">
            <NInput v-model:value="q" placeholder="이름·학생 번호" clearable style="max-width: 220px" @keyup.enter="loadStudents" @clear="loadStudents">
              <template #prefix><Search :size="15" /></template>
            </NInput>
            <NSelect v-model:value="grade" :options="GRADES" placeholder="학년 전체" clearable style="max-width: 140px" />
            <NCheckbox v-model:checked="onlyCustom">개별 설정·확인 필요만</NCheckbox>
          </div>
          <NDataTable
            :bordered="false"
            :loading="loading"
            :data="visible"
            :columns="studentColumns"
            :pagination="{ pageSize: 15 }"
            :row-key="(r: StudentTuitionSummary) => r.studentId"
            :row-props="(r: StudentTuitionSummary) => ({ style: 'cursor: pointer', onClick: () => openStudent(r) })"
          />
        </section>
      </NTabPane>

      <NTabPane name="classes" tab="반 기본 수강료">
        <section v-if="settings" class="card rise">
          <p class="muted small lead">반에 학생을 배정하면 이 금액으로 학생 수강료가 만들어집니다. 학생마다 금액을 바꿀 수 있고, 기본 수강료를 바꿔도 이미 등록된 학생 수강료는 그대로입니다.</p>
          <NDataTable :bordered="false" :data="settings.classes" :columns="classColumns" />
        </section>
      </NTabPane>

      <NTabPane name="discounts" tab="할인 정책">
        <section v-if="settings" class="card rise discounts">
          <div class="d-head">
            <span class="muted small">켜진 자동 할인은 월 일괄 청구 때 조건에 맞는 학생에게 적용됩니다.</span>
            <NButton size="small" type="primary" @click="openDiscount()"><template #icon><Plus :size="15" /></template>할인 정책 추가</NButton>
          </div>
          <p v-if="!settings.discounts.length" class="muted small">등록된 할인 정책이 없습니다.</p>
          <div v-for="d in settings.discounts" :key="d.id" class="discount" :class="{ off: !d.active }">
            <span class="d-icon"><component :is="d.type === 'RATE' ? Percent : Tag" :size="18" /></span>
            <div class="grow">
              <div class="d-title">
                <strong>{{ d.name }}</strong>
                <StatusBadge :tone="DISCOUNT_KIND[d.kind].auto ? 'info' : 'neutral'" :label="DISCOUNT_KIND[d.kind].label" />
              </div>
              <div class="muted small">
                {{ d.type === 'RATE' ? `${d.value}% 할인` : `${won(d.value)} 할인` }} · {{ DISCOUNT_KIND[d.kind].rule }}<template v-if="DISCOUNT_KIND[d.kind].auto"> · 이번 달 {{ d.appliedCount }}명 적용</template>
              </div>
            </div>
            <NButton quaternary size="small" title="수정" @click="openDiscount(d)"><Pencil :size="15" /></NButton>
            <NPopconfirm @positive-click="removeDiscount(d)">
              <template #trigger><NButton quaternary size="small" title="삭제"><Trash2 :size="15" /></NButton></template>
              {{ d.name }}을(를) 삭제할까요? 이미 발행된 청구서의 할인은 그대로 남습니다.
            </NPopconfirm>
            <NSwitch :value="d.active" @update:value="(v: boolean) => toggle(d.id, v)" />
          </div>
          <p class="muted small note">자동 할인은 학생 수강료(개별 할인 반영 후)에 추가로 적용되며 항목 금액을 넘지 않습니다. 임의 할인은 자동 적용되지 않고, 학생별 수강료에서 개별 할인을 정할 때 "할인 정책에서 선택"으로 고를 수 있습니다.</p>
        </section>
      </NTabPane>
    </NTabs>

    <NModal v-model:show="discountModal" preset="card" :title="discountEditing ? '할인 정책 수정' : '할인 정책 추가'" style="max-width: 440px">
      <NForm label-placement="top">
        <NFormItem label="이름"><NInput v-model:value="discountForm.name" placeholder="예: 형제 할인, 신규 등록 이벤트" :maxlength="50" /></NFormItem>
        <NFormItem label="종류"><NSelect v-model:value="discountForm.kind" :options="kindOptions" /></NFormItem>
        <p class="muted small kind-rule">{{ DISCOUNT_KIND[discountForm.kind].rule }}</p>
        <NFormItem label="할인 방식">
          <NRadioGroup v-model:value="discountForm.type">
            <NRadioButton value="AMOUNT">정액 (원)</NRadioButton>
            <NRadioButton value="RATE">정률 (%)</NRadioButton>
          </NRadioGroup>
        </NFormItem>
        <NFormItem :label="discountForm.type === 'RATE' ? '할인율' : '할인 금액'">
          <NInputNumber v-model:value="discountForm.value" :min="1" :max="discountForm.type === 'RATE' ? 100 : undefined" :step="discountForm.type === 'RATE' ? 1 : 10000" style="width: 100%">
            <template #suffix>{{ discountForm.type === 'RATE' ? '%' : '원' }}</template>
          </NInputNumber>
        </NFormItem>
      </NForm>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="discountModal = false">취소</NButton>
          <NButton type="primary" :loading="discountSaving" @click="saveDiscount">저장</NButton>
        </div>
      </template>
    </NModal>

    <NDrawer v-model:show="drawer" :width="560" placement="right" @after-leave="loadStudents">
      <NDrawerContent v-if="selected" closable>
        <template #header>
          <div class="drawer-head">
            <span>{{ selected.name }} <span class="muted small">{{ selected.grade }}</span> 수강료</span>
            <NButton v-if="!REAL" text @click="router.push(`/students/${selected.studentId}`)"><ArrowUpRight :size="16" /> 학생 상세</NButton>
          </div>
        </template>
        <StudentTuitionPanel :student-id="selected.studentId" />
      </NDrawerContent>
    </NDrawer>

    <NModal :show="!!editClass" preset="card" title="반 기본 수강료 변경" style="max-width: 420px" @update:show="(v: boolean) => !v && (editClass = null)">
      <template v-if="editClass">
        <p class="muted small">{{ editClass.name }} · 현재 {{ won(editClass.tuition) }}</p>
        <NInputNumber v-model:value="editAmount" :step="10000" :min="0" style="width: 100%"><template #suffix>원</template></NInputNumber>
        <NCheckbox v-model:checked="applyToStudents" class="apply">
          기본값({{ won(editClass.tuition) }})을 그대로 쓰는 학생 수강료도 함께 변경
          <span class="muted small">(학생별로 따로 정한 금액은 바뀌지 않음)</span>
        </NCheckbox>
      </template>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="editClass = null">취소</NButton>
          <NButton type="primary" @click="saveClass">저장</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.stats {
  grid-template-columns: repeat(4, minmax(0, 1fr));
  margin: 14px 0 18px;
}
.toolbar {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.lead {
  margin: 0 0 12px;
}
.discounts {
  max-width: 720px;
  margin-top: 14px;
}
.discount {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px;
  border-radius: 14px;
  border: 1px solid var(--border);
  margin-top: 10px;
  transition: opacity 0.2s;
}
.d-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.d-title {
  display: flex;
  align-items: center;
  gap: 8px;
}
.kind-rule {
  margin: -14px 0 12px;
}
.discount.off {
  opacity: 0.55;
}
.d-icon {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: grid;
  place-items: center;
  background: color-mix(in srgb, var(--brand) 16%, transparent);
  color: var(--brand);
}
.grow {
  flex: 1;
}
.small {
  font-size: 12.5px;
}
.note {
  margin-top: 14px;
}
.drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}
.apply {
  margin-top: 12px;
}
:deep(.minus) {
  color: var(--critical-text);
}
@media (max-width: 1000px) {
  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
