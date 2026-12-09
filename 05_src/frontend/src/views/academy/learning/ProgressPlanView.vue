<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NCheckbox, NEmpty, NInput, NModal, NPopconfirm, NSelect, NTabPane, NTabs, NTag, useMessage } from 'naive-ui'
import { ArrowDown, ArrowUp, Download, FileSpreadsheet, Pencil, Plus, Trash2, Upload } from '@lucide/vue'
import readXlsxFile from 'read-excel-file/browser'
import writeXlsxFile from 'write-excel-file/browser'
import PageHeader from '@/components/PageHeader.vue'
import { listSubjectsAndRooms } from '@/api/academy'
import { createCurriculumUnit, deleteCurriculumUnit, updateCurriculumUnit } from '@/api/aiWorksheet'
import {
  LESSON_KIND,
  addLesson,
  deleteLesson,
  getPlan,
  importPlan,
  listPlans,
  parseSheetName,
  planLabel,
  reorderLessons,
  updateLesson,
  type ImportPlanInput,
  type LessonKind,
  type Plan,
  type PlanLesson,
  type PlanSummary,
  type PlanUnit,
} from '@/api/progress'
import { GRADES } from '@/utils/labels'

/**
 * 학년별 진도표 (= 교과과정): 엑셀 '학년별진도표'(시트 = 학년-학기, 대단원 · 중단원 · 학습내용)와 같은 모양으로 관리한다.
 * 대단원은 AI 문제 생성의 단원 범위이기도 하다 — 대단원 설명(학습 목표)을 AI가 참고한다.
 */
const message = useMessage()
const subjects = ref<{ id: string; name: string }[]>([])
const subjectId = ref('')
const plans = ref<PlanSummary[]>([])
const current = ref<{ grade: string; semester: number | null } | null>(null)
const plan = ref<Plan | null>(null)
const loading = ref(false)

const SEMESTERS = [
  { label: '1학기', value: 1 },
  { label: '2학기', value: 2 },
  { label: '학기 없음', value: 0 },
]
const KIND_OPTIONS = (Object.keys(LESSON_KIND) as LessonKind[]).map((k) => ({ label: LESSON_KIND[k].label, value: k }))
const sameKey = (a: { grade: string; semester: number | null }, b: { grade: string; semester: number | null } | null) =>
  !!b && a.grade === b.grade && (a.semester ?? 0) === (b.semester ?? 0)

async function loadPlans() {
  if (!subjectId.value) return
  plans.value = await listPlans(subjectId.value)
  if (!current.value || !plans.value.some((p) => sameKey(p, current.value))) {
    const first = plans.value[0]
    current.value = first ? { grade: first.grade, semester: first.semester } : null
  }
  await loadPlan()
}
async function loadPlan() {
  if (!current.value || !subjectId.value) {
    plan.value = null
    return
  }
  loading.value = true
  try {
    plan.value = await getPlan(subjectId.value, current.value.grade, current.value.semester)
  } finally {
    loading.value = false
  }
}
onMounted(async () => {
  subjects.value = (await listSubjectsAndRooms()).subjects.map((s) => ({ id: s.id, name: s.name }))
  subjectId.value = subjects.value.find((s) => s.name === '수학')?.id ?? subjects.value[0]?.id ?? ''
})
watch(subjectId, () => {
  current.value = null
  loadPlans()
})
function pick(p: PlanSummary) {
  current.value = { grade: p.grade, semester: p.semester }
  loadPlan()
}

const stage = ref<'ALL' | '초' | '중' | '고'>('ALL')
const shownPlans = computed(() => plans.value.filter((p) => stage.value === 'ALL' || p.grade.startsWith(stage.value)))
const totalLessons = computed(() => plan.value?.units.reduce((n, u) => n + u.lessons.length, 0) ?? 0)
const hasSection = computed(() => plan.value?.units.some((u) => u.lessons.some((l) => l.section)) ?? false)

