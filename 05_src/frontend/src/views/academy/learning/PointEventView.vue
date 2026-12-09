<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import {
  NButton,
  NCheckbox,
  NDataTable,
  NDatePicker,
  NDrawer,
  NDrawerContent,
  NEmpty,
  NInput,
  NInputNumber,
  NModal,
  NPopconfirm,
  NRadioButton,
  NRadioGroup,
  NSelect,
  NSwitch,
  NTabPane,
  NTabs,
  useMessage,
  type DataTableColumns,
} from 'naive-ui'
import { CalendarDays, Download, Gift, Pencil, Plus, Sparkles, Trash2, Users } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { listClassGroups, listStudents, type StudentRow } from '@/api/academy'
import {
  ASSIGNMENT_CODES,
  ATTENDANCE_CODES,
  KIND_LABEL,
  createPointEvent,
  defaultPointRules,
  deletePointEvent,
  deletePointGrant,
  getPointDaily,
  getPointEvent,
  getPointReport,
  getPointStudent,
  grantPoints,
  listPointEvents,
  updatePointEvent,
  type PointDaily,
  type PointDayRow,
  type PointDayStudentRow,
  type PointEventRow,
  type PointEventSave,
  type PointKind,
  type PointReport,
  type PointReportRow,
  type PointReward,
  type PointRule,
  type PointStudentDetail,
} from '@/api/pointEvents'
import { dayjs } from '@/utils/format'

/**
 * 학습 관리 > 이벤트관리 — 포인트 이벤트 (예: 크리스마스 선물)
 *  - 이벤트명·기간·대상자(전체 또는 반별로 조회해 선택)·출결화면 표기(하원 시 현재 포인트, 기본 미체크)
 *  - 포인트 기준(출결·과제·특별, 추가·수정 가능)과 포인트 구간별 선물
 *  - 리포트(학생별 포인트), 일별 적립현황, 특별 포인트 부여
 */
const message = useMessage()
const events = ref<PointEventRow[]>([])
const selectedId = ref<string | null>(null)
const tab = ref<'report' | 'daily'>('report')
const students = ref<StudentRow[]>([])
const classOptions = ref<{ label: string; value: string }[]>([])

async function loadEvents() {
  events.value = await listPointEvents()
  if (!events.value.some((e) => e.id === selectedId.value)) selectedId.value = events.value[0]?.id ?? null
}
onMounted(async () => {
  await loadEvents().catch((e) => message.error(e instanceof Error ? e.message : '이벤트를 불러오지 못했습니다.'))
  students.value = await listStudents({ status: 'ENROLLED' }).catch(() => [])
  classOptions.value = (await listClassGroups().catch(() => []))
    .filter((c) => c.status === 'ACTIVE')
    .map((c) => ({ label: c.name, value: c.name }))
})
const selected = computed(() => events.value.find((e) => e.id === selectedId.value) ?? null)
function stateOf(e: PointEventRow) {
  const today = dayjs().format('YYYY-MM-DD')
  if (today < e.startDate) return { tone: 'info' as const, label: '예정' }
  if (today > e.endDate) return { tone: 'neutral' as const, label: '종료' }
  return { tone: 'good' as const, label: '진행 중' }
}
const period = (e: { startDate: string; endDate: string }) => `${dayjs(e.startDate).format('YYYY.MM.DD')} ~ ${dayjs(e.endDate).format('YYYY.MM.DD')}`

