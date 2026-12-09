<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NCheckbox, NEmpty, NInput, NModal, NPopconfirm, NRadioButton, NRadioGroup, NSelect, NSpin, NTag, useMessage } from 'naive-ui'
import { BookMarked, Plus, Save, Trash2 } from '@lucide/vue'
import { listSubjectsAndRooms } from '@/api/academy'
import {
  STUDY_STATUS,
  createWorkbook,
  deleteWorkbook,
  getPlan,
  getStudyDay,
  listPlans,
  listWorkbooks,
  planLabel,
  saveStudyDay,
  studentProgress,
  updateWorkbook,
  type Plan,
  type PlanSummary,
  type StudentProgress,
  type StudyEntry,
  type StudyStatus,
  type Workbook,
} from '@/api/progress'
import { dayjs } from '@/utils/format'

/**
 * 출결 체크 > 오늘 학습: 학생마다 학년별 진도표에서 오늘 공부한 항목을 체크하고,
 * 어떤 문제집으로 공부했는지와 진행 상태(진행중·완료)를 남긴다.
 */
const props = defineProps<{ students: { studentId: string; name: string; grade: string }[]; date: string; classLessonId: string | null }>()
const message = useMessage()

const subjectId = ref('')
const plans = ref<PlanSummary[]>([])
const workbooks = ref<Workbook[]>([])
const studentId = ref<string | null>(null)
const planKey = ref<string | null>(null)
const plan = ref<Plan | null>(null)
const progress = ref<StudentProgress | null>(null)
/** 오늘 기록: 진도 항목 id → 기록 */
const today = ref<Record<string, StudyEntry>>({})
const original = ref('')
const loading = ref(false)
const saving = ref(false)
const hideDone = ref(true)
/** 학생별 오늘 기록 개수 (학생 목록 표시용) */
const counts = ref<Record<string, number>>({})

onMounted(async () => {
  const subjects = (await listSubjectsAndRooms()).subjects
  subjectId.value = subjects.find((s) => s.name === '수학')?.id ?? subjects[0]?.id ?? ''
  if (!subjectId.value) return
  ;[plans.value, workbooks.value] = await Promise.all([listPlans(subjectId.value), listWorkbooks()])
  pickFirst()
  loadCounts()
})
watch(
  () => [props.students, props.date] as const,
  () => {
    if (!props.students.some((s) => s.studentId === studentId.value)) pickFirst()
    else void loadStudent()
    loadCounts()
  },
)
function pickFirst() {
  studentId.value = props.students[0]?.studentId ?? null
  void loadStudent()
}
async function loadCounts() {
  const entries = await Promise.all(props.students.map((s) => getStudyDay(s.studentId, props.date).then((d) => [s.studentId, d.length] as const).catch(() => [s.studentId, 0] as const)))
  counts.value = Object.fromEntries(entries)
}

const dirty = computed(() => JSON.stringify(today.value) !== original.value)
async function choose(id: string) {
  if (dirty.value && !confirm('저장하지 않은 학습 기록이 있습니다. 다른 학생으로 바꿀까요?')) return
  studentId.value = id
  await loadStudent()
}

/** 학생별 마지막으로 본 진도표 (화면 안에서 기억) */
const lastPlanKey = ref<Record<string, string>>({})

async function loadStudent() {
  const id = studentId.value
  if (!id || !subjectId.value) {
    plan.value = null
    return
  }
  loading.value = true
  try {
    const [p, day] = await Promise.all([studentProgress(id, subjectId.value), getStudyDay(id, props.date)])
    if (studentId.value !== id) return
    progress.value = p
    today.value = Object.fromEntries(day.map((e) => [e.lessonId, { ...e }]))
    original.value = JSON.stringify(today.value)
    planKey.value = lastPlanKey.value[id] ?? (await findPlanOf(p))
    await loadPlan()
  } finally {
    loading.value = false
  }
}
/** 학생의 진도표: 가장 최근 진도 기록이 들어 있는 진도표, 없으면 학생 학년의 이번 학기 진도표 */
async function findPlanOf(p: StudentProgress): Promise<string | null> {
  const latest = [...p.done].sort((a, b) => b.doneOn.localeCompare(a.doneOn))[0]
  const semester = dayjs(props.date).month() >= 7 ? 2 : 1
  const candidates = [...plans.value].sort((a, b) => Number(b.grade === p.grade) - Number(a.grade === p.grade) || Number(b.semester === semester) - Number(a.semester === semester))
  if (latest) {
    for (const c of candidates) {
      const full = await getPlan(subjectId.value, c.grade, c.semester)
      if (full.units.some((u) => u.lessons.some((l) => l.id === latest.lessonId))) {
        plan.value = full
        return `${c.grade}|${c.semester ?? ''}`
      }
    }
  }
  const g = candidates[0]
  return g ? `${g.grade}|${g.semester ?? ''}` : null
}
async function loadPlan() {
  if (!planKey.value) return (plan.value = null)
  const [grade, sem] = planKey.value.split('|')
  if (!plan.value || plan.value.grade !== grade || (plan.value.semester ?? '') !== (sem ? Number(sem) : '')) plan.value = await getPlan(subjectId.value, grade, sem ? Number(sem) : null)
  if (studentId.value) lastPlanKey.value[studentId.value] = planKey.value
}
async function changePlan(v: string) {
  planKey.value = v
  plan.value = null
  await loadPlan()
}