function fail(e: unknown, fallback: string) {
  message.error(e instanceof Error ? e.message : fallback)
}

// ------------------------------------------------------------ 새 진도표 · 대단원
const newPlanOpen = ref(false)
const newPlan = ref({ grade: '초3', semester: 1, courseName: '', firstUnit: '' })
async function createPlan() {
  const f = newPlan.value
  if (!f.firstUnit.trim()) return message.warning('첫 대단원 이름을 입력하세요.')
  try {
    await createCurriculumUnit({ subjectId: subjectId.value, grade: f.grade, semester: f.semester || null, courseName: f.courseName.trim() || null, title: f.firstUnit.trim() })
    newPlanOpen.value = false
    current.value = { grade: f.grade, semester: f.semester || null }
    newPlan.value.firstUnit = ''
    await loadPlans()
  } catch (e) {
    fail(e, '진도표를 만들지 못했습니다.')
  }
}

const unitDraft = ref('')
async function addUnit() {
  const title = unitDraft.value.trim()
  if (!title || !current.value) return
  try {
    await createCurriculumUnit({ subjectId: subjectId.value, grade: current.value.grade, semester: current.value.semester, courseName: plan.value?.courseName ?? null, title })
    unitDraft.value = ''
    await loadPlans()
  } catch (e) {
    fail(e, '대단원을 추가하지 못했습니다.')
  }
}

const unitEdit = ref<PlanUnit | null>(null)
const unitForm = ref({ title: '', description: '' })
function openUnit(u: PlanUnit) {
  unitEdit.value = u
  unitForm.value = { title: u.title, description: u.description ?? '' }
}
async function saveUnit() {
  const u = unitEdit.value!
  if (!unitForm.value.title.trim()) return message.warning('대단원 이름을 입력하세요.')
  try {
    await updateCurriculumUnit(u.id, { grade: plan.value!.grade, title: unitForm.value.title.trim(), description: unitForm.value.description.trim() || null })
    unitEdit.value = null
    await loadPlan()
  } catch (e) {
    fail(e, '대단원을 수정하지 못했습니다.')
  }
}
async function moveUnit(u: PlanUnit, dir: -1 | 1) {
  const list = plan.value!.units
  const other = list[list.indexOf(u) + dir]
  if (!other) return
  try {
    await Promise.all([
      updateCurriculumUnit(u.id, { grade: plan.value!.grade, title: u.title, description: u.description, sortOrder: other.sortOrder }),
      updateCurriculumUnit(other.id, { grade: plan.value!.grade, title: other.title, description: other.description, sortOrder: u.sortOrder }),
    ])
    await loadPlan()
  } catch (e) {
    fail(e, '순서를 바꾸지 못했습니다.')
  }
}
async function removeUnit(u: PlanUnit) {
  try {
    await deleteCurriculumUnit(u.id)
    await loadPlans()
  } catch (e) {
    fail(e, '대단원을 삭제하지 못했습니다.')
  }
}

// ------------------------------------------------------------ 진도 항목
const lessonEdit = ref<{ unit: PlanUnit; lesson: PlanLesson | null } | null>(null)
const lessonForm = ref({ section: '', content: '', kind: null as LessonKind | null })
function openLesson(unit: PlanUnit, lesson: PlanLesson | null) {
  lessonEdit.value = { unit, lesson }
  const prev = unit.lessons[unit.lessons.length - 1]
  lessonForm.value = lesson ? { section: lesson.section ?? '', content: lesson.content, kind: lesson.kind } : { section: prev?.section ?? '', content: '', kind: null }
}
async function saveLesson() {
  const e = lessonEdit.value!
  const f = lessonForm.value
  if (!f.content.trim()) return message.warning('학습내용을 입력하세요.')
  const body = { section: f.section.trim() || null, content: f.content.trim(), kind: f.kind }
  try {
    if (e.lesson) await updateLesson(e.lesson.id, body)
    else await addLesson(e.unit.id, body)
    lessonEdit.value = null
    await loadPlan()
  } catch (err) {
    fail(err, '진도 항목을 저장하지 못했습니다.')
  }
}
async function moveLesson(u: PlanUnit, l: PlanLesson, dir: -1 | 1) {
  const ids = u.lessons.map((x) => x.id)
  const i = ids.indexOf(l.id)
  if (!ids[i + dir]) return
  ;[ids[i], ids[i + dir]] = [ids[i + dir], ids[i]]
  try {
    await reorderLessons(u.id, ids)
    await loadPlan()
  } catch (e) {
    fail(e, '순서를 바꾸지 못했습니다.')
  }
}
async function removeLesson(l: PlanLesson) {
  try {
    await deleteLesson(l.id)
    await loadPlan()
  } catch (e) {
    fail(e, '삭제하지 못했습니다.')
  }
}

