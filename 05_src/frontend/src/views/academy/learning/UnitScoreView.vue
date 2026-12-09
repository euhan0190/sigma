<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NCheckbox, NEmpty, NModal, NSelect, useDialog, useMessage } from 'naive-ui'
import { Download, Save, Upload, UserPlus } from '@lucide/vue'
import readXlsxFile from 'read-excel-file/browser'
import writeXlsxFile from 'write-excel-file/browser'
import { useRoute } from 'vue-router'
import PageHeader from '@/components/PageHeader.vue'
import LearningTabs from './LearningTabs.vue'
import { listStudents, listSubjectsAndRooms } from '@/api/academy'
import { bareName, getScoreSheet, parseSheetName, saveCourseNotes, saveScores, type SaveScore, type ScoreSheet } from '@/api/progress'
import { GRADES } from '@/utils/labels'

/**
 * 단원평가 성적표: 엑셀 '학생별 단원평가 성적표'와 같은 모양 (행 = 학기·단원, 열 = 학생).
 * 칸에는 점수(0~100) 또는 '재시'를 적는다. 합계·평균은 자동 계산.
 */
const message = useMessage()
const dialog = useDialog()
const subjectId = ref('')
// 학생별 학습 현황에서 '성적표에서 입력'으로 오면 그 학생 학년을 연다 (?grade=초4)
const route = useRoute()
const grade = ref(typeof route.query.grade === 'string' && route.query.grade ? route.query.grade : '중1')
const sheet = ref<ScoreSheet | null>(null)
const extraStudents = ref<ScoreSheet['students']>([])
/** 칸 입력값: `${studentId}|${unitId}` → '95' | '재시' | '' */
const cells = ref<Record<string, string>>({})
const original = ref<Record<string, string>>({})
const notes = ref<Record<string, { achievement: string | null; note: string }>>({})
const originalNotes = ref<string>('')

async function load() {
  if (!subjectId.value) return
  sheet.value = await getScoreSheet(subjectId.value, grade.value)
  extraStudents.value = []
  const c: Record<string, string> = {}
  for (const s of sheet.value.scores) c[`${s.studentId}|${s.unitId}`] = s.retest ? (s.score != null ? `${s.score} 재시` : '재시') : String(s.score ?? '')
  cells.value = c
  original.value = { ...c }
  notes.value = Object.fromEntries(sheet.value.students.map((s) => [s.id, { achievement: null, note: '' }]))
  for (const n of sheet.value.notes) notes.value[n.studentId] = { achievement: n.achievement, note: n.note ?? '' }
  originalNotes.value = JSON.stringify(notes.value)
}
onMounted(async () => {
  const subjects = (await listSubjectsAndRooms()).subjects
  subjectId.value = subjects.find((s) => s.name === '수학')?.id ?? subjects[0]?.id ?? ''
})
watch([subjectId, grade], load)

const students = computed(() => [...(sheet.value?.students ?? []), ...extraStudents.value])
const semesters = computed(() => {
  const groups = new Map<number, ScoreSheet['units']>()
  for (const u of sheet.value?.units ?? []) {
    const k = u.semester ?? 0
    groups.set(k, [...(groups.get(k) ?? []), u])
  }
  return [...groups.entries()].map(([semester, units]) => ({ semester, units }))
})

function parse(v: string): { score: number | null; retest: boolean } | 'invalid' | null {
  const t = v.trim()
  if (!t) return null
  const retest = /재/.test(t)
  const num = t.match(/\d+(\.\d)?/)
  const score = num ? Number(num[0]) : null
  if (score != null && (score < 0 || score > 100)) return 'invalid'
  if (score == null && !retest) return 'invalid'
  return { score, retest }
}
function scoreOf(studentId: string, unitId: string) {
  const p = parse(cells.value[`${studentId}|${unitId}`] ?? '')
  return p && p !== 'invalid' ? p.score : null
}
function total(studentId: string) {
  return (sheet.value?.units ?? []).reduce((n, u) => n + (scoreOf(studentId, u.id) ?? 0), 0)
}
function average(studentId: string) {
  const s = (sheet.value?.units ?? []).map((u) => scoreOf(studentId, u.id)).filter((x): x is number => x != null)
  return s.length ? Math.round((s.reduce((a, b) => a + b, 0) / s.length) * 10) / 10 : null
}
const dirtyCells = computed(() => Object.keys({ ...cells.value, ...original.value }).filter((k) => (cells.value[k] ?? '').trim() !== (original.value[k] ?? '').trim()))
const notesDirty = computed(() => JSON.stringify(notes.value) !== originalNotes.value)
const invalid = computed(() => Object.entries(cells.value).filter(([, v]) => parse(v) === 'invalid').map(([k]) => k))
function noteOf(id: string) {
  return (notes.value[id] ??= { achievement: null, note: '' })
}

