<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NCheckbox, NDrawer, NDrawerContent, NEmpty, NForm, NFormItem, NInput, NInputNumber, NPopconfirm, NSelect, NTimePicker, useMessage } from 'naive-ui'
import { useRouter } from 'vue-router'
import { isReal } from '@/api/client'
import { changeClassTeacher, closeClassGroup, updateClassGroup } from '@/api/lessonReal'
import { updateTuition } from '@/api/billing'
import { BookOpen, Clock, DoorOpen, Pencil, Plus, Users, X } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { addClassStudents, createClassGroup, getClassRoster, setEnrollmentTuition, listClassGroups, listStudents, listSubjectsAndRooms, type ClassGroupRow, type StudentRow } from '@/api/academy'
import { useChartBase } from '@/composables/useChart'
import { GRADES } from '@/utils/labels'
import { date, percent, won } from '@/utils/format'

/** 반 관리 화면(ClassManageView)의 탭으로 들어가면 제목 없이 버튼만 보인다 */
defineProps<{ embedded?: boolean }>()
const message = useMessage()
const classes = ref<ClassGroupRow[]>([])
const subjectFilter = ref<string | null>(null)
const meta = ref<Awaited<ReturnType<typeof listSubjectsAndRooms>> | null>(null)

const router = useRouter()
const REAL = isReal('classes')
async function load() {
  classes.value = await listClassGroups()
  meta.value = await listSubjectsAndRooms()
  // 선택지 기본값: 실제 데이터에는 예시 ID가 없으므로 첫 항목으로 맞춘다
  const m = meta.value
  if (!m.subjects.some((x) => x.id === form.value.subjectId)) form.value.subjectId = m.subjects[0]?.id ?? ''
  if (!m.teachers.some((x) => x.id === form.value.teacherId)) form.value.teacherId = m.teachers[0]?.id ?? ''
  if (!m.classrooms.some((x) => x.id === form.value.room)) form.value.room = m.classrooms[0]?.id ?? ''
}
/** 과목 칩: 등록된 과목 순서대로 */
const subjectNames = computed(() => meta.value?.subjects.map((x) => x.name) ?? ['수학', '영어', '국어', '과학'])
onMounted(load)

const { colors } = useChartBase()
const SUBJECT_SLOT: Record<string, number> = { 수학: 0, 영어: 1, 국어: 2, 과학: 3 }
const color = (subject: string) => colors.value[SUBJECT_SLOT[subject] ?? 6]!
const shown = computed(() => classes.value.filter((c) => !subjectFilter.value || c.subject === subjectFilter.value))

// 반 상세 (수강생)
const detail = ref<ClassGroupRow | null>(null)
const roster = ref<Awaited<ReturnType<typeof getClassRoster>>>([])
async function open(c: ClassGroupRow) {
  detail.value = c
  addIds.value = []
  roster.value = await getClassRoster(c.id)
  loadStudents()
}

// 수강생 선택지 (재원생). 반 만들기·반 상세에서 함께 쓴다
const students = ref<StudentRow[]>([])
async function loadStudents() {
  students.value = (await listStudents().catch(() => [] as StudentRow[])).filter((s) => s.status === 'ENROLLED')
}
const studentOptions = (exclude: string[] = [], grade?: string) =>
  [...students.value]
    // 반 학년과 같은 학생을 먼저 보여 준다
    .sort((a, b) => Number(b.grade === grade) - Number(a.grade === grade) || a.name.localeCompare(b.name))
    .map((s) => ({ label: `${s.name} · ${s.grade || '학년 없음'}${s.schoolName ? ` · ${s.schoolName}` : ''} (${s.studentNo})`, value: s.id, disabled: exclude.includes(s.id) }))
const withTuition = ref(true)