// ------------------------------------------------------------ 엑셀 가져오기
interface ParsedSheet {
  sheet: string
  include: boolean
  grade: string | null
  semester: number
  units: ImportPlanInput['units']
  lessons: number
  error: string | null
}
const importOpen = ref(false)
const parsedSheets = ref<ParsedSheet[]>([])
const fileName = ref('')
const removeMissing = ref(false)
const importing = ref(false)
const importLog = ref<string[]>([])
const fileInput = ref<HTMLInputElement | null>(null)

const text = (v: unknown) => (v == null ? '' : v instanceof Date ? v.toISOString().slice(0, 10) : String(v).replace(/\s+/g, ' ').trim())

/** 시트 하나: 머리글('학습내용' 이 있는 행)을 찾고, 비어 있는 대단원 칸은 위 행을 이어받는다 */
function parseRows(rows: unknown[][]): { units: ImportPlanInput['units']; error: string | null } {
  const headerAt = rows.findIndex((r) => r.some((c) => text(c).replace(/ /g, '') === '학습내용'))
  if (headerAt < 0) return { units: [], error: "'학습내용' 머리글이 없습니다" }
  const head = rows[headerAt].map((c) => text(c).replace(/ /g, ''))
  const contentCol = head.indexOf('학습내용')
  const unitCol = head.findIndex((h) => h === '대단원' || h === '단원')
  const sectionCol = head.findIndex((h) => h === '중단원' || h === '소단원')
  if (unitCol < 0) return { units: [], error: "'단원' 또는 '대단원' 머리글이 없습니다" }
  const units: ImportPlanInput['units'] = []
  let unit = ''
  let section = ''
  for (const r of rows.slice(headerAt + 1)) {
    const u = text(r[unitCol])
    const s = sectionCol >= 0 ? text(r[sectionCol]) : ''
    const c = text(r[contentCol])
    if (u && u !== unit) {
      unit = u
      section = ''
    }
    if (s) section = s
    if (!c || !unit) continue
    let target = units[units.length - 1]
    if (!target || target.title !== unit) {
      target = { title: unit, lessons: [] }
      units.push(target)
    }
    target.lessons.push({ section: sectionCol >= 0 ? section || null : null, content: c })
  }
  return { units, error: units.length ? null : '학습내용이 있는 행이 없습니다' }
}

async function onFile(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  ;(e.target as HTMLInputElement).value = ''
  if (!file) return
  fileName.value = file.name
  importLog.value = []
  try {
    const sheets = await readXlsxFile(file)
    parsedSheets.value = sheets.map((s) => {
      const { units, error } = parseRows(s.data as unknown[][])
      const guess = parseSheetName(s.sheet)
      return {
        sheet: s.sheet,
        include: !error,
        grade: guess?.grade ?? current.value?.grade ?? null,
        semester: guess?.semester ?? 0,
        units,
        lessons: units.reduce((n, u) => n + u.lessons.length, 0),
        error,
      }
    })
    importOpen.value = true
  } catch {
    message.error('엑셀 파일을 읽지 못했습니다. .xlsx 파일인지 확인하세요.')
  }
}

