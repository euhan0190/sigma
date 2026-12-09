<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import VueApexCharts from '@/components/apex'
import { NButton, NDatePicker, NDrawer, NDrawerContent, NForm, NFormItem, NInput, NSelect, useDialog, useMessage } from 'naive-ui'
import { ArrowUpRight, CalendarDays, Eye, GripVertical, Pencil, Phone, Plus, Trash2, UserPlus } from '@lucide/vue'
import StudentFormDrawer from '@/views/academy/students/StudentFormDrawer.vue'
import PageHeader from '@/components/PageHeader.vue'
import ChartCard from '@/components/ChartCard.vue'
import { createLead, deleteLead, getLeadPhone, listLeads, moveLead, updateLead, type StudentPrefill } from '@/api/academy'
import type { Lead, LeadStatus } from '@/api/types'
import { useChartBase } from '@/composables/useChart'
import { LEAD_STATUS, GRADES, INTEREST_SUBJECTS, LEAD_SOURCES } from '@/utils/labels'
import { dayjs, maskPhone, percent } from '@/utils/format'

type Row = Lead & { assignee: string }
const message = useMessage()
const leads = ref<Row[]>([])
const COLUMNS: LeadStatus[] = ['NEW', 'SCHEDULED', 'CONSULTED', 'CONVERTED', 'LOST']
const COLUMN_TINT: Record<LeadStatus, string> = { NEW: '#7c74ff', SCHEDULED: '#fab219', CONSULTED: '#ec835a', CONVERTED: '#0ca30c', LOST: '#7f88a3' }

async function load() {
  leads.value = await listLeads()
}
onMounted(load)

const stageOptions = COLUMNS.map((c) => ({ label: LEAD_STATUS[c].label, value: c }))
const byStatus = computed(() => Object.fromEntries(COLUMNS.map((c) => [c, leads.value.filter((l) => l.status === c)])) as Record<LeadStatus, Row[]>)

// 드래그로 단계 이동 (키보드 사용자는 카드의 단계 선택으로 이동)
const dragging = ref<string | null>(null)
const over = ref<LeadStatus | null>(null)
async function drop(status: LeadStatus) {
  const id = dragging.value
  dragging.value = null
  over.value = null
  if (!id) return
  const lead = leads.value.find((l) => l.id === id)
  if (!lead || lead.status === status) return
  await changeStatus(lead, status)
}
async function changeStatus(lead: Row, status: LeadStatus) {
  if (lead.status === status) return
  // 등록 전환은 실제 학생 등록으로 한다 (등록하면 문의가 '등록 전환'되고 학생과 연결됨)
  if (status === 'CONVERTED' && !lead.convertedStudentId) return openRegister(lead)
  lead.status = status
  await moveLead(lead.id, status)
}