const saving = ref(false)
async function save() {
  if (invalid.value.length) return message.warning('점수는 0~100 숫자 또는 "재시"로 적으세요.')
  saving.value = true
  try {
    const rows: SaveScore[] = dirtyCells.value.map((k) => {
      const [studentId, unitId] = k.split('|')
      const p = parse(cells.value[k] ?? '')
      return { studentId, unitId, score: p && p !== 'invalid' ? p.score : null, retest: p && p !== 'invalid' ? p.retest : false }
    })
    if (rows.length) await saveScores(rows)
    if (notesDirty.value)
      await saveCourseNotes({ subjectId: subjectId.value, grade: grade.value, notes: students.value.map((s) => ({ studentId: s.id, achievement: noteOf(s.id).achievement, note: noteOf(s.id).note.trim() || null })) })
    message.success('성적표를 저장했습니다.')
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

// ------------------------------------------------------------ 학생 열 추가 (선행·복습 학생)
const addOpen = ref(false)
const addId = ref<string | null>(null)
const allStudents = ref<{ id: string; name: string; grade: string; status: string }[]>([])
const addOptions = computed(() => allStudents.value.filter((s) => !students.value.some((x) => x.id === s.id)).map((s) => ({ label: `${s.name} (${s.grade || '학년 없음'})`, value: s.id })))
async function openAdd() {
  allStudents.value = (await listStudents({ status: 'ENROLLED' })).map((s) => ({ id: s.id, name: s.name, grade: s.grade, status: s.status }))
  addId.value = null
  addOpen.value = true
}
function addStudent() {
  const s = allStudents.value.find((x) => x.id === addId.value)
  if (s) extraStudents.value.push({ id: s.id, name: s.name, grade: s.grade, status: s.status })
  addOpen.value = false
}

// ------------------------------------------------------------ 엑셀
const fileInput = ref<HTMLInputElement | null>(null)
const txt = (v: unknown) => (v == null ? '' : String(v).trim())
/** 성적표 시트: 1행 머리글(학년·학기·단원·학생…), 단원 행, 아래 합계·평균·성취도평가·특이사항 */
async function onFile(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  ;(e.target as HTMLInputElement).value = ''
  if (!file || !sheet.value) return
  let sheets: { sheet: string; data: unknown[][] }[]
  try {
    sheets = (await readXlsxFile(file)) as never
  } catch {
    return message.error('엑셀 파일을 읽지 못했습니다.')
  }
  const target = sheets.find((s) => parseSheetName(s.sheet)?.grade === grade.value) ?? sheets.find((s) => s.sheet.replace(/\s/g, '').startsWith(grade.value))
  if (!target) return message.warning(`'${grade.value}' 시트를 찾지 못했습니다. 시트 이름을 '${grade.value}학년'처럼 지어 주세요.`)
  const rows = target.data
  const headAt = rows.findIndex((r) => r.some((c) => txt(c) === '단원'))
  if (headAt < 0) return message.warning("'단원' 머리글을 찾지 못했습니다.")
  const head = rows[headAt].map(txt)
  const unitCol = head.indexOf('단원')
  const semCol = head.indexOf('학기')
  if (!allStudents.value.length) allStudents.value = (await listStudents({})).map((s) => ({ id: s.id, name: s.name, grade: s.grade, status: s.status }))
  const studentCols: { col: number; id: string }[] = []
  const unknown: string[] = []
  head.forEach((h, col) => {
    if (col <= unitCol || !h) return
    const name = bareName(h)
    const match = students.value.find((s) => s.name === name) ?? allStudents.value.find((s) => s.name === name)
    if (!match) return unknown.push(name)
    if (!students.value.some((s) => s.id === match.id)) extraStudents.value.push({ id: match.id, name: match.name, grade: match.grade, status: match.status })
    studentCols.push({ col, id: match.id })
  })
  let semester = 0
  let filled = 0
  const missingUnits: string[] = []
  for (const r of rows.slice(headAt + 1)) {
    if (semCol >= 0 && txt(r[semCol])) semester = Number(txt(r[semCol])) || semester
    const label = txt(r[unitCol])
    if (!label) continue
    if (label === '성취도평가' || label === '특이사항') {
      for (const { col, id } of studentCols) {
        const v = txt(r[col])
        if (!v) continue
        if (label === '성취도평가' && /^[A-E]$/i.test(v)) noteOf(id).achievement = v.toUpperCase()
        if (label === '특이사항') noteOf(id).note = v
      }
      continue
    }
    if (label === '합계' || label === '평균') continue
    const key = label.replace(/\s/g, '')
    const unit = sheet.value.units.find((u) => u.title.replace(/\s/g, '') === key && (!semester || !u.semester || u.semester === semester))
    if (!unit) {
      missingUnits.push(label)
      continue
    }
    for (const { col, id } of studentCols) {
      const v = txt(r[col])
      if (v) {
        cells.value[`${id}|${unit.id}`] = /재/.test(v) ? '재시' : v
        filled++
      }
    }
  }
  dialog.info({
    title: '엑셀 성적표 불러오기',
    content: `'${target.sheet}' 시트에서 ${filled}칸을 채웠습니다. 확인 후 [저장]을 누르세요.${unknown.length ? `\n등록되지 않은 학생: ${unknown.join(', ')}` : ''}${missingUnits.length ? `\n진도표에 없는 단원: ${missingUnits.join(', ')}` : ''}`,
    positiveText: '확인',
  })
}

async function exportXlsx() {
  if (!sheet.value) return
  const HEAD = { fontWeight: 'bold' as const, backgroundColor: '#E0E7FF' }
  const head = [{ value: '학년', ...HEAD }, { value: '학기', ...HEAD }, { value: '단원', ...HEAD }, ...students.value.map((s) => ({ value: `${s.name}(${s.grade ?? ''})`, ...HEAD }))]
  const data: unknown[][] = [head]
  semesters.value.forEach((g) =>
    g.units.forEach((u, i) =>
      data.push([
        i === 0 ? { value: grade.value } : null,
        i === 0 && g.semester ? { value: g.semester, type: Number } : null,
        { value: u.title },
        ...students.value.map((s) => {
          const v = cells.value[`${s.id}|${u.id}`]
          if (!v) return null
          const p = parse(v)
          return p && p !== 'invalid' && p.score != null && !p.retest ? { value: p.score, type: Number } : { value: v }
        }),
      ]),
    ),
  )
  data.push([null, null, { value: '합계', fontWeight: 'bold' }, ...students.value.map((s) => ({ value: total(s.id), type: Number }))])
  data.push([null, null, { value: '평균', fontWeight: 'bold' }, ...students.value.map((s) => (average(s.id) != null ? { value: average(s.id), type: Number } : null))])
  data.push([null, null, { value: '성취도평가', fontWeight: 'bold' }, ...students.value.map((s) => (noteOf(s.id).achievement ? { value: noteOf(s.id).achievement } : null))])
  data.push([null, null, { value: '특이사항', fontWeight: 'bold' }, ...students.value.map((s) => (noteOf(s.id).note ? { value: noteOf(s.id).note } : null))])
  await writeXlsxFile([{ sheet: `${grade.value}학년`, data, columns: [{ width: 8 }, { width: 6 }, { width: 30 }, ...students.value.map(() => ({ width: 14 }))], stickyRowsCount: 1 }] as never).toFile(`단원평가_성적표_${grade.value}.xlsx`)
}
const showRetestOnly = ref(false)
const isRetest = (v: string | undefined) => !!v && /재/.test(v)
</script>

<template>
  <div class="page">
    <PageHeader title="평가·성적" description="진도표 단원별 단원평가 점수는 여기 한 곳에서 입력합니다. 칸에 점수(0~100) 또는 '재시'를 적고 저장하세요.">
      <NButton secondary :disabled="!sheet" @click="exportXlsx"><template #icon><Download :size="15" /></template>엑셀 내보내기</NButton>
      <NButton secondary :disabled="!sheet" @click="fileInput?.click()"><template #icon><Upload :size="15" /></template>엑셀 불러오기</NButton>
      <input ref="fileInput" type="file" accept=".xlsx" hidden @change="onFile" />
      <NButton type="primary" :loading="saving" :disabled="!dirtyCells.length && !notesDirty" @click="save"><template #icon><Save :size="15" /></template>저장{{ dirtyCells.length ? ` (${dirtyCells.length})` : '' }}</NButton>
    </PageHeader>
    <LearningTabs group="grades" />

    <div class="card rise toolbar">
      <div class="chips">
        <button v-for="g in GRADES" :key="g.value" :class="{ active: grade === g.value }" @click="grade = g.value">{{ g.label }}</button>
      </div>
      <div class="row">
        <NCheckbox v-model:checked="showRetestOnly">재시만 강조</NCheckbox>
        <NButton size="small" secondary @click="openAdd"><template #icon><UserPlus :size="14" /></template>학생 추가</NButton>
      </div>
    </div>

    <section class="card rise">
      <NEmpty v-if="sheet && !sheet.units.length" :description="`${grade} 진도표(대단원)가 없습니다. 학습 관리 > 진도표 설정에서 먼저 등록하세요.`" />
      <NEmpty v-else-if="sheet && !students.length" :description="`${grade} 재원생이 없습니다. [학생 추가]로 선행·복습 학생을 넣을 수 있습니다.`" />
      <div v-else-if="sheet" class="table-wrap">
        <table class="grid-table" :class="{ dim: showRetestOnly }">
          <thead>
            <tr>
              <th class="sem">학기</th>
              <th class="unit">단원</th>
              <th v-for="s in students" :key="s.id" class="stu">
                {{ s.name }}<span v-if="s.grade !== grade" class="muted small">({{ s.grade }})</span>
              </th>
            </tr>
          </thead>
          <tbody>
            <template v-for="g in semesters" :key="g.semester">
              <tr v-for="(u, i) in g.units" :key="u.id" :class="{ first: i === 0 }">
                <td v-if="i === 0" class="sem" :rowspan="g.units.length">{{ g.semester ? `${g.semester}학기` : '-' }}</td>
                <td class="unit">{{ u.title }}</td>
                <td v-for="s in students" :key="s.id" class="cell" :class="{ changed: dirtyCells.includes(`${s.id}|${u.id}`), bad: invalid.includes(`${s.id}|${u.id}`), retest: isRetest(cells[`${s.id}|${u.id}`]) }">
                  <input v-model="cells[`${s.id}|${u.id}`]" :aria-label="`${s.name} ${u.title}`" inputmode="decimal" />
                </td>
              </tr>
            </template>
            <tr class="foot">
              <td colspan="2">합계</td>
              <td v-for="s in students" :key="s.id" class="num">{{ total(s.id) || '' }}</td>
            </tr>
            <tr class="foot">
              <td colspan="2">평균</td>
              <td v-for="s in students" :key="s.id" class="num">{{ average(s.id) ?? '' }}</td>
            </tr>
            <tr class="foot">
              <td colspan="2">성취도평가</td>
              <td v-for="s in students" :key="s.id" class="cell">
                <select v-model="noteOf(s.id).achievement" :aria-label="`${s.name} 성취도`">
                  <option :value="null"></option>
                  <option v-for="a in ['A', 'B', 'C', 'D', 'E']" :key="a" :value="a">{{ a }}</option>
                </select>
              </td>
            </tr>
            <tr class="foot">
              <td colspan="2">특이사항</td>
              <td v-for="s in students" :key="s.id" class="cell note"><textarea v-model="noteOf(s.id).note" rows="2" maxlength="500" :aria-label="`${s.name} 특이사항`" /></td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <NModal :show="addOpen" preset="card" title="학생 열 추가" style="max-width: 420px" @update:show="(v: boolean) => (addOpen = v)">
      <p class="muted small">다른 학년 학생(선행·복습)도 이 학년 단원평가를 기록할 수 있습니다.</p>
      <NSelect v-model:value="addId" :options="addOptions" filterable placeholder="학생 검색" />
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="addOpen = false">취소</NButton>
          <NButton type="primary" :disabled="!addId" @click="addStudent">추가</NButton>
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
.chips {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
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
.small {
  font-size: 12px;
}
.table-wrap {
  overflow: auto;
  max-height: calc(100vh - 260px);
}
.grid-table {
  border-collapse: separate;
  border-spacing: 0;
  font-size: 13px;
}
.grid-table th,
.grid-table td {
  border-right: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  padding: 0;
}
.grid-table th {
  position: sticky;
  top: 0;
  background: var(--surface-2);
  padding: 8px 6px;
  font-weight: 600;
  white-space: nowrap;
  z-index: 1;
}
.grid-table .sem {
  width: 56px;
  text-align: center;
  background: var(--surface);
  position: sticky;
  left: 0;
  z-index: 1;
}
.grid-table .unit {
  min-width: 190px;
  padding: 6px 8px;
  background: var(--surface);
  position: sticky;
  left: 56px;
  z-index: 1;
  white-space: nowrap;
}
.grid-table th.sem,
.grid-table th.unit {
  z-index: 2;
  background: var(--surface-2);
}
.grid-table .stu {
  min-width: 84px;
}
.cell input,
.cell select,
.cell textarea {
  width: 100%;
  min-width: 84px;
  border: none;
  background: transparent;
  color: var(--text);
  font: inherit;
  text-align: center;
  padding: 7px 4px;
  outline: none;
}
.cell textarea {
  text-align: left;
  resize: vertical;
  min-width: 120px;
}
.cell:focus-within {
  box-shadow: inset 0 0 0 2px var(--brand);
}
.cell.changed {
  background: color-mix(in srgb, var(--brand) 9%, transparent);
}
.cell.retest {
  background: color-mix(in srgb, #f59e0b 16%, transparent);
}
.cell.bad {
  background: color-mix(in srgb, var(--critical-text) 14%, transparent);
}
.dim .cell:not(.retest) input {
  opacity: 0.35;
}
.foot td {
  background: var(--surface-2);
  font-weight: 600;
}
.foot td[colspan] {
  padding: 6px 8px;
  position: sticky;
  left: 0;
  z-index: 1;
}
.num {
  text-align: center;
  padding: 6px !important;
}
</style>