/** 반에 학생 배정 (반 기본 수강료로 학생 수강료를 함께 만든다) */
async function assign(classGroupId: string, ids: string[], amounts: Record<string, number> = {}) {
  const r = await addClassStudents(classGroupId, ids, withTuition.value, amounts)
  if (r.skipped.length) message.warning(`${r.enrolled}명 배정, ${r.skipped.length}명 제외: ${r.skipped.join(', ')}`)
  return r
}
// 학생별 이 반 월 수강료: 반 기본 수강료가 기본값, 수기로 바꾼 금액이 최종
type Roster = Awaited<ReturnType<typeof getClassRoster>>[number]
const rosterDraft = ref<Record<string, number | null>>({})
watch(roster, (list) => (rosterDraft.value = Object.fromEntries(list.map((r) => [r.id, r.tuitionAmount ?? null]))))
async function saveRosterAmount(r: Roster, amount: number | null) {
  if (!r.enrollmentId || amount === (r.tuitionAmount ?? null)) return
  try {
    await setEnrollmentTuition(r.id, r.enrollmentId, amount)
    message.success(`${r.name} 월 수강료를 ${amount === null ? '반 기본값으로 되돌렸습니다' : `${won(amount)}으로 정했습니다`}.`)
    roster.value = await getClassRoster(detail.value!.id)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수강료를 저장하지 못했습니다.')
  }
}
const rosterTotal = computed(() => roster.value.reduce((s, r) => s + (r.tuitionAmount ?? 0) - (r.discount ?? 0), 0))
const addIds = ref<string[]>([])
const adding = ref(false)
async function addToDetail() {
  const c = detail.value!
  if (!addIds.value.length) return
  adding.value = true
  try {
    const r = await assign(c.id, addIds.value)
    if (r.enrolled) message.success(`${r.enrolled}명을 ${c.name}에 배정했습니다.`)
    addIds.value = []
    roster.value = await getClassRoster(c.id)
    await load()
    detail.value = classes.value.find((x) => x.id === c.id) ?? c
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수강생을 배정하지 못했습니다.')
  } finally {
    adding.value = false
  }
}
const teacherOptions = computed(() => (meta.value?.teachers ?? []).map((t) => ({ label: t.subject ? `${t.name} (${t.subject})` : t.name, value: t.id })))
async function setTeacher(teacherId: string | null) {
  const c = detail.value!
  try {
    await changeClassTeacher(c.id, teacherId)
    message.success('담당 강사를 바꿨습니다. 앞으로의 수업에 반영됩니다.')
    await load()
    detail.value = classes.value.find((x) => x.id === c.id) ?? null
  } catch (e) {
    message.error(e instanceof Error ? e.message : '담당 강사를 바꾸지 못했습니다.')
  }
}

