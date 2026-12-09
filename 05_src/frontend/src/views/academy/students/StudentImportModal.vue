<script setup lang="ts">
import { computed, h, ref, watch } from 'vue'
import { NAlert, NButton, NDataTable, NModal, NTag, useMessage, type DataTableColumns } from 'naive-ui'
import { CircleAlert, CircleCheck, FileSpreadsheet, Upload } from '@lucide/vue'
import readXlsxFile from 'read-excel-file/browser'
import writeXlsxFile from 'write-excel-file/browser'
import { importStudents, type StudentImportRow } from '@/api/academy'

/**
 * 학생 엑셀 일괄 등록 (FR-AC-010).
 * 샘플 양식(.xlsx)을 내려받아 작성 → 파일 선택 → 미리보기에서 행별 오류 확인 → 등록.
 * 화면에서 먼저 검사하고, 서버가 같은 규칙으로 다시 검사한다(한 행이라도 틀리면 전체 취소).
 */
const show = defineModel<boolean>('show', { required: true })
const emit = defineEmits<{ imported: [count: number] }>()
const message = useMessage()

const MAX_ROWS = 500
const EXAMPLE_MARK = '(예시)'

interface ColumnSpec {
  key: keyof Omit<StudentImportRow, 'rowNo'>
  title: string
  required?: boolean
  width: number
  rule: string
  example: [string, string]
}

/** 양식 열. 머리글 이름으로 찾으므로 열 순서를 바꿔도 된다 */
const COLUMNS: ColumnSpec[] = [
  { key: 'name', title: '학생 이름', required: true, width: 14, rule: '50자 이내', example: [`${EXAMPLE_MARK} 김민준`, `${EXAMPLE_MARK} 이서연`] },
  { key: 'grade', title: '학년', width: 8, rule: '예: 초5, 중2, 고1 (10자 이내)', example: ['중2', '초5'] },
  { key: 'schoolName', title: '학교', width: 16, rule: '100자 이내', example: ['역삼중학교', '도곡초등학교'] },
  { key: 'gender', title: '성별', width: 8, rule: '남 / 여 (비워도 됨)', example: ['남', '여'] },
  { key: 'phone', title: '학생 연락처', width: 16, rule: '휴대폰 번호 010-1234-5678', example: ['010-1234-5678', ''] },
  { key: 'email', title: '학생 이메일', width: 24, rule: '메일 주소 형식', example: ['minjun@example.com', ''] },
  { key: 'guardianName', title: '보호자 이름', width: 14, rule: '보호자를 적으면 연락처도 필수', example: ['김영희', '이철수'] },
  { key: 'guardianPhone', title: '보호자 연락처', width: 16, rule: '휴대폰 번호. 형제·자매는 같은 번호로 적으면 한 보호자로 연결', example: ['010-9876-5432', '010-5555-1234'] },
  { key: 'guardianRelation', title: '관계', width: 10, rule: '어머니 / 아버지 / 조부모 / 기타 (비우면 어머니)', example: ['어머니', '아버지'] },
  { key: 'memo', title: '메모', width: 30, rule: '2000자 이내', example: ['수학 심화반 희망', ''] },
]

const GENDER: Record<string, 'M' | 'F'> = { 남: 'M', 남자: 'M', M: 'M', 여: 'F', 여자: 'F', F: 'F' }
const RELATION: Record<string, StudentImportRow['guardianRelation']> = {
  어머니: 'MOTHER', 모: 'MOTHER', 엄마: 'MOTHER', MOTHER: 'MOTHER',
  아버지: 'FATHER', 부: 'FATHER', 아빠: 'FATHER', FATHER: 'FATHER',
  조부모: 'GRANDPARENT', 할머니: 'GRANDPARENT', 할아버지: 'GRANDPARENT', GRANDPARENT: 'GRANDPARENT',
  기타: 'OTHER', OTHER: 'OTHER',
}
const PHONE = /^01\d-?\d{3,4}-?\d{4}$/
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/

interface Parsed {
  row: StudentImportRow
  errors: string[]
}

const fileName = ref('')
const parsed = ref<Parsed[]>([])
const fileError = ref('')
const saving = ref(false)
const input = ref<HTMLInputElement | null>(null)

const valid = computed(() => parsed.value.filter((p) => !p.errors.length))
const invalid = computed(() => parsed.value.filter((p) => p.errors.length))

watch(show, (v) => {
  if (!v) reset()
})
function reset() {
  fileName.value = ''
  parsed.value = []
  fileError.value = ''
  if (input.value) input.value.value = ''
}