async function runImport() {
  const targets = parsedSheets.value.filter((s) => s.include && !s.error)
  if (!targets.length) return message.warning('가져올 시트를 고르세요.')
  if (targets.some((s) => !s.grade)) return message.warning('학년을 모두 고르세요.')
  importing.value = true
  importLog.value = []
  try {
    for (const s of targets) {
      try {
        const r = await importPlan({ subjectId: subjectId.value, grade: s.grade!, semester: s.semester || null, courseName: s.sheet, removeMissing: removeMissing.value, units: s.units })
        importLog.value.push(`✔ ${s.sheet}: 대단원 ${r.unitsCreated + r.unitsUpdated}개 (새로 ${r.unitsCreated}), 진도 항목 새로 ${r.lessonsCreated} · 유지 ${r.lessonsKept} · 삭제 ${r.lessonsRemoved}${r.unitsRemoved ? `, 대단원 삭제 ${r.unitsRemoved}` : ''}`)
      } catch (e) {
        importLog.value.push(`✖ ${s.sheet}: ${e instanceof Error ? e.message : '실패'}`)
      }
    }
    const first = targets[0]
    current.value = { grade: first.grade!, semester: first.semester || null }
    await loadPlans()
    message.success('진도표를 가져왔습니다.')
  } finally {
    importing.value = false
  }
}

// ------------------------------------------------------------ 엑셀 내보내기 · 양식
type Cell = { value: string; fontWeight?: 'bold'; backgroundColor?: string } | null
const HEAD = { fontWeight: 'bold' as const, backgroundColor: '#E0E7FF' }
function sheetOf(p: Plan) {
  const three = p.units.some((u) => u.lessons.some((l) => l.section))
  const head: Cell[] = three ? [{ value: '대단원', ...HEAD }, { value: '중단원', ...HEAD }, { value: '학습내용', ...HEAD }] : [{ value: '단원', ...HEAD }, { value: '학습내용', ...HEAD }]
  const data: Cell[][] = [head]
  for (const u of p.units) {
    if (!u.lessons.length) data.push(three ? [{ value: u.title }, null, null] : [{ value: u.title }, null])
    for (const l of u.lessons) data.push(three ? [{ value: u.title }, { value: l.section ?? '' }, { value: l.content }] : [{ value: u.title }, { value: l.content }])
  }
  return { sheet: planLabel(p).slice(0, 31), data, columns: three ? [{ width: 26 }, { width: 30 }, { width: 70 }] : [{ width: 26 }, { width: 60 }], stickyRowsCount: 1 }
}
const exporting = ref(false)
async function exportAll() {
  exporting.value = true
  try {
    const all = await Promise.all(plans.value.map((p) => getPlan(subjectId.value, p.grade, p.semester)))
    if (!all.length) return message.warning('내보낼 진도표가 없습니다.')
    const names = new Set<string>()
    const sheets = all.map(sheetOf).map((s) => {
      let name = s.sheet
      for (let i = 2; names.has(name); i++) name = `${s.sheet.slice(0, 28)} ${i}`
      names.add(name)
      return { ...s, sheet: name }
    })
    await writeXlsxFile(sheets as never).toFile(`학년별진도표_${subjects.value.find((s) => s.id === subjectId.value)?.name ?? ''}.xlsx`)
  } catch (e) {
    fail(e, '내보내지 못했습니다.')
  } finally {
    exporting.value = false
  }
}
async function downloadTemplate() {
  const sample: Plan = {
    subjectId: '',
    grade: '중1',
    semester: 1,
    courseName: '중등 1-1',
    units: [
      {
        id: '',
        sortOrder: 1,
        title: '1. 소인수분해',
        description: null,
        courseName: null,
        lessons: [
          { id: '', unitId: '', sortOrder: 1, section: '01 소인수분해', content: '01 소수와 합성수 / 02 거듭제곱', kind: 'CONCEPT' },
          { id: '', unitId: '', sortOrder: 2, section: '01 소인수분해', content: '단원마무리', kind: 'REVIEW' },
          { id: '', unitId: '', sortOrder: 3, section: '01 소인수분해', content: '단원테스트', kind: 'TEST' },
        ],
      },
    ],
  }
  const guide = [
    [{ value: '작성 방법', ...HEAD }],
    [{ value: "· 시트 하나가 진도표 하나입니다. 시트 이름을 '초등 3-1', '중등 2-2', '공통수학 1'처럼 지으면 학년·학기를 자동으로 고릅니다." }],
    [{ value: "· 머리글은 '대단원 · 중단원 · 학습내용' 또는 '단원 · 학습내용' 입니다. 중단원이 없으면 2열만 써도 됩니다." }],
    [{ value: '· 대단원·중단원 칸이 비어 있으면 위 행의 값을 이어받습니다.' }],
    [{ value: "· 학습내용이 '단원테스트', '단원마무리', '프린트물', '교과서 익힘책 유형', '…문제풀이' 이면 구분이 자동으로 정해집니다." }],
    [{ value: '· 다시 가져오면 같은 대단원·학습내용은 그대로 두고(학생 진도 기록 유지) 새 줄만 더합니다.' }],
  ]
  await writeXlsxFile([sheetOf(sample), { sheet: '작성 안내', data: guide, columns: [{ width: 110 }] }] as never).toFile('학년별진도표_양식.xlsx')
}
</script>