// 반 생성 (FR-AC-031) · 반 정보 수정 (같은 폼, editId가 있으면 수정)
const createOpen = ref(false)
const editId = ref<string | null>(null)
type Slot = { day: number; start: string; end: string }
const form = ref({
  name: '',
  subjectId: 'sub-math',
  grade: '중1',
  teacherId: 'm-park',
  /** 비우면 정원 제한 없음 (수정에서만) */
  capacity: 14 as number | null,
  textbook: '',
  tuition: null as number | null, // 비워 두면 0원 (학생별 수강료에서 정한다)
  slots: [
    { day: 2, start: '17:00', end: '19:00' },
    { day: 4, start: '17:00', end: '19:00' },
  ] as Slot[],
  room: 'room-101',
  studentIds: [] as string[],
  /** 학생별 월 수강료 (비우면 반 기본 수강료) */
  amounts: {} as Record<string, number | null>,
})
watch(createOpen, (v) => v && loadStudents())
const DAYS = ['월', '화', '수', '목', '금', '토', '일'].map((label, i) => ({ label, value: i + 1 }))
const dayLabel = (d: number) => DAYS[d - 1]!.label
/** 요일 켜기/끄기 (최대 7개). 새 요일은 마지막으로 넣은 시간을 따라간다 */
function toggleDay(day: number) {
  const slots = form.value.slots
  const at = slots.findIndex((s) => s.day === day)
  if (at >= 0) {
    slots.splice(at, 1)
    return
  }
  const last = slots[slots.length - 1]
  slots.push({ day, start: last?.start ?? '17:00', end: last?.end ?? '19:00' })
  slots.sort((a, b) => a.day - b.day)
}
/** 첫 요일의 시간을 나머지 요일에 똑같이 */
function copyFirstTime() {
  const [first, ...rest] = form.value.slots
  if (first) rest.forEach((s) => Object.assign(s, { start: first.start, end: first.end }))
}
function openCreate() {
  if (editId.value) {
    editId.value = null
    Object.assign(form.value, { name: '', grade: '중1', capacity: 14, tuition: null, textbook: '', slots: [{ day: 2, start: '17:00', end: '19:00' }, { day: 4, start: '17:00', end: '19:00' }] })
  }
  createOpen.value = true
}
function openEdit(c: ClassGroupRow) {
  editId.value = c.id
  Object.assign(form.value, {
    name: c.name,
    subjectId: c.subjectId,
    grade: c.grade,
    teacherId: c.teacherId ?? '',
    capacity: c.capacity || null,
    tuition: c.tuition || null,
    textbook: c.textbook ?? '',
    slots: c.schedule.map((s) => ({ day: s.dayOfWeek, start: s.startTime, end: s.endTime })),
    room: c.schedule[0]?.classroomId ?? form.value.room,
    studentIds: [],
    amounts: {},
  })
  createOpen.value = true
}
async function save() {
  if (!editId.value) return create()
  const f = form.value
  const c = classes.value.find((x) => x.id === editId.value)!
  if (!f.name) return message.warning('반 이름을 입력하세요.')
  if (!f.slots.length) return message.warning('수업 요일을 하나 이상 고르세요.')
  const bad = f.slots.find((s) => !s.start || !s.end || s.start >= s.end)
  if (bad) return message.warning(`${dayLabel(bad.day)}요일: 끝나는 시각이 시작 시각보다 늦어야 합니다.`)
  if (f.capacity != null && f.capacity < c.enrolled) return message.warning(`정원(${f.capacity}명)을 현재 수강생 ${c.enrolled}명보다 적게 정할 수 없습니다.`)
  try {
    await updateClassGroup(c.id, {
      name: f.name,
      subjectId: f.subjectId,
      grade: f.grade,
      teacherId: f.teacherId,
      capacity: f.capacity,
      textbook: f.textbook,
      schedule: f.slots.map((s) => ({ dayOfWeek: s.day, startTime: s.start, endTime: s.end, classroomId: f.room })),
    })
    // 기본 수강료는 수납 API로: 기본값을 그대로 쓰던 학생 수강료도 함께 바꾼다
    let tuitionNote = ''
    if ((f.tuition ?? 0) !== c.tuition) {
      const changed = await updateTuition(c.id, f.tuition ?? 0, true)
      if (changed) tuitionNote = ` 학생 ${changed}명의 수강료도 새 기본값으로 바꿨습니다.`
    }
    message.success(`반 정보를 저장했습니다. 시간표를 바꿨다면 오늘 수업부터 새 시간으로 적용됩니다.${tuitionNote}`)
    createOpen.value = false
    await load()
    if (detail.value?.id === c.id) detail.value = classes.value.find((x) => x.id === c.id) ?? null
  } catch (e) {
    message.error(e instanceof Error ? e.message : '반 정보를 저장하지 못했습니다.')
  }
}
async function create() {
  if (!form.value.name) return message.warning('반 이름을 입력하세요.')
  if (form.value.capacity == null) return message.warning('정원을 입력하세요.')
  if (!form.value.subjectId) return message.warning('과목이 없습니다. 과목·강의실 화면에서 과목을 먼저 등록하세요.')
  const f = form.value
  if (!f.slots.length) return message.warning('수업 요일을 하나 이상 고르세요.')
  const bad = f.slots.find((s) => !s.start || !s.end || s.start >= s.end)
  if (bad) return message.warning(`${dayLabel(bad.day)}요일: 끝나는 시각이 시작 시각보다 늦어야 합니다.`)
  const capacity = f.capacity ?? 0
  if (f.studentIds.length > capacity) return message.warning(`수강생 ${f.studentIds.length}명이 정원(${capacity}명)보다 많습니다.`)
  let classId: string
  try {
    classId = await createClassGroup({
      name: f.name,
      subjectId: f.subjectId,
      grade: f.grade,
      teacherId: f.teacherId,
      capacity,
      tuition: f.tuition ?? 0,
      textbook: f.textbook,
      schedule: f.slots.map((s) => ({ dayOfWeek: s.day, startTime: s.start, endTime: s.end, classroomId: f.room })),
    })
  } catch (e) {
    return message.error(e instanceof Error ? e.message : '반을 만들지 못했습니다.')
  }
  let assigned = ''
  if (f.studentIds.length) {
    try {
      const amounts = Object.fromEntries(Object.entries(f.amounts).filter(([id, v]) => v != null && f.studentIds.includes(id))) as Record<string, number>
      const r = await assign(classId, f.studentIds, amounts)
      assigned = ` 수강생 ${r.enrolled}명을 배정했습니다.`
    } catch (e) {
      message.error(`반은 만들었지만 수강생을 배정하지 못했습니다: ${e instanceof Error ? e.message : ''} 반 상세에서 다시 배정하세요.`)
    }
  }
  createOpen.value = false
  message.success((REAL ? '반을 만들었습니다. 수업 회차는 시간표에서 자동으로 만들어집니다.' : '반을 만들었습니다. 4주치 수업 회차가 생성됩니다.') + assigned)
  form.value.name = ''
  form.value.textbook = ''
  form.value.studentIds = []
  form.value.amounts = {}
  load()
}