// ------------------------------------------------------------ 샘플 양식
async function downloadSample() {
  const head = COLUMNS.map((c) => ({
    value: c.required ? `${c.title} *` : c.title,
    fontWeight: 'bold' as const,
    backgroundColor: c.required ? '#FDE68A' : '#E0E7FF',
    align: 'center' as const,
  }))
  const examples = [0, 1].map((i) => COLUMNS.map((c) => ({ value: c.example[i], type: String, color: '#6B7280' })))
  const guide = [
    [
      { value: '열', fontWeight: 'bold' as const, backgroundColor: '#E0E7FF' },
      { value: '필수', fontWeight: 'bold' as const, backgroundColor: '#E0E7FF' },
      { value: '작성 방법', fontWeight: 'bold' as const, backgroundColor: '#E0E7FF' },
    ],
    ...COLUMNS.map((c) => [{ value: c.title }, { value: c.required ? '필수' : '' }, { value: c.rule }]),
    [],
    [{ value: '주의 사항', fontWeight: 'bold' as const }],
    [{ value: `· 첫 행(머리글)은 지우거나 이름을 바꾸지 마세요. 열 순서는 바꿔도 됩니다.` }],
    [{ value: `· 학생 이름이 '${EXAMPLE_MARK}'로 시작하는 예시 행은 등록되지 않습니다. 지우고 작성해도 됩니다.` }],
    [{ value: `· 한 번에 ${MAX_ROWS}명까지 올릴 수 있습니다. 이름과 보호자 연락처가 같은 학생이 이미 있으면 중복으로 거부합니다.` }],
    [{ value: '· 반 배정과 수강료는 등록 후 학생 상세 화면에서 정합니다.' }],
  ]
  await writeXlsxFile([
    { sheet: '학생 등록', data: [head, ...examples], columns: COLUMNS.map((c) => ({ width: c.width })), stickyRowsCount: 1 },
    { sheet: '작성 안내', data: guide, columns: [{ width: 16 }, { width: 8 }, { width: 70 }] },
  ]).toFile('학생_일괄등록_양식.xlsx')
}

// ------------------------------------------------------------ 파일 읽기
async function onFile(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  if (!file) return
  reset()
  fileName.value = file.name
  try {
    const table = /\.csv$/i.test(file.name) ? parseCsv(await file.text()) : await readXlsx(file)
    parsed.value = toRows(table)
    if (!parsed.value.length) fileError.value = '등록할 학생이 없습니다. 예시 행 아래에 학생을 적었는지 확인하세요.'
  } catch (err) {
    parsed.value = []
    fileError.value = err instanceof Error ? err.message : '파일을 읽지 못했습니다.'
  }
}

async function readXlsx(file: File): Promise<string[][]> {
  const sheets = await readXlsxFile(file).catch(() => {
    throw new Error('엑셀 파일을 읽지 못했습니다. .xlsx 또는 .csv 파일인지 확인하세요.')
  })
  const sheet = sheets.find((s) => s.sheet === '학생 등록') ?? sheets[0]
  return (sheet?.data ?? []).map((r) => r.map(cell))
}

/** 셀 값을 문자열로. 숫자로 저장된 휴대폰 번호(1012345678)는 앞의 0을 되살린다 */
function cell(v: unknown): string {
  if (v == null) return ''
  if (typeof v === 'number') {
    const s = String(v)
    return /^1\d{8,9}$/.test(s) ? '0' + s : s
  }
  if (v instanceof Date) return v.toISOString().slice(0, 10)
  return String(v).trim()
}

function parseCsv(text: string): string[][] {
  const rows: string[][] = []
  let row: string[] = []
  let field = ''
  let quoted = false
  const src = text.replace(/^﻿/, '')
  for (let i = 0; i < src.length; i++) {
    const ch = src[i]
    if (quoted) {
      if (ch === '"' && src[i + 1] === '"') {
        field += '"'
        i++
      } else if (ch === '"') quoted = false
      else field += ch
    } else if (ch === '"') quoted = true
    else if (ch === ',') {
      row.push(field)
      field = ''
    } else if (ch === '\n' || ch === '\r') {
      if (ch === '\r' && src[i + 1] === '\n') i++
      row.push(field)
      rows.push(row)
      row = []
      field = ''
    } else field += ch
  }
  if (field || row.length) {
    row.push(field)
    rows.push(row)
  }
  return rows.map((r) => r.map((c) => cell(c)))
}

const normalizeTitle = (s: string) => s.replace(/[\s*]/g, '')