<template>
  <div class="page">
    <PageHeader title="진도표 설정" description="처음 한 번 학년·학기별 교과과정(대단원 · 중단원 · 학습내용)을 엑셀 진도표로 등록합니다. 오늘 수업 기록·학생별 학습 현황·단원평가·AI 학습지가 모두 이 진도표를 씁니다.">
      <NButton secondary @click="downloadTemplate"><template #icon><FileSpreadsheet :size="15" /></template>양식</NButton>
      <NButton secondary :loading="exporting" :disabled="!plans.length" @click="exportAll"><template #icon><Download :size="15" /></template>엑셀 내보내기</NButton>
      <NButton type="primary" :disabled="!subjectId" @click="fileInput?.click()"><template #icon><Upload :size="15" /></template>엑셀 가져오기</NButton>
      <input ref="fileInput" type="file" accept=".xlsx" hidden @change="onFile" />
    </PageHeader>

    <NEmpty v-if="!subjects.length" class="card" description="과목이 없습니다. 수업 관리 > 반 관리 > 과목·강의실에서 먼저 과목을 등록하세요." />
    <template v-else>
      <div class="card rise toolbar">
        <NTabs v-if="subjects.length > 1" v-model:value="subjectId" type="segment" class="subjects">
          <NTabPane v-for="s in subjects" :key="s.id" :name="s.id" :tab="s.name" />
        </NTabs>
        <div class="chips">
          <button v-for="o in [['ALL', '전체'], ['초', '초등'], ['중', '중등'], ['고', '고등']] as const" :key="o[0]" :class="{ active: stage === o[0] }" @click="stage = o[0]">{{ o[1] }}</button>
        </div>
      </div>

      <div class="layout">
        <aside class="card rise sheets">
          <div class="between head">
            <h3 class="card-title">진도표</h3>
            <NButton size="tiny" secondary @click="newPlanOpen = true"><template #icon><Plus :size="13" /></template>새 진도표</NButton>
          </div>
          <button v-for="p in shownPlans" :key="`${p.grade}-${p.semester}`" class="sheet" :class="{ active: sameKey(p, current) }" @click="pick(p)">
            <span class="name">{{ planLabel(p) }}</span>
            <span class="muted small">{{ p.grade }}{{ p.semester ? ` · ${p.semester}학기` : '' }} · 단원 {{ p.units }} · 항목 {{ p.lessons }}</span>
          </button>
          <p v-if="!shownPlans.length" class="muted small empty">진도표가 없습니다. 엑셀 진도표를 가져오거나 새로 만드세요.</p>
        </aside>

        <section class="card rise main">
          <template v-if="plan && current">
            <div class="between head">
              <div>
                <h3 class="card-title">{{ planLabel(plan) }}</h3>
                <span class="muted small">{{ plan.grade }}{{ plan.semester ? ` ${plan.semester}학기` : '' }} · 대단원 {{ plan.units.length }}개 · 진도 항목 {{ totalLessons }}개</span>
              </div>
            </div>
            <div class="table-wrap">
              <table class="plan">
                <thead>
                  <tr>
                    <th class="no">No</th>
                    <th v-if="hasSection" class="sec">중단원</th>
                    <th>학습내용</th>
                    <th class="kind">구분</th>
                    <th class="tools-col" />
                  </tr>
                </thead>
                <tbody v-for="(u, ui) in plan.units" :key="u.id">
                  <tr class="unit-row">
                    <td :colspan="hasSection ? 4 : 3">
                      <strong>{{ u.title }}</strong>
                      <span class="muted small"> · {{ u.lessons.length }}개</span>
                      <div v-if="u.description" class="muted small desc">{{ u.description }}</div>
                    </td>
                    <td class="tools">
                      <NButton quaternary circle size="tiny" aria-label="위로" :disabled="ui === 0" @click="moveUnit(u, -1)"><ArrowUp :size="13" /></NButton>
                      <NButton quaternary circle size="tiny" aria-label="아래로" :disabled="ui === plan.units.length - 1" @click="moveUnit(u, 1)"><ArrowDown :size="13" /></NButton>
                      <NButton quaternary circle size="tiny" aria-label="대단원 수정" @click="openUnit(u)"><Pencil :size="13" /></NButton>
                      <NPopconfirm @positive-click="removeUnit(u)">
                        <template #trigger><NButton quaternary circle size="tiny" type="error" aria-label="대단원 삭제"><Trash2 :size="13" /></NButton></template>
                        '{{ u.title }}'과 진도 항목 {{ u.lessons.length }}개, 학생 진도·단원평가 기록을 함께 삭제할까요?
                      </NPopconfirm>
                    </td>
                  </tr>
                  <tr v-for="(l, li) in u.lessons" :key="l.id">
                    <td class="no muted">{{ li + 1 }}</td>
                    <td v-if="hasSection" class="sec muted">{{ li > 0 && u.lessons[li - 1].section === l.section ? '' : l.section }}</td>
                    <td>{{ l.content }}</td>
                    <td class="kind">
                      <NTag size="small" :bordered="false" :type="l.kind === 'TEST' ? 'error' : l.kind === 'REVIEW' ? 'warning' : l.kind === 'CONCEPT' ? 'info' : 'default'">{{ LESSON_KIND[l.kind].label }}</NTag>
                    </td>
                    <td class="tools">
                      <NButton quaternary circle size="tiny" aria-label="위로" :disabled="li === 0" @click="moveLesson(u, l, -1)"><ArrowUp :size="13" /></NButton>
                      <NButton quaternary circle size="tiny" aria-label="아래로" :disabled="li === u.lessons.length - 1" @click="moveLesson(u, l, 1)"><ArrowDown :size="13" /></NButton>
                      <NButton quaternary circle size="tiny" aria-label="수정" @click="openLesson(u, l)"><Pencil :size="13" /></NButton>
                      <NPopconfirm @positive-click="removeLesson(l)">
                        <template #trigger><NButton quaternary circle size="tiny" type="error" aria-label="삭제"><Trash2 :size="13" /></NButton></template>
                        이 진도 항목을 삭제할까요? 학생 진도 기록도 지워집니다.
                      </NPopconfirm>
                    </td>
                  </tr>
                  <tr class="add-row">
                    <td :colspan="hasSection ? 5 : 4">
                      <NButton text size="small" type="primary" @click="openLesson(u, null)"><template #icon><Plus :size="13" /></template>학습내용 추가</NButton>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div class="row add-unit">
              <NInput v-model:value="unitDraft" size="small" placeholder="대단원 추가 (예: 7. 자료의 정리와 해석)" @keyup.enter="addUnit" />
              <NButton size="small" secondary :disabled="!unitDraft.trim()" @click="addUnit"><template #icon><Plus :size="14" /></template></NButton>
            </div>
          </template>
          <NEmpty v-else :description="loading ? '불러오는 중…' : '왼쪽에서 진도표를 고르세요.'" />
        </section>
      </div>
    </template>

    <!-- 새 진도표 -->
    <NModal :show="newPlanOpen" preset="card" title="새 진도표" style="max-width: 460px" @update:show="(v: boolean) => (newPlanOpen = v)">
      <div class="form">
        <div class="row">
          <NSelect v-model:value="newPlan.grade" :options="GRADES" />
          <NSelect v-model:value="newPlan.semester" :options="SEMESTERS" />
        </div>
        <NInput v-model:value="newPlan.courseName" placeholder="진도표 이름 (선택, 예: 중등 1-1 · 공통수학 1)" maxlength="50" />
        <NInput v-model:value="newPlan.firstUnit" placeholder="첫 대단원 (예: 1. 소인수분해)" maxlength="100" @keyup.enter="createPlan" />
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="newPlanOpen = false">취소</NButton>
          <NButton type="primary" @click="createPlan">만들기</NButton>
        </div>
      </template>
    </NModal>

    <!-- 대단원 수정 -->
    <NModal :show="!!unitEdit" preset="card" title="대단원 수정" style="max-width: 460px" @update:show="(v: boolean) => !v && (unitEdit = null)">
      <div class="form">
        <NInput v-model:value="unitForm.title" placeholder="대단원 이름" maxlength="100" />
        <NInput v-model:value="unitForm.description" type="textarea" placeholder="학습 목표·핵심 개념 (선택) — AI 문제 생성에서 참고합니다" :rows="3" maxlength="1000" />
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="unitEdit = null">취소</NButton>
          <NButton type="primary" @click="saveUnit">저장</NButton>
        </div>
      </template>
    </NModal>

    <!-- 진도 항목 -->
    <NModal :show="!!lessonEdit" preset="card" :title="lessonEdit?.lesson ? '학습내용 수정' : '학습내용 추가'" style="max-width: 520px" @update:show="(v: boolean) => !v && (lessonEdit = null)">
      <div v-if="lessonEdit" class="form">
        <span class="muted small">{{ lessonEdit.unit.title }}</span>
        <NInput v-model:value="lessonForm.section" placeholder="중단원 (선택, 예: 01 소인수분해)" maxlength="100" />
        <NInput v-model:value="lessonForm.content" type="textarea" :rows="2" placeholder="학습내용 (예: 01 소수와 합성수 / 02 거듭제곱)" maxlength="300" />
        <NSelect v-model:value="lessonForm.kind" :options="KIND_OPTIONS" clearable placeholder="구분 (비우면 학습내용으로 자동 판단)" />
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="lessonEdit = null">취소</NButton>
          <NButton type="primary" @click="saveLesson">저장</NButton>
        </div>
      </template>
    </NModal>

    <!-- 엑셀 가져오기 -->
    <NModal :show="importOpen" preset="card" title="엑셀 진도표 가져오기" style="max-width: 760px" @update:show="(v: boolean) => !importing && (importOpen = v)">
      <p class="muted small">
        <FileSpreadsheet :size="14" style="vertical-align: -2px" /> {{ fileName }} — 시트마다 학년·학기를 확인하세요. 같은 대단원·학습내용은 유지되어 학생 진도 기록이 지워지지 않습니다.
      </p>
      <div class="table-wrap">
        <table class="plan import">
          <thead>
            <tr>
              <th class="chk" />
              <th>시트</th>
              <th style="width: 120px">학년</th>
              <th style="width: 130px">학기</th>
              <th style="width: 120px">내용</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="s in parsedSheets" :key="s.sheet">
              <td class="chk"><NCheckbox v-model:checked="s.include" :disabled="!!s.error" /></td>
              <td>{{ s.sheet }}</td>
              <td><NSelect v-model:value="s.grade" size="small" :options="GRADES" :disabled="!!s.error" /></td>
              <td><NSelect v-model:value="s.semester" size="small" :options="SEMESTERS" :disabled="!!s.error" /></td>
              <td :class="s.error ? 'error small' : 'muted small'">{{ s.error ?? `단원 ${s.units.length} · 항목 ${s.lessons}` }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <NCheckbox v-model:checked="removeMissing" style="margin-top: 12px">엑셀에 없는 대단원은 삭제 (그 단원의 학생 진도·단원평가 기록도 삭제됩니다)</NCheckbox>
      <ul v-if="importLog.length" class="log">
        <li v-for="(l, i) in importLog" :key="i">{{ l }}</li>
      </ul>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton :disabled="importing" @click="importOpen = false">닫기</NButton>
          <NButton type="primary" :loading="importing" @click="runImport">가져오기 ({{ parsedSheets.filter((s) => s.include && !s.error).length }}개 시트)</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 18px;
  padding: 12px 16px;
}
.subjects {
  max-width: 520px;
  flex: 1;
}
.chips {
  display: flex;
  gap: 6px;
}
.chips button {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-2);
  border-radius: 999px;
  padding: 5px 12px;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.chips button.active {
  border-color: var(--brand);
  color: var(--brand);
  font-weight: 700;
}
.layout {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}
.head {
  margin-bottom: 10px;
  gap: 8px;
}
.small {
  font-size: 12px;
}
.sheets {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: calc(100vh - 220px);
  overflow: auto;
}
.sheet {
  text-align: left;
  border: 1px solid transparent;
  background: none;
  border-radius: 8px;
  padding: 8px 10px;
  font: inherit;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: var(--text);
}
.sheet:hover {
  background: var(--surface-2);
}
.sheet.active {
  border-color: var(--brand);
  background: color-mix(in srgb, var(--brand) 8%, transparent);
}
.sheet .name {
  font-weight: 700;
  font-size: 14px;
}
.empty {
  padding: 8px 4px;
}
.table-wrap {
  overflow-x: auto;
}
table.plan {
  width: 100%;
  border-collapse: collapse;
  font-size: 14px;
}
.plan th {
  text-align: left;
  font-size: 12px;
  color: var(--text-2);
  font-weight: 600;
  padding: 8px;
  border-bottom: 1px solid var(--border);
  white-space: nowrap;
}
.plan td {
  padding: 6px 8px;
  border-bottom: 1px solid var(--border);
  vertical-align: middle;
}
.plan .no {
  width: 40px;
  text-align: center;
}
.plan .sec {
  width: 30%;
}
.plan .kind {
  width: 96px;
}
.plan .chk {
  width: 36px;
}
.tools-col {
  width: 120px;
}
.tools {
  white-space: nowrap;
  text-align: right;
  opacity: 0.55;
}
tr:hover .tools {
  opacity: 1;
}
.unit-row td {
  background: var(--surface-2);
  padding-top: 9px;
  padding-bottom: 9px;
}
.add-row td {
  border-bottom: none;
  padding-bottom: 14px;
}
.desc {
  white-space: pre-wrap;
  margin-top: 2px;
  font-weight: 400;
}
.add-unit {
  margin-top: 12px;
}
.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.error {
  color: var(--critical-text);
}
.log {
  margin: 12px 0 0;
  padding-left: 18px;
  font-size: 13px;
}
@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .sheets {
    max-height: none;
  }
}
@media (hover: none) {
  .tools {
    opacity: 1;
  }
}
</style>