// ---------------------------------------------------------------- 리포트
const report = ref<PointReport | null>(null)
const daily = ref<PointDaily | null>(null)
const search = ref('')
const checked = ref<string[]>([])
async function loadReport() {
  report.value = null
  daily.value = null
  checked.value = []
  if (!selectedId.value) return
  const id = selectedId.value
  try {
    const [r, d] = await Promise.all([getPointReport(id), getPointDaily(id)])
    if (id !== selectedId.value) return
    report.value = r
    daily.value = d
  } catch (e) {
    message.error(e instanceof Error ? e.message : '리포트를 불러오지 못했습니다.')
  }
}
watch(selectedId, loadReport)
const reportRows = computed(() => {
  const q = search.value.trim()
  const rows = report.value?.students ?? []
  return q ? rows.filter((r) => r.name.includes(q) || r.studentNo.includes(q) || (r.classNames ?? '').includes(q)) : rows
})
const summary = computed(() => {
  const rows = report.value?.students ?? []
  const total = rows.reduce((s, r) => s + r.total, 0)
  return {
    count: rows.length,
    avg: rows.length ? Math.round(total / rows.length) : 0,
    max: rows.reduce((m, r) => Math.max(m, r.total), 0),
    gifted: rows.filter((r) => r.gift).length,
  }
})
const reportColumns: DataTableColumns<PointReportRow> = [
  { type: 'selection' },
  { title: '순위', key: 'rank', width: 60, render: (_r, i) => i + 1 },
  { title: '번호', key: 'studentNo', width: 70 },
  { title: '이름', key: 'name', width: 90, render: (r) => h('a', { class: 'link', onClick: () => openStudent(r.studentId) }, r.name) },
  { title: '학년', key: 'grade', width: 70, render: (r) => r.grade ?? '-' },
  { title: '반', key: 'classNames', ellipsis: { tooltip: true }, render: (r) => r.classNames ?? '-' },
  { title: '출결', key: 'attendancePoints', width: 70, align: 'right' },
  { title: '과제', key: 'assignmentPoints', width: 70, align: 'right' },
  { title: '특별', key: 'specialPoints', width: 70, align: 'right' },
  { title: '합계', key: 'total', width: 80, align: 'right', sorter: (a, b) => a.total - b.total, render: (r) => h('b', r.total.toLocaleString()) },
  { title: '선물', key: 'gift', width: 140, render: (r) => r.gift ?? '-' },
  {
    title: '다음 선물까지',
    key: 'next',
    width: 160,
    render: (r) => (r.nextGift && r.nextPoints != null ? `${(r.nextPoints - r.total).toLocaleString()}P → ${r.nextGift}` : '-'),
  },
]
function downloadCsv() {
  if (!report.value) return
  const head = ['순위', '번호', '이름', '학년', '반', '출결', '과제', '특별', '합계', '선물']
  const lines = report.value.students.map((r, i) =>
    [i + 1, r.studentNo, r.name, r.grade ?? '', r.classNames ?? '', r.attendancePoints, r.assignmentPoints, r.specialPoints, r.total, r.gift ?? ''].map((v) => `"${String(v).replace(/"/g, '""')}"`).join(','),
  )
  const blob = new Blob(['﻿' + [head.join(','), ...lines].join('\r\n')], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = `${report.value.name}_포인트_${dayjs().format('YYYYMMDD')}.csv`
  a.click()
  URL.revokeObjectURL(a.href)
}

// ---------------------------------------------------------------- 일별 적립현황
const openDay = ref<string | null>(null)
const dayColumns: DataTableColumns<PointDayRow> = [
  { title: '날짜', key: 'day', width: 130, render: (r) => h('a', { class: 'link', onClick: () => (openDay.value = r.day) }, dayjs(r.day).format('M월 D일 (dd)')) },
  { title: '적립 학생', key: 'students', width: 90, align: 'right', render: (r) => `${r.students}명` },
  { title: '출결', key: 'attendancePoints', align: 'right' },
  { title: '과제', key: 'assignmentPoints', align: 'right' },
  { title: '특별', key: 'specialPoints', align: 'right' },
  { title: '합계', key: 'total', align: 'right', render: (r) => h('b', r.total.toLocaleString()) },
]
const dayStudentColumns: DataTableColumns<PointDayStudentRow> = [
  { title: '번호', key: 'studentNo', width: 70 },
  { title: '이름', key: 'name', render: (r) => h('a', { class: 'link', onClick: () => openStudent(r.studentId) }, r.name) },
  { title: '출결', key: 'attendancePoints', width: 64, align: 'right' },
  { title: '과제', key: 'assignmentPoints', width: 64, align: 'right' },
  { title: '특별', key: 'specialPoints', width: 64, align: 'right' },
  { title: '합계', key: 'total', width: 70, align: 'right', render: (r) => h('b', r.total) },
]
const dayStudents = computed(() => (openDay.value ? daily.value?.students[openDay.value] ?? [] : []))

// ---------------------------------------------------------------- 학생 상세
const student = ref<PointStudentDetail | null>(null)
async function openStudent(studentId: string) {
  if (!selectedId.value) return
  try {
    student.value = await getPointStudent(selectedId.value, studentId)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '내역을 불러오지 못했습니다.')
  }
}
async function removeGrant(grantId: string) {
  if (!selectedId.value || !student.value) return
  try {
    await deletePointGrant(selectedId.value, grantId)
    message.success('특별 포인트를 취소했습니다.')
    await openStudent(student.value.studentId)
    loadReport()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '취소하지 못했습니다.')
  }
}