function toRows(table: string[][]): Parsed[] {
  const headerIndex = table.findIndex((r) => r.some((c) => normalizeTitle(c) === '학생이름'))
  if (headerIndex < 0) throw new Error("양식이 맞지 않습니다. '학생 이름' 머리글이 있는 샘플 양식을 내려받아 작성하세요.")
  const header = table[headerIndex].map(normalizeTitle)
  const index = Object.fromEntries(COLUMNS.map((c) => [c.key, header.indexOf(normalizeTitle(c.title))])) as Record<ColumnSpec['key'], number>
  const out: Parsed[] = []
  table.slice(headerIndex + 1).forEach((r, i) => {
    const get = (k: ColumnSpec['key']) => (index[k] >= 0 ? (r[index[k]] ?? '').trim() : '')
    if (COLUMNS.every((c) => !get(c.key))) return
    if (get('name').startsWith(EXAMPLE_MARK)) return
    const errors: string[] = []
    const genderText = get('gender')
    const relationText = get('guardianRelation')
    const row: StudentImportRow = {
      rowNo: headerIndex + i + 2,
      name: get('name'),
      grade: get('grade'),
      schoolName: get('schoolName'),
      gender: genderText ? (GENDER[genderText.toUpperCase()] ?? '') : '',
      phone: get('phone'),
      email: get('email'),
      guardianName: get('guardianName'),
      guardianPhone: get('guardianPhone'),
      guardianRelation: relationText ? (RELATION[relationText.toUpperCase()] ?? '') : '',
      memo: get('memo'),
    }
    if (!row.name) errors.push('학생 이름을 입력하세요')
    else if (row.name.length > 50) errors.push('학생 이름은 50자 이내')
    if (row.grade.length > 10) errors.push('학년은 10자 이내')
    if (row.schoolName.length > 100) errors.push('학교는 100자 이내')
    if (genderText && !row.gender) errors.push("성별은 '남' 또는 '여'")
    if (row.phone && !PHONE.test(row.phone)) errors.push('학생 연락처 형식이 아닙니다')
    if (row.email && !EMAIL.test(row.email)) errors.push('학생 이메일 형식이 아닙니다')
    if (row.guardianPhone && !row.guardianName) errors.push('보호자 이름을 입력하세요')
    if (row.guardianName && !row.guardianPhone) errors.push('보호자 연락처를 입력하세요')
    if (row.guardianName.length > 50) errors.push('보호자 이름은 50자 이내')
    if (row.guardianPhone && !PHONE.test(row.guardianPhone)) errors.push('보호자 연락처 형식이 아닙니다')
    if (relationText && !row.guardianRelation) errors.push('관계는 어머니·아버지·조부모·기타')
    if (row.memo.length > 2000) errors.push('메모는 2000자 이내')
    out.push({ row, errors })
  })
  const seen = new Map<string, number>()
  for (const p of out) {
    if (!p.row.guardianPhone || !p.row.name) continue
    const key = `${p.row.name}|${p.row.guardianPhone.replace(/\D/g, '')}`
    const first = seen.get(key)
    if (first) p.errors.push(`${first}행과 같은 학생(이름·보호자 연락처)`)
    else seen.set(key, p.row.rowNo)
  }
  if (out.length > MAX_ROWS) throw new Error(`한 번에 ${MAX_ROWS}명까지 올릴 수 있습니다. (파일에 ${out.length}명)`)
  return out
}

// ------------------------------------------------------------ 등록
async function submit() {
  if (!valid.value.length) return
  saving.value = true
  try {
    const { created } = await importStudents(valid.value.map((p) => p.row))
    message.success(`${created}명을 등록했습니다.`)
    emit('imported', created)
    show.value = false
  } catch (err) {
    fileError.value = err instanceof Error ? err.message : '등록하지 못했습니다.'
  } finally {
    saving.value = false
  }
}

const RELATION_LABEL = { MOTHER: '어머니', FATHER: '아버지', GRANDPARENT: '조부모', OTHER: '기타' } as const
const previewColumns: DataTableColumns<Parsed> = [
  { title: '행', key: 'rowNo', width: 56, render: (p) => h('span', { class: 'num muted' }, p.row.rowNo) },
  { title: '학생 이름', key: 'name', width: 110, render: (p) => p.row.name || '-' },
  { title: '학년', key: 'grade', width: 64, render: (p) => p.row.grade || '-' },
  { title: '학교', key: 'school', width: 120, render: (p) => p.row.schoolName || '-' },
  {
    title: '보호자',
    key: 'guardian',
    width: 170,
    render: (p) => (p.row.guardianName ? `${p.row.guardianName}${p.row.guardianRelation ? ` (${RELATION_LABEL[p.row.guardianRelation]})` : ''} · ${p.row.guardianPhone}` : '-'),
  },
  {
    title: '확인',
    key: 'status',
    render: (p) =>
      p.errors.length
        ? h('span', { class: 'err' }, [h(CircleAlert, { size: 14 }), p.errors.join(', ')])
        : h(NTag, { size: 'small', type: 'success', bordered: false, round: true }, () => '정상'),
  },
]
</script>