async function close(c: ClassGroupRow) {
  try {
    await closeClassGroup(c.id)
    message.success(`${c.name}을(를) 종료했습니다.`)
    detail.value = null
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '종료하지 못했습니다.')
  }
}
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader v-if="!embedded" title="반 관리" description="반별 담당 강사, 정원, 시간표와 수강생을 관리합니다.">
      <NButton type="primary" @click="openCreate"><template #icon><Plus :size="16" /></template>반 만들기</NButton>
    </PageHeader>
    <div v-else class="toolbar">
      <NButton type="primary" @click="openCreate"><template #icon><Plus :size="16" /></template>반 만들기</NButton>
    </div>

    <div class="chips rise">
      <button :class="{ active: !subjectFilter }" @click="subjectFilter = null">전체 {{ classes.length }}</button>
      <button v-for="s in subjectNames" :key="s" :class="{ active: subjectFilter === s }" @click="subjectFilter = s">
        <span class="dot" :style="{ background: color(s) }" />{{ s }} {{ classes.filter((c) => c.subject === s).length }}
      </button>
    </div>

    <NEmpty v-if="meta && !classes.length" class="card rise empty" description="아직 반이 없습니다.">
      <template #extra>
        <p class="muted small">과목·강의실을 먼저 등록하고 '반 만들기'로 반을 만드세요. 학생은 반 만들기·반 상세 또는 학생 등록·수정 화면에서 배정합니다.</p>
        <NButton size="small" @click="router.push({ path: '/classes', query: { tab: 'courses' } })">과목·강의실 등록</NButton>
      </template>
    </NEmpty>
    <div class="grid grid-3 cards">
      <article v-for="(c, i) in shown" :key="c.id" class="card class-card rise" :style="{ animationDelay: `${i * 0.03}s`, '--accent': color(c.subject) }" @click="open(c)">
        <div class="stripe" />
        <div class="between">
          <span class="subject" :style="{ color: color(c.subject) }"><BookOpen :size="14" /> {{ c.subject }} · {{ c.grade }}</span>
          <StatusBadge v-if="c.capacity && c.enrolled >= c.capacity" tone="critical" label="정원 마감" />
          <StatusBadge v-else-if="c.capacity && c.enrolled / c.capacity >= 0.9" tone="warning" label="마감 임박" />
        </div>
        <h3>{{ c.name }}</h3>
        <div class="info muted">
          <span><Users :size="13" /> {{ c.teacher }}</span>
          <span><Clock :size="13" /> {{ c.scheduleText }}</span>
        </div>
        <div class="fill">
          <div class="ring" :style="{ '--p': c.capacity ? Math.min(100, (c.enrolled / c.capacity) * 100) : 0, '--c': color(c.subject) }">
            <span>{{ c.capacity ? `${Math.round((c.enrolled / c.capacity) * 100)}%` : '-' }}</span>
          </div>
          <div>
            <div class="big">{{ c.enrolled }}<small>{{ c.capacity ? `/${c.capacity}명` : '명 · 정원 제한 없음' }}</small></div>
            <div class="muted small">{{ c.tuition ? `기본 월 ${won(c.tuition)}` : '기본 수강료 미정' }}{{ c.textbook ? ` · ${c.textbook}` : '' }}</div>
          </div>
        </div>
      </article>
    </div>

    <NDrawer :show="!!detail" :width="520" @update:show="(v: boolean) => !v && (detail = null)">
      <NDrawerContent v-if="detail" :title="detail.name" closable>
        <div class="detail-head">
          <div>
            <span class="muted">담당</span>
            <NSelect v-if="REAL && detail.status === 'ACTIVE'" size="small" :value="detail.teacherId" :options="teacherOptions" placeholder="강사 선택" clearable style="min-width: 130px" @update:value="setTeacher" />
            <b v-else>{{ detail.teacher }}</b>
          </div>
          <div><span class="muted">수강생</span><b>{{ detail.enrolled }}{{ detail.capacity ? `/${detail.capacity}` : '명' }}</b></div>
          <div><span class="muted">기본 수강료</span><b>{{ detail.tuition ? won(detail.tuition) : '미정' }}</b></div>
        </div>
        <p class="muted small"><DoorOpen :size="13" /> {{ detail.scheduleText }}</p>
        <h4 class="roster-title">수강생 {{ roster.length }}명</h4>
        <div v-if="detail.status === 'ACTIVE'" class="add-students">
          <NSelect
            v-model:value="addIds"
            multiple
            filterable
            clearable
            max-tag-count="responsive"
            :options="studentOptions(roster.map((r) => r.id), detail.grade)"
            placeholder="수강생 추가 (학생 이름 검색)"
          />
          <NButton type="primary" :loading="adding" :disabled="!addIds.length" @click="addToDetail"><template #icon><Plus :size="15" /></template>배정</NButton>
        </div>
        <NCheckbox v-if="detail.status === 'ACTIVE'" v-model:checked="withTuition" size="small" class="tuition-check">반 기본 수강료로 학생 수강료도 추가 (아래에서 학생별로 조정)</NCheckbox>
        <p v-if="!roster.length" class="muted small">수강생이 없습니다. 위에서 학생을 골라 배정하세요.</p>
        <div v-else class="roster">
          <div class="r-head muted small"><span>이름</span><span>학년·학교</span><span>출석률</span><span class="right">월 수강료 (최종)</span></div>
          <div v-for="r in roster" :key="r.id" class="r-row">
            <a class="r-name" @click="router.push(`/students/${r.id}`)">{{ r.name }}</a>
            <span class="muted small">{{ r.grade }}{{ r.schoolName ? ` · ${r.schoolName}` : '' }}<br />{{ date(r.startDate) }}부터</span>
            <span class="small">{{ r.attendanceRate ? percent(r.attendanceRate, 0) : '-' }}</span>
            <div class="r-amount">
              <NInputNumber
                v-model:value="rosterDraft[r.id]"
                size="small"
                :step="10000"
                :min="0"
                :show-button="false"
                :placeholder="r.tuitionAmount == null ? '수강료 없음' : won(r.defaultAmount ?? 0)"
                :disabled="!r.enrollmentId"
                style="width: 140px"
                @blur="saveRosterAmount(r, rosterDraft[r.id] ?? null)"
                @keyup.enter="saveRosterAmount(r, rosterDraft[r.id] ?? null)"
              >
                <template #suffix>원</template>
              </NInputNumber>
              <span v-if="r.tuitionAmount != null && r.tuitionAmount !== r.defaultAmount" class="muted tiny">
                개별 조정 · <a @click="saveRosterAmount(r, null)">기본값으로</a>
              </span>
              <span v-else-if="r.tuitionAmount != null" class="muted tiny">반 기본</span>
              <span v-if="r.discount" class="muted tiny">할인 -{{ won(r.discount) }}</span>
            </div>
          </div>
          <div class="r-total">월 수강료 합계 <b>{{ won(rosterTotal) }}</b></div>
        </div>
        <template v-if="REAL && detail.status === 'ACTIVE'" #footer>
          <NButton style="margin-right: auto" @click="openEdit(detail)"><template #icon><Pencil :size="15" /></template>정보 수정</NButton>
          <NPopconfirm @positive-click="close(detail)">
            <template #trigger><NButton type="error" ghost>반 종료</NButton></template>
            반을 종료할까요? 수강생이 없는 반만 종료할 수 있고, 앞으로의 수업 회차는 지워집니다.
          </NPopconfirm>
        </template>
      </NDrawerContent>
    </NDrawer>

    <NDrawer v-model:show="createOpen" :width="480">
      <NDrawerContent :title="editId ? '반 정보 수정' : '반 만들기'" closable>
        <NForm v-if="meta" label-placement="top">
          <NFormItem label="반 이름" required><NInput v-model:value="form.name" placeholder="예: 중1 수학 기본C" /></NFormItem>
          <div class="two">
            <NFormItem label="과목"><NSelect v-model:value="form.subjectId" :options="meta.subjects.map((s) => ({ label: s.name, value: s.id }))" /></NFormItem>
            <NFormItem label="학년"><NSelect v-model:value="form.grade" :options="GRADES" /></NFormItem>
            <NFormItem label="담당 강사"><NSelect v-model:value="form.teacherId" :options="meta.teachers.map((t) => ({ label: t.subject ? `${t.name} (${t.subject})` : t.name, value: t.id }))" /></NFormItem>
            <NFormItem label="강의실"><NSelect v-model:value="form.room" :options="meta.classrooms.map((r) => ({ label: `${r.name} (${r.capacity}석)`, value: r.id }))" /></NFormItem>
            <NFormItem label="정원"><NInputNumber v-model:value="form.capacity" :min="1" :max="editId ? 500 : 40" :clearable="!!editId" :placeholder="editId ? '제한 없음' : ''" /></NFormItem>
            <NFormItem label="기본 월 수강료 (선택)"><NInputNumber v-model:value="form.tuition" :step="10000" :min="0" clearable placeholder="비워 두면 미정" /></NFormItem>
          </div>
          <NFormItem label="교재 (선택)"><NInput v-model:value="form.textbook" placeholder="예: 개념원리 중1-1" /></NFormItem>
          <NFormItem label="수업 요일 (여러 개 선택)" :show-feedback="false">
            <div class="days">
              <button v-for="d in DAYS" :key="d.value" type="button" :class="{ on: form.slots.some((s) => s.day === d.value), sun: d.value === 7, sat: d.value === 6 }" @click="toggleDay(d.value)">{{ d.label }}</button>
            </div>
          </NFormItem>
          <NFormItem v-if="!editId" :label="`수강생 (선택 · ${form.studentIds.length}/${form.capacity ?? 0}명)`">
            <NSelect v-model:value="form.studentIds" multiple filterable clearable max-tag-count="responsive" :options="studentOptions([], form.grade)" placeholder="학생 이름으로 검색해 배정 (나중에 추가해도 됩니다)" />
          </NFormItem>
          <NCheckbox v-if="!editId && form.studentIds.length" v-model:checked="withTuition" size="small" class="tuition-check">학생 수강료도 추가</NCheckbox>
          <div v-if="!editId && form.studentIds.length && withTuition" class="amounts">
            <div class="muted small">학생별 월 수강료 — 비워 두면 반 기본 수강료({{ won(form.tuition ?? 0) }}), 입력하면 그 금액이 최종입니다.</div>
            <div v-for="id in form.studentIds" :key="id" class="amount-row">
              <span>{{ students.find((s) => s.id === id)?.name ?? id }} <span class="muted small">{{ students.find((s) => s.id === id)?.grade }}</span></span>
              <NInputNumber v-model:value="form.amounts[id]" size="small" :step="10000" :min="0" :show-button="false" clearable :placeholder="`기본 ${won(form.tuition ?? 0)}`" style="width: 150px"><template #suffix>원</template></NInputNumber>
            </div>
          </div>
          <div class="slots">
            <div class="slot-head">
              <span>요일별 시간</span>
              <NButton v-if="form.slots.length > 1" text size="tiny" type="primary" @click="copyFirstTime">첫 요일 시간을 모두에 적용</NButton>
            </div>
            <p v-if="!form.slots.length" class="muted small">위에서 수업 요일을 고르세요.</p>
            <div v-for="s in form.slots" :key="s.day" class="slot">
              <b :class="{ sun: s.day === 7, sat: s.day === 6 }">{{ dayLabel(s.day) }}</b>
              <NTimePicker v-model:formatted-value="s.start" value-format="HH:mm" format="HH:mm" :minutes="10" placeholder="시작" />
              <span class="muted">~</span>
              <NTimePicker v-model:formatted-value="s.end" value-format="HH:mm" format="HH:mm" :minutes="10" placeholder="종료" />
              <button type="button" class="slot-del" :aria-label="`${dayLabel(s.day)}요일 빼기`" @click="toggleDay(s.day)"><X :size="14" /></button>
            </div>
          </div>
        </NForm>
        <template #footer>
          <NButton @click="createOpen = false">취소</NButton>
          <NButton type="primary" style="margin-left: 8px" @click="save">{{ editId ? '저장' : '만들기' }}</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.amounts {
  margin: 0 0 14px;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
}
.amount-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 8px;
}
.roster {
  margin-top: 8px;
}
.r-head,
.r-row {
  display: grid;
  grid-template-columns: 1fr 1.4fr 60px 150px;
  gap: 8px;
  align-items: center;
}
.r-row {
  padding: 8px 0;
  border-top: 1px solid var(--border);
}
.r-name {
  font-weight: 600;
  cursor: pointer;
}
.r-amount {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
}
.r-amount a {
  color: var(--brand);
  cursor: pointer;
}
.right {
  text-align: right;
}
.tiny {
  font-size: 11.5px;
}
.r-total {
  text-align: right;
  margin-top: 10px;
  font-size: 13px;
}
.r-total b {
  font-size: 16px;
  margin-left: 4px;
}
.add-students {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
  margin-bottom: 6px;
}
.tuition-check {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 12px;
}
.empty {
  padding: 36px 0;
  margin-bottom: 16px;
}
.chips {
  display: flex;
  gap: 8px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}