// ---------------------------------------------------------------- 특별 포인트 부여
const specialRules = ref<PointRule[]>([])
const grantModal = ref(false)
const grantForm = ref<{ studentIds: string[]; ruleId: string | null; points: number | null; reason: string }>({ studentIds: [], ruleId: null, points: 5, reason: '' })
const targetOptions = computed(() => (report.value?.students ?? []).map((s) => ({ label: `${s.name} (${s.studentNo})${s.classNames ? ` · ${s.classNames}` : ''}`, value: s.studentId })))
async function openGrant(studentIds: string[]) {
  if (!selectedId.value) return
  const detail = await getPointEvent(selectedId.value)
  specialRules.value = detail.rules.filter((r) => r.kind === 'SPECIAL')
  const first = specialRules.value[0]
  grantForm.value = { studentIds, ruleId: first?.id ?? null, points: first?.points ?? 5, reason: '' }
  grantModal.value = true
}
watch(
  () => grantForm.value.ruleId,
  (id) => {
    const r = specialRules.value.find((x) => x.id === id)
    if (r) grantForm.value.points = r.points
  },
)
async function saveGrant() {
  const f = grantForm.value
  if (!selectedId.value) return
  if (!f.studentIds.length) return message.warning('포인트를 줄 학생을 고르세요.')
  if (f.points == null) return message.warning('포인트를 입력하세요.')
  if (!f.ruleId && !f.reason.trim()) return message.warning('부여 사유를 입력하세요.')
  try {
    const r = await grantPoints(selectedId.value, { studentIds: f.studentIds, ruleId: f.ruleId, points: f.points, reason: f.reason.trim() || null })
    message.success(`학생 ${r.granted}명에게 ${f.points}P를 부여했습니다.`)
    grantModal.value = false
    checked.value = []
    loadReport()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '부여하지 못했습니다.')
  }
}