<template>
  <NModal v-model:show="show" preset="card" title="학생 엑셀 업로드" style="max-width: 920px" :mask-closable="!saving">
    <ol class="steps">
      <li>
        <b>1. 샘플 양식 내려받기</b>
        <span class="muted">머리글과 예시가 들어 있는 엑셀 양식입니다. '작성 안내' 시트에 열별 작성 방법이 있습니다.</span>
        <NButton size="small" secondary @click="downloadSample"><template #icon><FileSpreadsheet :size="15" /></template>샘플 양식 다운로드 (.xlsx)</NButton>
      </li>
      <li>
        <b>2. 학생 정보 작성</b>
        <span class="muted">한 행에 학생 한 명. '(예시)' 행은 등록되지 않습니다. 반 배정·수강료는 등록 후 학생별로 정합니다.</span>
      </li>
      <li>
        <b>3. 파일 올리기</b>
        <span class="muted">.xlsx 또는 .csv, 한 번에 {{ MAX_ROWS }}명까지</span>
        <NButton size="small" type="primary" secondary @click="input?.click()"><template #icon><Upload :size="15" /></template>파일 선택</NButton>
        <input ref="input" type="file" accept=".xlsx,.csv" hidden @change="onFile" />
      </li>
    </ol>

    <table class="spec">
      <thead>
        <tr><th>열</th><th>작성 방법</th><th>예시</th></tr>
      </thead>
      <tbody>
        <tr v-for="c in COLUMNS" :key="c.key">
          <td>{{ c.title }}<span v-if="c.required" class="req">필수</span></td>
          <td class="muted">{{ c.rule }}</td>
          <td class="muted">{{ c.example[0].replace(EXAMPLE_MARK, '').trim() || '-' }}</td>
        </tr>
      </tbody>
    </table>

    <NAlert v-if="fileError" type="error" :bordered="false" class="gap" style="white-space: pre-line">{{ fileError }}</NAlert>

    <template v-if="parsed.length">
      <div class="summary gap">
        <span class="file"><FileSpreadsheet :size="15" /> {{ fileName }}</span>
        <span>총 <b>{{ parsed.length }}</b>명</span>
        <span class="ok"><CircleCheck :size="14" /> 정상 {{ valid.length }}</span>
        <span v-if="invalid.length" class="bad"><CircleAlert :size="14" /> 오류 {{ invalid.length }}</span>
      </div>
      <NDataTable :columns="previewColumns" :data="parsed" :row-key="(p: Parsed) => p.row.rowNo" :max-height="280" size="small" :row-class-name="(p: Parsed) => (p.errors.length ? 'row-error' : '')" />
      <p v-if="invalid.length" class="muted small gap">오류가 있는 행은 등록하지 않습니다. 엑셀에서 고친 뒤 다시 올리거나, 정상인 학생만 먼저 등록할 수 있습니다.</p>
    </template>

    <template #footer>
      <div class="footer">
        <NButton :disabled="saving" @click="show = false">닫기</NButton>
        <NButton type="primary" :disabled="!valid.length" :loading="saving" @click="submit">
          {{ invalid.length ? `오류 ${invalid.length}행 빼고 ${valid.length}명 등록` : `${valid.length}명 등록` }}
        </NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.steps {
  list-style: none;
  margin: 0 0 14px;
  padding: 0;
  display: grid;
  gap: 10px;
}
.steps li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 12px;
  padding: 10px 14px;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface-2);
}
.steps li b {
  min-width: 150px;
}
.steps li .muted {
  flex: 1;
  min-width: 220px;
}
.spec {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.spec th,
.spec td {
  text-align: left;
  padding: 6px 10px;
  border-bottom: 1px solid var(--border);
}
.spec th {
  color: var(--text-2);
  font-weight: 600;
}
.req {
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 6px;
  font-size: 11px;
  color: var(--critical-text);
  border: 1px solid var(--critical-text);
}
.gap {
  margin-top: 14px;
}
.summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin-bottom: 8px;
}
.summary span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.summary .file {
  font-weight: 600;
}
.summary .ok {
  color: var(--brand);
}
.summary .bad,
.err {
  color: var(--critical-text);
}
.err {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.small {
  font-size: 12px;
}
.footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
:deep(.row-error td) {
  background: color-mix(in srgb, var(--critical-text) 6%, transparent) !important;
}
</style>