// 상담 문의 삭제
const dialog = useDialog()
function confirmDelete(lead: Row) {
  dialog.warning({
    title: '상담 문의 삭제',
    content: lead.convertedStudentId
      ? `${lead.studentName} 문의를 상담 목록에서 뺄까요? 이미 등록한 학생이라 학생 관리에서는 그대로 조회되고, 상담 기록도 남습니다.`
      : `${lead.studentName} 상담 문의를 삭제할까요? 이 문의의 상담 기록도 함께 지워지며 되돌릴 수 없습니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteLead(lead.id)
        leads.value = leads.value.filter((l) => l.id !== lead.id)
        message.success(lead.convertedStudentId ? '상담 목록에서 뺐습니다. 학생은 학생 관리에서 볼 수 있습니다.' : '상담 문의를 삭제했습니다.')
      } catch (e) {
        message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
      }
    },
  })
}

// 상담 문의 → 학생 등록
const router = useRouter()
const registerShow = ref(false)
const prefill = ref<StudentPrefill | null>(null)
function openRegister(lead: Row) {
  prefill.value = {
    leadId: lead.id,
    name: lead.studentName,
    grade: lead.grade,
    schoolName: lead.school,
    guardianName: lead.guardianName,
    phoneMasked: maskPhone(lead.phone),
    memo: [lead.interest && `관심 과목: ${lead.interest}`, lead.source && `유입: ${lead.source}`, lead.memo].filter(Boolean).join(' · '),
  }
  registerShow.value = true
}
function registered(studentId: string) {
  message.success('상담 문의를 등록 전환했습니다. 학생 관리로 이동합니다.')
  router.push(`/students/${studentId}`)
}

// 전환 퍼널 (단계 순서가 있으므로 단일 색 막대)
const { base, colors } = useChartBase()
const funnel = computed(() => {
  const total = leads.value.length
  const scheduled = leads.value.filter((l) => l.status !== 'NEW').length
  const consulted = leads.value.filter((l) => ['CONSULTED', 'CONVERTED', 'LOST'].includes(l.status)).length
  const converted = leads.value.filter((l) => l.status === 'CONVERTED').length
  return [
    { stage: '문의', count: total },
    { stage: '상담 예약', count: scheduled },
    { stage: '상담 완료', count: consulted },
    { stage: '등록', count: converted },
  ]
})
const funnelOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 220 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { horizontal: true, borderRadius: 4, borderRadiusApplication: 'end', barHeight: '58%', distributed: false } },
    dataLabels: { enabled: true, formatter: (v: number) => `${v}명`, style: { fontSize: '12px', fontWeight: 700 }, offsetX: 8 },
    xaxis: { categories: funnel.value.map((f) => f.stage) },
    grid: { xaxis: { lines: { show: true } }, yaxis: { lines: { show: false } } },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)
const conversion = computed(() => (funnel.value[0]!.count ? (funnel.value[3]!.count / funnel.value[0]!.count) * 100 : 0))

// 연락처 원문 보기 (목록은 가려서 보여 주고, 누르면 원문을 불러온다 — 서버는 조회 기록을 남긴다)
const phones = ref<Record<string, string>>({})
async function revealPhone(lead: Row) {
  try {
    phones.value = { ...phones.value, [lead.id]: await getLeadPhone(lead.id) }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '연락처를 불러오지 못했습니다.')
  }
}
const shownPhone = (l: Row) => phones.value[l.id] ?? maskPhone(l.phone)

// 신규 문의 등록 (FR-AC-020) · 문의 수정 (같은 폼, editId가 있으면 수정)
const drawer = ref(false)
const editId = ref<string | null>(null)
const EMPTY = { studentName: '', guardianName: '', phone: '', school: '', grade: '중1', interest: '수학', source: '네이버 블로그', at: null as number | null, memo: '' }
const form = ref({ ...EMPTY })
function openNew() {
  editId.value = null
  form.value = { ...EMPTY }
  drawer.value = true
}
async function openEdit(lead: Row) {
  let phone = phones.value[lead.id]
  if (!phone) {
    try {
      phone = await getLeadPhone(lead.id)
      phones.value = { ...phones.value, [lead.id]: phone }
    } catch {
      phone = '' // 개인정보 조회 권한이 없으면 연락처를 다시 입력해야 저장할 수 있다
    }
  }
  editId.value = lead.id
  form.value = {
    studentName: lead.studentName,
    guardianName: lead.guardianName ?? '',
    phone,
    school: lead.school ?? '',
    grade: lead.grade || '중1',
    interest: lead.interest || '수학',
    source: lead.source || '네이버 블로그',
    at: lead.scheduledAt ? new Date(lead.scheduledAt).getTime() : null,
    memo: lead.memo ?? '',
  }
  drawer.value = true
}
async function save() {
  if (!form.value.studentName || !form.value.phone) return message.warning('학생 이름과 연락처는 필수입니다.')
  const f = form.value
  const input = {
    studentName: f.studentName,
    guardianName: f.guardianName,
    phone: f.phone.trim(),
    school: f.school,
    grade: f.grade,
    interest: f.interest,
    source: f.source,
    scheduledAt: f.at ? new Date(f.at).toISOString() : null,
    assigneeId: editId.value ? (leads.value.find((l) => l.id === editId.value)?.assigneeId ?? '') : 'm-manager',
    memo: f.memo,
  }
  try {
    if (editId.value) {
      await updateLead(editId.value, input)
      phones.value = { ...phones.value, [editId.value]: input.phone }
      message.success('상담 문의를 수정했습니다.')
    } else {
      await createLead(input)
      message.success('상담 문의를 등록했습니다.')
    }
  } catch (e) {
    return message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  }
  drawer.value = false
  load()
}
</script>

<template>
  <div class="page">
    <PageHeader title="상담·입학 관리" description="문의부터 등록까지 단계별로 관리합니다. 카드를 끌어 단계를 옮기세요.">
      <NButton type="primary" @click="openNew"><template #icon><Plus :size="16" /></template>신규 문의</NButton>
    </PageHeader>

    <div class="grid grid-3 top">
      <ChartCard class="span-2" title="입학 전환 퍼널" :subtitle="`문의 대비 등록 전환율 ${percent(conversion)}`" :table="[['단계', '인원'], ...funnel.map((f) => [f.stage, f.count])]">
        <VueApexCharts type="bar" height="220" :options="funnelOptions" :series="[{ name: '인원', data: funnel.map((f) => f.count) }]" />
      </ChartCard>
      <section class="card rise today">
        <h3 class="card-title">오늘 상담 일정</h3>
        <div v-for="l in leads.filter((x) => x.status === 'SCHEDULED' && dayjs(x.scheduledAt).isSame(dayjs(), 'day'))" :key="l.id" class="list-row">
          <div class="time-chip">{{ dayjs(l.scheduledAt).format('HH:mm') }}</div>
          <div>
            <strong>{{ l.studentName }}</strong> <span class="muted small">{{ l.grade }} · {{ l.interest }}</span>
            <div class="muted small">{{ l.guardianName }} · <a v-if="phones[l.id]" :href="`tel:${phones[l.id]}`">{{ phones[l.id] }}</a><a v-else class="reveal" @click="revealPhone(l)">{{ maskPhone(l.phone) }} 보기</a></div>
          </div>
        </div>
        <p v-if="!leads.some((x) => x.status === 'SCHEDULED' && dayjs(x.scheduledAt).isSame(dayjs(), 'day'))" class="muted">오늘 예약된 상담이 없습니다.</p>
      </section>
    </div>

    <div class="board">
      <section
        v-for="col in COLUMNS"
        :key="col"
        class="column"
        :class="{ over: over === col }"
        @dragover.prevent="over = col"
        @dragleave="over = null"
        @drop="drop(col)"
      >
        <header :style="{ '--tint': COLUMN_TINT[col] }">
          <span class="dot" :style="{ background: COLUMN_TINT[col] }" />
          <strong>{{ LEAD_STATUS[col].label }}</strong>
          <span class="cnt">{{ byStatus[col]?.length ?? 0 }}</span>
        </header>
        <TransitionGroup name="card" tag="div" class="cards">
          <article v-for="l in byStatus[col]" :key="l.id" class="lead" draggable="true" @dragstart="dragging = l.id" @dragend="dragging = null">
            <div class="between">
              <strong>{{ l.studentName }}</strong>
              <span class="card-tools">
                <NButton size="tiny" quaternary circle title="수정" aria-label="상담 문의 수정" @click="openEdit(l)"><template #icon><Pencil :size="13" /></template></NButton>
                <NButton size="tiny" quaternary circle type="error" title="삭제" aria-label="상담 문의 삭제" @click="confirmDelete(l)"><template #icon><Trash2 :size="13" /></template></NButton>
                <GripVertical :size="14" class="muted grip" />
              </span>
            </div>
            <div class="muted small">{{ l.grade }} · {{ l.school }}</div>
            <div class="chips">
              <span class="chip">{{ l.interest }}</span>
              <span class="chip ghost">{{ l.source }}</span>
            </div>
            <div v-if="l.scheduledAt" class="small sched"><CalendarDays :size="12" /> {{ dayjs(l.scheduledAt).format('M/D (dd) HH:mm') }}</div>
            <div v-if="l.status === 'CONVERTED'" class="convert">
              <NButton v-if="l.convertedStudentId" size="tiny" secondary type="success" @click="router.push(`/students/${l.convertedStudentId}`)"><template #icon><ArrowUpRight :size="13" /></template>학생 보기</NButton>
              <NButton v-else size="tiny" type="primary" @click="openRegister(l)"><template #icon><UserPlus :size="13" /></template>학생 등록</NButton>
            </div>
            <div class="foot">
              <span class="muted small phone">
                <Phone :size="11" />
                <a v-if="phones[l.id]" :href="`tel:${phones[l.id]}`" class="full">{{ shownPhone(l) }}</a>
                <template v-else>{{ shownPhone(l) }}<button type="button" class="reveal" title="전화번호 보기" aria-label="전화번호 보기" @click="revealPhone(l)"><Eye :size="12" /></button></template>
              </span>
              <NSelect size="tiny" :value="l.status" :options="stageOptions" :consistent-menu-width="false" style="width: 96px" aria-label="단계 변경" @update:value="(v: LeadStatus) => changeStatus(l, v)" />
            </div>
          </article>
        </TransitionGroup>
      </section>
    </div>

    <NDrawer v-model:show="drawer" :width="460">
      <NDrawerContent :title="editId ? '상담 문의 수정' : '신규 상담 문의'" closable>
        <NForm label-placement="top">
          <div class="two">
            <NFormItem label="학생 이름" required><NInput v-model:value="form.studentName" /></NFormItem>
            <NFormItem label="학년"><NSelect v-model:value="form.grade" :options="GRADES" /></NFormItem>
            <NFormItem label="보호자 이름"><NInput v-model:value="form.guardianName" /></NFormItem>
            <NFormItem label="연락처" required><NInput v-model:value="form.phone" placeholder="010-0000-0000" /></NFormItem>
            <NFormItem label="학교"><NInput v-model:value="form.school" /></NFormItem>
            <NFormItem label="관심 과목"><NSelect v-model:value="form.interest" :options="INTEREST_SUBJECTS" /></NFormItem>
          </div>
          <NFormItem label="유입 경로"><NSelect v-model:value="form.source" :options="LEAD_SOURCES" /></NFormItem>
          <NFormItem label="상담 예약 일시 (선택)"><NDatePicker v-model:value="form.at" type="datetime" clearable style="width: 100%" /></NFormItem>
          <NFormItem label="메모"><NInput v-model:value="form.memo" type="textarea" /></NFormItem>
        </NForm>
        <template #footer>
          <NButton @click="drawer = false">취소</NButton>
          <NButton type="primary" style="margin-left: 8px" @click="save"><template #icon><Pencil v-if="editId" :size="16" /><UserPlus v-else :size="16" /></template>{{ editId ? '저장' : '등록' }}</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>
    <StudentFormDrawer v-model:show="registerShow" :prefill="prefill" @created="registered" />
  </div>
</template>

<style scoped>
.convert {
  margin-top: 8px;
}
.top {
  margin-bottom: 18px;
}
.today {
  max-height: 300px;
  overflow: auto;
}
.time-chip {
  padding: 6px 10px;
  border-radius: 10px;
  background: var(--brand-grad);
  color: #fff;
  font-weight: 700;
  font-size: 12.5px;
}
.board {
  display: grid;
  grid-template-columns: repeat(5, minmax(220px, 1fr));
  gap: 14px;
  overflow-x: auto;
  padding-bottom: 8px;
}
.column {
  background: color-mix(in srgb, var(--surface) 55%, transparent);
  border: 1px solid var(--border);
  border-radius: 18px;
  padding: 12px;
  min-height: 420px;
  transition:
    border-color 0.2s,
    background 0.2s;
}
.column.over {
  border-color: var(--brand);
  background: color-mix(in srgb, var(--brand) 8%, var(--surface));
}
.column header {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 6px 12px;
}
.cnt {
  margin-left: auto;
  font-size: 12px;
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--surface-2);
}
.cards {
  display: grid;
  gap: 10px;
}
.lead {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 12px;
  cursor: grab;
  transition:
    transform 0.2s,
    box-shadow 0.2s;
}
.lead:hover {
  transform: translateY(-2px);
  box-shadow: var(--glow);
}
.lead:active {
  cursor: grabbing;
}
.small {
  font-size: 12px;
}
.chips {
  display: flex;
  gap: 4px;
  margin: 8px 0 6px;
  flex-wrap: wrap;
}
.chip {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--brand) 16%, transparent);
  color: var(--text-1);
}
.chip.ghost {
  background: var(--surface-2);
  color: var(--text-2);
}
.sched {
  display: flex;
  align-items: center;
  gap: 4px;
  color: var(--warning);
  font-weight: 600;
}
.foot {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 8px;
}
.foot span {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.reveal {
  border: none;
  background: none;
  padding: 0 2px;
  color: var(--brand);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
}
a.reveal,
.phone .full {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
}
.two {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 12px;
}
.card-move,
.card-enter-active,
.card-leave-active {
  transition: all 0.3s ease;
}
.card-enter-from,
.card-leave-to {
  opacity: 0;
  transform: scale(0.95);
}
.grip {
  cursor: grab;
}
.card-tools {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.card-tools :deep(.n-button) {
  opacity: 0;
  transition: opacity 0.15s;
}
.lead:hover .card-tools :deep(.n-button),
.card-tools :deep(.n-button:focus-visible) {
  opacity: 1;
}
@media (hover: none) {
  .card-tools :deep(.n-button) {
    opacity: 1;
  }
}
</style>