// ---------------------------------------------------------------- 이벤트 등록·수정
const editor = ref(false)
const editingId = ref<string | null>(null)
const saving = ref(false)
type Form = Omit<PointEventSave, 'startDate' | 'endDate'> & { range: [number, number] }
const form = ref<Form>(blankForm())
function blankForm(): Form {
  return {
    name: '',
    range: [dayjs().startOf('day').valueOf(), dayjs().add(1, 'month').startOf('day').valueOf()],
    target: 'ALL',
    showOnCheckout: false,
    showOnKiosk: false,
    memo: '',
    studentIds: [],
    rules: [],
    rewards: [],
  }
}
async function openCreate() {
  editingId.value = null
  form.value = blankForm()
  form.value.rules = await defaultPointRules().catch(() => [])
  form.value.rewards = [
    { minPoints: 100, maxPoints: 199, gift: '' },
    { minPoints: 200, maxPoints: null, gift: '' },
  ]
  classFilter.value = null
  editor.value = true
}
async function openEdit() {
  if (!selectedId.value) return
  const d = await getPointEvent(selectedId.value)
  editingId.value = d.id
  form.value = {
    name: d.name,
    range: [dayjs(d.startDate).valueOf(), dayjs(d.endDate).valueOf()],
    target: d.target,
    showOnCheckout: d.showOnCheckout,
    showOnKiosk: d.showOnKiosk,
    memo: d.memo ?? '',
    studentIds: [...d.studentIds],
    rules: d.rules.map((r) => ({ ...r })),
    rewards: d.rewards.map((r) => ({ ...r })),
  }
  classFilter.value = null
  editor.value = true
}
// 대상자: 반을 고르면 그 반 학생만 보인다
const classFilter = ref<string | null>(null)
const studentQuery = ref('')
const visibleStudents = computed(() => {
  const q = studentQuery.value.trim()
  return students.value.filter((s) => (!classFilter.value || s.classNames.includes(classFilter.value)) && (!q || s.name.includes(q) || s.studentNo.includes(q)))
})
const allVisibleChecked = computed(() => visibleStudents.value.length > 0 && visibleStudents.value.every((s) => form.value.studentIds.includes(s.id)))
function toggleVisible(on: boolean) {
  const ids = visibleStudents.value.map((s) => s.id)
  form.value.studentIds = on ? [...new Set([...form.value.studentIds, ...ids])] : form.value.studentIds.filter((id) => !ids.includes(id))
}
function toggleStudent(id: string, on: boolean) {
  form.value.studentIds = on ? [...form.value.studentIds, id] : form.value.studentIds.filter((x) => x !== id)
}
// 포인트 기준
// 출결 포인트는 등원 / 본수업 출결 / 클리닉 출결 세 묶음으로 따로 관리한다 (lessonKind)
type RuleGroup = { key: string; kind: PointKind; lessonKind: 'LESSON' | 'CLINIC' | null; title: string; hint: string; prefix: string }
const RULE_GROUPS: RuleGroup[] = [
  { key: 'STAY', kind: 'ATTENDANCE', lessonKind: null, title: '출결 포인트 — 시간(분)', prefix: '', hint: '그날 첫 등원 ~ 마지막 하원 사이 분 × 1분당 포인트 (하루 1번). 최대 포인트를 넘지 않고, 등원·하원 중 하나만 있으면 최소 포인트를 줍니다' },
  { key: 'CHECKIN', kind: 'ATTENDANCE', lessonKind: null, title: '출결 포인트 — 등원', prefix: '', hint: '키패드로 등원한 날 하루 1회 (반·수업이 없어도 쌓임). 그날 기준이 있는 수업 출결이 있으면 등원 점수 대신 수업 출결로 계산합니다' },
  { key: 'LESSON', kind: 'ATTENDANCE', lessonKind: 'LESSON', title: '출결 포인트 — 본수업', prefix: '본수업 ', hint: '기간 본수업(반 수업 포함)의 출결 상태마다 점수를 줍니다' },
  { key: 'CLINIC', kind: 'ATTENDANCE', lessonKind: 'CLINIC', title: '출결 포인트 — 클리닉', prefix: '클리닉 ', hint: '기간 클리닉의 출결 상태마다 점수를 줍니다' },
  { key: 'ASSIGNMENT', kind: 'ASSIGNMENT', lessonKind: null, title: KIND_LABEL.ASSIGNMENT, prefix: '', hint: '기간 안에 제출한 과제·AI 학습지 1건마다 점수를 줍니다' },
  { key: 'SPECIAL', kind: 'SPECIAL', lessonKind: null, title: KIND_LABEL.SPECIAL, prefix: '', hint: '선생님이 리포트에서 학생을 골라 직접 부여하는 항목입니다 (기본 점수, 부여할 때 바꿀 수 있음)' },
]
function groupOf(r: PointRule): string {
  if (r.kind !== 'ATTENDANCE') return r.kind
  if (r.code === 'CHECKIN') return 'CHECKIN'
  if (r.code === 'STAY_MINUTES') return 'STAY'
  return r.lessonKind === 'CLINIC' ? 'CLINIC' : 'LESSON'
}
const rulesOf = (g: RuleGroup) => form.value.rules.filter((r) => groupOf(r) === g.key)
function codeOptions(g: RuleGroup) {
  if (g.key === 'CHECKIN') return ATTENDANCE_CODES.filter((c) => c.value === 'CHECKIN')
  if (g.key === 'STAY') return ATTENDANCE_CODES.filter((c) => c.value === 'STAY_MINUTES')
  if (g.kind === 'ATTENDANCE') return ATTENDANCE_CODES.filter((c) => c.value !== 'CHECKIN' && c.value !== 'STAY_MINUTES')
  return ASSIGNMENT_CODES
}
const codeLabel = (g: RuleGroup, code: string | null | undefined) => {
  const c = codeOptions(g).find((x) => x.value === code)
  return c ? g.prefix + c.label.replace(/ \((1건당|하루 1회)\)/, '') : undefined
}
function addRule(g: RuleGroup) {
  const used = new Set(rulesOf(g).map((r) => r.code))
  const free = codeOptions(g).find((c) => !used.has(c.value))
  if (g.kind !== 'SPECIAL' && !free) return message.info('모든 항목이 이미 있습니다. 기존 항목의 점수를 고치세요.')
  if (g.key === 'STAY') {
    form.value.rules.push({ id: null, kind: 'ATTENDANCE', code: 'STAY_MINUTES', lessonKind: null, label: '등원~하원 시간', points: 1, minPoints: 10, maxPoints: 120 })
    return
  }
  form.value.rules.push({ id: null, kind: g.kind, code: free?.value ?? null, lessonKind: g.lessonKind, label: codeLabel(g, free?.value) ?? '', points: g.kind === 'SPECIAL' ? 5 : 0 })
}
function removeRule(r: PointRule) {
  form.value.rules = form.value.rules.filter((x) => x !== r)
}
function onCode(g: RuleGroup, r: PointRule, code: string) {
  // 이름을 그대로 두었으면 항목 이름도 바꾼다
  if (!r.label || r.label === codeLabel(g, r.code)) r.label = codeLabel(g, code) ?? r.label
  r.code = code
}
// 선물
function addReward() {
  const last = form.value.rewards[form.value.rewards.length - 1]
  form.value.rewards.push({ minPoints: last ? (last.maxPoints ?? last.minPoints) + 1 : 0, maxPoints: null, gift: '' })
}
function removeReward(r: PointReward) {
  form.value.rewards = form.value.rewards.filter((x) => x !== r)
}
async function saveEvent() {
  const f = form.value
  if (!f.name.trim()) return message.warning('이벤트명을 입력하세요.')
  if (f.target === 'SELECTED' && !f.studentIds.length) return message.warning('대상 학생을 고르세요.')
  if (f.rules.some((r) => !r.label.trim())) return message.warning('포인트 기준 이름을 모두 입력하세요.')
  const stay = f.rules.find((r) => r.code === 'STAY_MINUTES')
  if (stay && (stay.minPoints == null || stay.maxPoints == null)) return message.warning('시간(분) 포인트의 최소·최대 포인트를 입력하세요.')
  if (stay && stay.maxPoints! < stay.minPoints!) return message.warning('시간(분) 포인트의 최대 포인트가 최소 포인트보다 작습니다.')
  if (f.rewards.some((r) => !r.gift.trim())) return message.warning('선물 이름을 모두 입력하세요.')
  const body: PointEventSave = {
    name: f.name.trim(),
    startDate: dayjs(f.range[0]).format('YYYY-MM-DD'),
    endDate: dayjs(f.range[1]).format('YYYY-MM-DD'),
    target: f.target,
    showOnCheckout: f.showOnCheckout,
    showOnKiosk: f.showOnKiosk,
    memo: f.memo,
    studentIds: f.target === 'SELECTED' ? f.studentIds : [],
    rules: f.rules.map((r) => ({ ...r, points: Number(r.points) || 0 })),
    rewards: f.rewards.map((r) => ({ minPoints: Number(r.minPoints) || 0, maxPoints: r.maxPoints == null ? null : Number(r.maxPoints), gift: r.gift.trim() })),
  }
  saving.value = true
  try {
    if (editingId.value) {
      await updatePointEvent(editingId.value, body)
      message.success('이벤트를 수정했습니다.')
    } else {
      selectedId.value = await createPointEvent(body)
      message.success('이벤트를 등록했습니다.')
    }
    editor.value = false
    await loadEvents()
    loadReport()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
async function removeEvent() {
  if (!selectedId.value) return
  try {
    await deletePointEvent(selectedId.value)
    message.success('이벤트를 삭제했습니다.')
    selectedId.value = null
    await loadEvents()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="이벤트관리" description="기간 동안 출결·과제·특별 포인트를 모아 선물을 주는 이벤트를 만들고, 학생별 포인트와 일별 적립현황을 확인합니다.">
      <NButton type="primary" @click="openCreate"><template #icon><Plus :size="16" /></template>이벤트 등록</NButton>
    </PageHeader>

    <div class="layout">
      <!-- 이벤트 목록 -->
      <aside class="events">
        <article v-for="e in events" :key="e.id" class="card ev rise" :class="{ on: e.id === selectedId }" @click="selectedId = e.id">
          <div class="between">
            <StatusBadge :tone="stateOf(e).tone" :label="stateOf(e).label" />
            <StatusBadge v-if="e.showOnKiosk" tone="good" label="출결화면 현황" />
            <StatusBadge v-if="e.showOnCheckout" tone="info" label="하원 시 포인트" />
          </div>
          <h3>{{ e.name }}</h3>
          <div class="muted small"><CalendarDays :size="13" /> {{ period(e) }}</div>
          <div class="muted small"><Users :size="13" /> {{ e.target === 'ALL' ? '재원생 전체' : '지정 학생' }} {{ e.targetCount }}명 · <Gift :size="13" /> 선물 {{ e.rewardCount }}종</div>
        </article>
        <NEmpty v-if="!events.length" class="card" style="padding: 32px 0" description="등록된 이벤트가 없습니다">
          <template #extra><NButton size="small" type="primary" @click="openCreate">이벤트 등록</NButton></template>
        </NEmpty>
      </aside>

      <!-- 선택한 이벤트 -->
      <section v-if="selected" class="main card rise">
        <div class="between head">
          <div>
            <h2>{{ selected.name }}</h2>
            <div class="muted small">{{ period(selected) }} · 출결화면 현황 {{ selected.showOnKiosk ? 'Y' : 'N' }} · 하원 시 포인트 표시 {{ selected.showOnCheckout ? 'Y' : 'N' }}</div>
          </div>
          <div class="row">
            <NButton secondary @click="openGrant(checked)"><template #icon><Sparkles :size="15" /></template>특별 포인트 부여<template v-if="checked.length"> ({{ checked.length }}명)</template></NButton>
            <NButton secondary @click="openEdit"><template #icon><Pencil :size="15" /></template>수정</NButton>
            <NPopconfirm @positive-click="removeEvent">
              <template #trigger><NButton quaternary circle aria-label="이벤트 삭제"><Trash2 :size="16" /></NButton></template>
              '{{ selected.name }}' 이벤트를 삭제할까요? 특별 포인트 부여 내역도 함께 지워집니다.
            </NPopconfirm>
          </div>
        </div>

        <div v-if="report" class="stats">
          <div><span>대상 학생</span><b>{{ summary.count }}명</b></div>
          <div><span>평균 포인트</span><b>{{ summary.avg.toLocaleString() }}P</b></div>
          <div><span>최고 포인트</span><b>{{ summary.max.toLocaleString() }}P</b></div>
          <div><span>선물 대상</span><b>{{ summary.gifted }}명</b></div>
        </div>
        <div v-if="report?.rewards.length" class="rewards">
          <span v-for="r in report.rewards" :key="r.id ?? r.gift" class="chip"><Gift :size="13" /> {{ r.minPoints }}{{ r.maxPoints != null ? `~${r.maxPoints}` : '+' }}P · {{ r.gift }}</span>
        </div>

        <NTabs v-model:value="tab" type="line" animated>
          <NTabPane name="report" tab="학생별 포인트">
            <div class="between tools">
              <NInput v-model:value="search" clearable placeholder="이름·번호·반 검색" style="max-width: 260px" />
              <NButton size="small" secondary :disabled="!report?.students.length" @click="downloadCsv"><template #icon><Download :size="14" /></template>CSV</NButton>
            </div>
            <NDataTable
              v-model:checked-row-keys="checked"
              :columns="reportColumns"
              :data="reportRows"
              :row-key="(r: PointReportRow) => r.studentId"
              :loading="!report"
              :scroll-x="1000"
              size="small"
              :pagination="{ pageSize: 30 }"
            />
          </NTabPane>
          <NTabPane name="daily" tab="일별 적립현황">
            <p class="muted small hint">출결은 수업 날짜, 과제는 제출 날짜, 특별 포인트는 부여 날짜 기준입니다. 날짜를 누르면 그날 적립한 학생을 봅니다.</p>
            <NDataTable :columns="dayColumns" :data="daily?.days ?? []" :row-key="(r: PointDayRow) => r.day" :loading="!daily" size="small" :pagination="{ pageSize: 31 }" />
          </NTabPane>
        </NTabs>
      </section>
    </div>

    <!-- 하루 적립 학생 -->
    <NDrawer :show="!!openDay" :width="520" @update:show="(v: boolean) => !v && (openDay = null)">
      <NDrawerContent v-if="openDay" :title="`${dayjs(openDay).format('M월 D일 (dd)')} 적립현황`" closable>
        <NDataTable :columns="dayStudentColumns" :data="dayStudents" :row-key="(r: PointDayStudentRow) => r.studentId" size="small" />
      </NDrawerContent>
    </NDrawer>

    <!-- 학생 상세 -->
    <NDrawer :show="!!student" :width="480" @update:show="(v: boolean) => !v && (student = null)">
      <NDrawerContent v-if="student" :title="`${student.name} · ${student.total.toLocaleString()}P`" closable>
        <h4>기준별 포인트</h4>
        <div v-for="l in student.lines" :key="l.kind + l.label" class="line">
          <span class="muted small">{{ KIND_LABEL[l.kind] }}</span>
          <span>{{ l.label }}</span>
          <span class="muted small">{{ l.count }}건</span>
          <b>{{ l.points.toLocaleString() }}P</b>
        </div>
        <p v-if="!student.lines.length" class="muted">아직 적립한 포인트가 없습니다.</p>

        <h4>일별 적립</h4>
        <div v-for="d in student.daily" :key="d.day" class="line">
          <span>{{ dayjs(d.day).format('M/D (dd)') }}</span>
          <span class="muted small">출결 {{ d.attendancePoints }} · 과제 {{ d.assignmentPoints }} · 특별 {{ d.specialPoints }}</span>
          <span />
          <b>+{{ d.total }}P</b>
        </div>
        <p v-if="!student.daily.length" class="muted">적립 내역이 없습니다.</p>

        <div class="between">
          <h4>특별 포인트 내역</h4>
          <NButton size="tiny" secondary @click="openGrant([student.studentId])">부여</NButton>
        </div>
        <div v-for="g in student.grants" :key="g.id" class="line">
          <span class="muted small">{{ dayjs(g.grantedAt).format('M/D HH:mm') }}</span>
          <span>{{ g.reason }}<span class="muted small"> · {{ g.grantedBy ?? '' }}</span></span>
          <b>{{ g.points > 0 ? '+' : '' }}{{ g.points }}P</b>
          <NPopconfirm @positive-click="removeGrant(g.id)">
            <template #trigger><NButton quaternary circle size="tiny" aria-label="부여 취소"><Trash2 :size="13" /></NButton></template>
            이 특별 포인트를 취소할까요?
          </NPopconfirm>
        </div>
        <p v-if="!student.grants.length" class="muted">부여한 특별 포인트가 없습니다.</p>
      </NDrawerContent>
    </NDrawer>

    <!-- 특별 포인트 부여 -->
    <NModal v-model:show="grantModal" preset="card" title="특별 포인트 부여" style="max-width: 520px">
      <div class="form">
        <NSelect v-model:value="grantForm.studentIds" :options="targetOptions" multiple filterable clearable max-tag-count="responsive" placeholder="학생 선택 (리포트에서 체크하면 미리 선택됩니다)" />
        <NSelect
          v-model:value="grantForm.ruleId"
          :options="[...specialRules.map((r) => ({ label: `${r.label} (${r.points}P)`, value: r.id as string })), { label: '직접 입력', value: '' }]"
          placeholder="특별 포인트 기준"
          @update:value="(v: string) => (grantForm.ruleId = v || null)"
        />
        <div class="row">
          <NInputNumber v-model:value="grantForm.points" :min="-10000" :max="10000" style="width: 160px"><template #suffix>P</template></NInputNumber>
          <NInput v-model:value="grantForm.reason" :placeholder="grantForm.ruleId ? '사유 (비우면 기준 이름)' : '부여 사유 (필수)'" maxlength="100" />
        </div>
        <p class="muted small">감점은 음수로 입력하세요.</p>
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="grantModal = false">취소</NButton>
          <NButton type="primary" @click="saveGrant">부여</NButton>
        </div>
      </template>
    </NModal>

    <!-- 이벤트 등록·수정 -->
    <NDrawer v-model:show="editor" :width="720" :mask-closable="false">
      <NDrawerContent :title="editingId ? '이벤트 수정' : '이벤트 등록'" closable>
        <div class="form">
          <h4>기본 정보</h4>
          <NInput v-model:value="form.name" placeholder="이벤트명 (예: 크리스마스 선물)" maxlength="100" />
          <NDatePicker v-model:value="form.range" type="daterange" :actions="null" />
          <label class="switch">
            <NSwitch v-model:value="form.showOnKiosk" />
            <span>출결화면에 이벤트 현황 표시 <b>{{ form.showOnKiosk ? 'Y' : 'N' }}</b><span class="muted small"> — 출결 등록 앱 위쪽 <b>Event</b>에 이벤트 기간과 포인트 순위(표시하는 이벤트를 합친 전체 순위)를 보여 줍니다. 포인트별 선물은 보이지 않습니다</span></span>
          </label>
          <label class="switch">
            <NSwitch v-model:value="form.showOnCheckout" />
            <span>출결화면에 현재 포인트 표시 <b>{{ form.showOnCheckout ? 'Y' : 'N' }}</b><span class="muted small"> — 출결 등록 앱에서 하원하면 이벤트명·기준 포인트·현재 포인트를 보여 줍니다</span></span>
          </label>
          <NInput v-model:value="form.memo" type="textarea" :autosize="{ minRows: 1, maxRows: 3 }" placeholder="메모 (선택)" maxlength="500" />

          <h4>대상자</h4>
          <NRadioGroup v-model:value="form.target">
            <NRadioButton value="ALL">재원생 전체</NRadioButton>
            <NRadioButton value="SELECTED">학생 지정</NRadioButton>
          </NRadioGroup>
          <div v-if="form.target === 'SELECTED'" class="picker">
            <div class="row">
              <NSelect v-model:value="classFilter" :options="classOptions" clearable placeholder="반으로 조회 (전체)" style="max-width: 220px" />
              <NInput v-model:value="studentQuery" clearable placeholder="이름·번호" style="max-width: 180px" />
              <NCheckbox :checked="allVisibleChecked" :disabled="!visibleStudents.length" @update:checked="toggleVisible">{{ classFilter ? '이 반 모두' : '모두' }} 선택</NCheckbox>
              <span class="muted small" style="margin-left: auto">{{ form.studentIds.length }}명 선택</span>
            </div>
            <div class="students">
              <NCheckbox v-for="s in visibleStudents" :key="s.id" :checked="form.studentIds.includes(s.id)" @update:checked="(v: boolean) => toggleStudent(s.id, v)">
                {{ s.name }} <span class="muted small">{{ s.grade || '' }}{{ s.classNames.length ? ` · ${s.classNames.join(', ')}` : '' }}</span>
              </NCheckbox>
              <p v-if="!visibleStudents.length" class="muted small">조회된 학생이 없습니다.</p>
            </div>
          </div>

          <h4>포인트 부여 기준</h4>
          <div v-for="g in RULE_GROUPS" :key="g.key" class="kind">
            <div class="between">
              <b>{{ g.title }}</b>
              <NButton size="tiny" secondary @click="addRule(g)"><template #icon><Plus :size="13" /></template>추가</NButton>
            </div>
            <p class="muted small">{{ g.hint }}</p>
            <div v-for="(r, i) in g.key === 'STAY' ? rulesOf(g) : []" :key="r.id ?? `stay-${i}`" class="rule stay">
              <NInput v-model:value="r.label" size="small" placeholder="기준 이름" maxlength="50" />
              <NInputNumber v-model:value="r.points" size="small" :min="0" :max="10000" :show-button="false"><template #prefix>1분당</template><template #suffix>P</template></NInputNumber>
              <NInputNumber v-model:value="r.minPoints" size="small" :min="0" :max="100000" :show-button="false"><template #prefix>최소</template><template #suffix>P</template></NInputNumber>
              <NInputNumber v-model:value="r.maxPoints" size="small" :min="0" :max="100000" :show-button="false"><template #prefix>최대</template><template #suffix>P</template></NInputNumber>
              <NButton quaternary circle size="small" aria-label="기준 삭제" @click="removeRule(r)"><Trash2 :size="14" /></NButton>
            </div>
            <div v-for="(r, i) in g.key === 'STAY' ? [] : rulesOf(g)" :key="r.id ?? `${g.key}-${i}`" class="rule" :class="{ special: g.kind === 'SPECIAL' }">
              <NSelect v-if="g.kind !== 'SPECIAL'" :value="r.code" :options="codeOptions(g)" size="small" @update:value="(v: string) => onCode(g, r, v)" />
              <NInput v-model:value="r.label" size="small" placeholder="기준 이름" maxlength="50" />
              <NInputNumber v-model:value="r.points" size="small" :min="-10000" :max="10000" :show-button="false"><template #suffix>P</template></NInputNumber>
              <NButton quaternary circle size="small" aria-label="기준 삭제" @click="removeRule(r)"><Trash2 :size="14" /></NButton>
            </div>
          </div>

          <div class="between">
            <h4>포인트별 선물</h4>
            <NButton size="tiny" secondary @click="addReward"><template #icon><Plus :size="13" /></template>구간 추가</NButton>
          </div>
          <p class="muted small">합계 포인트가 구간(이상 ~ 이하)에 들면 그 선물을 받습니다. 끝을 비우면 '이상'입니다.</p>
          <div v-for="(r, i) in form.rewards" :key="i" class="reward">
            <NInputNumber v-model:value="r.minPoints" size="small" :show-button="false" placeholder="시작"><template #suffix>P</template></NInputNumber>
            <span>~</span>
            <NInputNumber v-model:value="r.maxPoints" size="small" :show-button="false" clearable placeholder="이상"><template #suffix>P</template></NInputNumber>
            <NInput v-model:value="r.gift" size="small" placeholder="선물 (예: 문화상품권 1만원)" maxlength="100" />
            <NButton quaternary circle size="small" aria-label="구간 삭제" @click="removeReward(r)"><Trash2 :size="14" /></NButton>
          </div>
        </div>
        <template #footer>
          <div class="row">
            <NButton @click="editor = false">취소</NButton>
            <NButton type="primary" :loading="saving" @click="saveEvent">저장</NButton>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}
@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
.events {
  display: grid;
  gap: 10px;
}
.ev {
  cursor: pointer;
  border: 1px solid var(--border);
}
.ev.on {
  border-color: var(--primary, #3987e5);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--primary, #3987e5) 25%, transparent);
}
.ev h3 {
  margin: 8px 0 4px;
  font-size: 16px;
}
.small {
  font-size: 12.5px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}
.head h2 {
  margin: 0 0 4px;
  font-size: 19px;
}
.head {
  flex-wrap: wrap;
  gap: 10px;
}
.stats {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 10px;
  margin: 16px 0 10px;
}
@media (max-width: 640px) {
  .stats {
    grid-template-columns: repeat(2, 1fr);
  }
}
.stats div {
  display: grid;
  gap: 2px;
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--surface-2);
}
.stats span {
  font-size: 12px;
  color: var(--text-2);
}
.stats b {
  font-size: 18px;
}
.rewards {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 8px;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--surface-2);
  font-size: 12.5px;
}
.tools {
  margin-bottom: 10px;
}
.hint {
  margin: 0 0 10px;
}
:deep(.link) {
  cursor: pointer;
  color: var(--primary, #3987e5);
}
h4 {
  margin: 14px 0 6px;
}
.line {
  display: grid;
  grid-template-columns: auto 1fr auto auto;
  gap: 10px;
  align-items: center;
  padding: 8px 2px;
  border-bottom: 1px solid var(--border);
}
.form {
  display: grid;
  gap: 10px;
}
.form h4 {
  margin: 10px 0 0;
}
.switch {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
}
.picker {
  display: grid;
  gap: 8px;
}
.picker .row {
  flex-wrap: wrap;
  align-items: center;
}
.students {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 6px 12px;
  max-height: 260px;
  overflow-y: auto;
  padding: 10px;
  border: 1px solid var(--border);
  border-radius: 10px;
}
.kind {
  display: grid;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
}
.kind p {
  margin: 0;
}
.rule {
  display: grid;
  grid-template-columns: 180px 1fr 110px auto;
  gap: 8px;
  align-items: center;
}
.rule.special {
  grid-template-columns: 1fr 110px auto;
}
.rule.stay {
  grid-template-columns: 1fr 120px 110px 110px auto;
}
.reward {
  display: grid;
  grid-template-columns: 110px auto 110px 1fr auto;
  gap: 8px;
  align-items: center;
}
@media (max-width: 640px) {
  .rule,
  .rule.special {
    grid-template-columns: 1fr 90px auto;
  }
  .rule.stay {
    grid-template-columns: 1fr 1fr 1fr auto;
  }
  .rule.stay > :first-child {
    grid-column: 1 / -1;
  }
  .rule > :first-child:not(:only-child) {
    grid-column: 1 / -1;
  }
  .reward {
    grid-template-columns: 1fr auto 1fr auto;
  }
  .reward > :nth-child(4) {
    grid-column: 1 / 4;
  }
}
</style>