const planOptions = computed(() => plans.value.map((p) => ({ label: `${planLabel(p)} (${p.grade}${p.semester ? `·${p.semester}학기` : ''})`, value: `${p.grade}|${p.semester ?? ''}` })))
const workbookOptions = computed(() => workbooks.value.filter((w) => w.active).map((w) => ({ label: w.name, value: w.id })))
const workbookName = (id: string | null) => workbooks.value.find((w) => w.id === id)?.name
const before = computed(() => new Map(progress.value?.done.map((d) => [d.lessonId, d]) ?? []))
/** 이전에 완료한 항목 (오늘 기록이 없는 것) */
const doneBefore = (lessonId: string) => !today.value[lessonId] && before.value.get(lessonId)?.status === 'DONE'
const visibleUnits = computed(() =>
  (plan.value?.units ?? []).map((u) => ({ ...u, shown: u.lessons.filter((l) => !hideDone.value || !doneBefore(l.id)) })).filter((u) => u.shown.length),
)

/** 이전 기록의 문제집을 기본값으로, 없으면 이 학생이 오늘 마지막으로 고른 문제집 */
const lastWorkbook = ref<string | null>(null)
function toggle(lessonId: string, on: boolean) {
  if (!on) {
    delete today.value[lessonId]
    return
  }
  const prev = before.value.get(lessonId)
  today.value[lessonId] = { lessonId, workbookId: prev?.workbookId ?? lastWorkbook.value, status: 'IN_PROGRESS', note: null }
}
function setWorkbook(e: StudyEntry, id: string | null) {
  e.workbookId = id
  lastWorkbook.value = id
}

async function save() {
  if (!studentId.value) return
  saving.value = true
  try {
    await saveStudyDay(studentId.value, { studiedOn: props.date, classLessonId: props.classLessonId, entries: Object.values(today.value) })
    message.success('오늘 학습 내용을 저장했습니다.')
    counts.value[studentId.value] = Object.keys(today.value).length
    await loadStudent()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

// ------------------------------------------------------------ 문제집 관리
const wbOpen = ref(false)
const wbDraft = ref('')
async function addWorkbook() {
  const name = wbDraft.value.trim()
  if (!name) return
  try {
    await createWorkbook(name)
    wbDraft.value = ''
    workbooks.value = await listWorkbooks()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '추가하지 못했습니다.')
  }
}
async function renameWorkbook(w: Workbook, name: string) {
  if (!name.trim() || name.trim() === w.name) return
  try {
    await updateWorkbook(w.id, { name: name.trim() })
    workbooks.value = await listWorkbooks()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '바꾸지 못했습니다.')
  }
}
async function toggleWorkbook(w: Workbook) {
  await updateWorkbook(w.id, { name: w.name, active: !w.active })
  workbooks.value = await listWorkbooks()
}
async function removeWorkbook(w: Workbook) {
  await deleteWorkbook(w.id)
  workbooks.value = await listWorkbooks()
}
const selectedName = computed(() => props.students.find((s) => s.studentId === studentId.value)?.name ?? '')
</script>