.chips button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface-glass);
  color: inherit;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.chips button.active {
  border-color: var(--brand);
  color: var(--brand);
  font-weight: 700;
}
.class-card {
  cursor: pointer;
  overflow: hidden;
  transition:
    transform 0.2s,
    box-shadow 0.2s;
}
.class-card:hover {
  transform: translateY(-3px);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--accent) 40%, transparent), 0 18px 40px -20px var(--accent);
}
.stripe {
  position: absolute;
  inset: 0 0 auto 0;
  height: 3px;
  background: var(--accent);
}
.subject {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  font-size: 12.5px;
  font-weight: 700;
}
h3 {
  margin: 10px 0 6px;
  font-size: 17px;
}
.info {
  display: grid;
  gap: 4px;
  font-size: 12.5px;
}
.info span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.fill {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid var(--border);
}
.ring {
  width: 56px;
  height: 56px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  background:
    radial-gradient(closest-side, var(--surface) 76%, transparent 78% 100%),
    conic-gradient(var(--c) calc(var(--p) * 1%), var(--surface-2) 0);
  font-size: 12px;
  font-weight: 800;
}
.big {
  font-size: 22px;
  font-weight: 800;
}
.big small {
  font-size: 13px;
  color: var(--text-3);
  font-weight: 600;
}
.small {
  font-size: 12px;
}
.detail-head {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
  margin-bottom: 12px;
}
.detail-head div {
  padding: 12px;
  border-radius: 12px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  font-size: 12px;
}
.detail-head b {
  font-size: 16px;
}
.roster-title {
  margin: 14px 0 6px;
  font-size: 14px;
}
.days {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}
.days button {
  width: 40px;
  height: 36px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: var(--text-2);
  font: inherit;
  font-weight: 700;
  cursor: pointer;
}
.days button.on {
  border-color: var(--brand);
  background: var(--brand);
  color: #fff;
}
.sat {
  color: #2f6fd6;
}
.sun {
  color: #e66767;
}
.days button.on.sat,
.days button.on.sun {
  color: #fff;
}
.slots {
  margin-top: 14px;
  display: grid;
  gap: 8px;
}
.slot-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 14px;
}
.slot {
  display: grid;
  grid-template-columns: 24px 1fr auto 1fr 28px;
  align-items: center;
  gap: 8px;
}
.slot-del {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: var(--text-3);
  display: grid;
  place-items: center;
  cursor: pointer;
}
.two {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 12px;
}
</style>