<template>
  <div class="study">
    <NEmpty v-if="!students.length" description="이 수업에 학생이 없습니다" style="margin: 40px 0" />
    <template v-else>
      <div class="people">
        <button v-for="s in students" :key="s.studentId" class="person" :class="{ active: s.studentId === studentId }" @click="choose(s.studentId)">
          {{ s.name }}
          <span v-if="counts[s.studentId]" class="count">{{ counts[s.studentId] }}</span>
        </button>
      </div>

      <div class="bar">
        <strong class="who">{{ selectedName }}</strong>
        <NSelect :value="planKey" :options="planOptions" size="small" style="min-width: 220px; flex: 1; max-width: 340px" placeholder="진도표" @update:value="changePlan" />
        <NCheckbox v-model:checked="hideDone">완료한 항목 숨기기</NCheckbox>
        <NButton size="small" quaternary @click="wbOpen = true"><template #icon><BookMarked :size="14" /></template>문제집 관리</NButton>
        <NButton type="primary" size="small" :disabled="!dirty" :loading="saving" @click="save"><template #icon><Save :size="14" /></template>저장</NButton>
      </div>
      <p class="muted small hint">{{ dayjs(date).format('M월 D일') }}에 공부한 항목을 체크하고 문제집과 진행 상태를 고르세요. 오늘 {{ Object.keys(today).length }}개 선택</p>

      <NSpin :show="loading">
        <NEmpty v-if="!plan?.units.length" description="진도표가 없습니다. 학습 관리 > 진도표 설정에서 등록하세요." style="margin: 30px 0" />
        <div v-for="u in visibleUnits" :key="u.id" class="unit">
          <div class="unit-head">{{ u.title }}</div>
          <div v-for="(l, li) in u.shown" :key="l.id" class="item" :class="{ on: !!today[l.id], past: doneBefore(l.id) }">
            <NCheckbox :checked="!!today[l.id]" @update:checked="(v: boolean) => toggle(l.id, v)" />
            <div class="content" @click="toggle(l.id, !today[l.id])">
              <span v-if="l.section && (li === 0 || u.shown[li - 1].section !== l.section)" class="section">{{ l.section }}</span>
              {{ l.content }}
              <NTag v-if="!today[l.id] && before.get(l.id)" size="tiny" :bordered="false" :type="before.get(l.id)!.status === 'DONE' ? 'success' : 'warning'" class="prev">
                {{ STUDY_STATUS[before.get(l.id)!.status as StudyStatus] }} {{ dayjs(before.get(l.id)!.doneOn).format('M/D') }}{{ workbookName(before.get(l.id)!.workbookId) ? ` · ${workbookName(before.get(l.id)!.workbookId)}` : '' }}
              </NTag>
            </div>
            <template v-if="today[l.id]">
              <NSelect :value="today[l.id].workbookId" :options="workbookOptions" size="small" clearable placeholder="문제집" class="wb" @update:value="(v: string | null) => setWorkbook(today[l.id], v)" />
              <NRadioGroup v-model:value="today[l.id].status" size="small">
                <NRadioButton value="IN_PROGRESS">진행중</NRadioButton>
                <NRadioButton value="DONE">완료</NRadioButton>
              </NRadioGroup>
            </template>
          </div>
        </div>
        <p v-if="plan?.units.length && !visibleUnits.length" class="muted small">이 진도표의 항목을 모두 완료했습니다. '완료한 항목 숨기기'를 끄면 볼 수 있습니다.</p>
      </NSpin>
    </template>

    <NModal :show="wbOpen" preset="card" title="문제집 관리" style="max-width: 460px" @update:show="(v: boolean) => (wbOpen = v)">
      <div class="row add">
        <NInput v-model:value="wbDraft" placeholder="문제집 이름 (예: 쎈수학)" maxlength="50" @keyup.enter="addWorkbook" />
        <NButton secondary :disabled="!wbDraft.trim()" @click="addWorkbook"><template #icon><Plus :size="14" /></template>추가</NButton>
      </div>
      <ul class="wb-list">
        <li v-for="w in workbooks" :key="w.id" :class="{ off: !w.active }">
          <NInput :default-value="w.name" size="small" maxlength="50" @blur="(e: FocusEvent) => renameWorkbook(w, (e.target as HTMLInputElement).value)" />
          <span class="muted small uses">{{ w.uses }}회</span>
          <NButton size="tiny" quaternary @click="toggleWorkbook(w)">{{ w.active ? '숨기기' : '다시 쓰기' }}</NButton>
          <NPopconfirm @positive-click="removeWorkbook(w)">
            <template #trigger><NButton size="tiny" quaternary type="error" aria-label="삭제"><Trash2 :size="13" /></NButton></template>
            {{ w.uses ? '기록에 쓰인 문제집이라 숨깁니다.' : '삭제할까요?' }}
          </NPopconfirm>
        </li>
        <li v-if="!workbooks.length" class="muted small">문제집이 없습니다. 위에서 추가하세요.</li>
      </ul>
    </NModal>
  </div>
</template>

<style scoped>
.people {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 12px;
}
.person {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-1);
  border-radius: 999px;
  padding: 5px 12px;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
  display: inline-flex;
  gap: 6px;
  align-items: center;
}
.person.active {
  border-color: var(--brand);
  color: var(--brand);
  font-weight: 700;
}
.count {
  background: var(--brand);
  color: #fff;
  border-radius: 999px;
  font-size: 11px;
  padding: 0 6px;
}
.bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.who {
  font-size: 16px;
}
.hint {
  margin: 6px 0 12px;
}
.small {
  font-size: 12px;
}
.unit {
  border: 1px solid var(--border);
  border-radius: 10px;
  margin-bottom: 10px;
  overflow: hidden;
}
.unit-head {
  background: var(--surface-2);
  padding: 7px 12px;
  font-weight: 700;
  font-size: 13.5px;
}
.item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 12px;
  border-top: 1px solid var(--border);
  font-size: 14px;
  flex-wrap: wrap;
}
.item.on {
  background: color-mix(in srgb, var(--brand) 7%, transparent);
}
.item.past .content {
  color: var(--text-3);
}
.content {
  flex: 1;
  min-width: 200px;
  cursor: pointer;
}
.section {
  display: block;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--brand);
}
.prev {
  margin-left: 6px;
}
.wb {
  width: 150px;
}
.add {
  margin-bottom: 12px;
}
.wb-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 6px;
}
.wb-list li {
  display: flex;
  align-items: center;
  gap: 6px;
}
.wb-list li.off {
  opacity: 0.55;
}
.uses {
  white-space: nowrap;
  min-width: 34px;
  text-align: right;
}
</style>
