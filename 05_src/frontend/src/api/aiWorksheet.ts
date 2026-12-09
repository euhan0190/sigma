/**
 * AI 학습지(문제 자동 생성) — 학원 백오피스 API.
 * 교과과정(과목·학년별 단원) → AI로 문항 생성(또는 첨부 파일 분석) → 학생에게 보내기 → 포털 제출 → 자동·수동 채점.
 * 백엔드: /api/v1/academy/curriculum, /worksheets, /worksheet-assignments, /worksheet-files
 */
import { reactive } from 'vue'
import { del, get, getBlob, isReal, post, postForm, put, respond } from './client'
import { db, nextId } from './mock/db'
import { academyLlmMock, mockKeySource } from './academyLlm'
import type { KeySource } from './llmAdmin'

const REAL = isReal('learning')

// =====================================================================
// 값·타입
// =====================================================================
export type Level = 'EASY' | 'MEDIUM' | 'HARD' | 'MIXED'
export type QuestionType = 'MULTIPLE_CHOICE' | 'SHORT_ANSWER' | 'ESSAY'
export type AnswerMode = 'TEXT' | 'IMAGE'
export type AssignmentStatus = 'SENT' | 'SUBMITTED' | 'GRADED'
export type WorksheetSource = 'CURRICULUM' | 'FILE'

export const LEVEL_LABEL: Record<Level, string> = { EASY: '쉬움', MEDIUM: '보통', HARD: '어려움', MIXED: '섞어서' }
export const QUESTION_TYPE_LABEL: Record<QuestionType, string> = { MULTIPLE_CHOICE: '객관식', SHORT_ANSWER: '단답형', ESSAY: '서술형' }
export const ANSWER_MODE_LABEL: Record<AnswerMode, string> = { TEXT: '문항별 글자 답 (자동 채점)', IMAGE: '풀이 사진 제출 (선생님 채점)' }
export const ASSIGNMENT_STATUS: Record<AssignmentStatus, { label: string; tone: 'neutral' | 'info' | 'good' }> = {
  SENT: { label: '미제출', tone: 'neutral' },
  SUBMITTED: { label: '채점 대기', tone: 'info' },
  GRADED: { label: '채점 완료', tone: 'good' },
}

export interface CurriculumUnit {
  id: string
  subjectId: string
  subjectName: string
  grade: string
  /** 학기 (1·2). 진도표 단위 — 없으면 학기 구분 없음 */
  semester?: number | null
  /** 진도표 이름 (엑셀 시트 이름) */
  courseName?: string | null
  sortOrder: number
  title: string
  description: string | null
}

export interface AiUsage {
  month: string
  usedTokens: number
  includedTokens: number | null
  overagePolicy: 'BLOCK' | 'CHARGE'
  overageTokens: number
  remainingTokens: number | null
  blocked: boolean
}

export interface AiStatus {
  available: boolean
  provider: string | null
  providerLabel: string | null
  model: string | null
  supportsFiles: boolean
  supportsImages: boolean
  message: string | null
  /** 쓰일 키: TENANT = 학원 설정의 학원 키(운영사 한도·과금 없음), PLATFORM = 운영사 공용 키, null = 사용 불가 */
  keySource: KeySource | null
  /** 운영사 공용 키 사용량·한도 (keySource = PLATFORM일 때만) */
  usage?: AiUsage | null
}

export interface Question {
  id?: string
  no?: number
  type: QuestionType
  stem: string
  choices: string[] | null
  answer: string
  explanation: string | null
  level: Exclude<Level, 'MIXED'> | null
  points: number
}

export interface WorksheetRow {
  id: string
  title: string
  subjectName: string
  grade: string
  level: Level
  source: WorksheetSource
  questionCount: number
  totalPoints: number
  createdAt: string
  createdBy: string
  sentCount: number
  submittedCount: number
  gradedCount: number
}

export interface WorksheetDetail {
  id: string
  title: string
  subjectId: string
  subjectName: string
  grade: string
  level: Level
  source: WorksheetSource
  sourceFileName: string | null
  units: { id: string; title: string }[]
  instructions: string | null
  provider: string | null
  model: string | null
  createdAt: string
  createdBy: string
  sentCount: number
  questions: Question[]
}

export interface AssignmentRow {
  id: string
  worksheetId: string
  worksheetTitle: string
  studentId: string
  studentName: string
  grade: string
  answerMode: AnswerMode
  status: AssignmentStatus
  sentAt: string
  dueOn: string | null
  submittedAt: string | null
  gradedAt: string | null
  score: number | null
  maxScore: number
  autoGraded: boolean
}

export interface FileRef {
  id: string
  fileName: string
  contentType: string
  size: number
}

export interface AssignmentDetail extends AssignmentRow {
  feedback: string | null
  files: FileRef[]
  questions: (Required<Pick<Question, 'id' | 'no'>> &
    Omit<Question, 'id' | 'no' | 'level'> & { response: { answerText: string | null; isCorrect: boolean | null; score: number | null } | null })[]
}

export interface GenerateInput {
  mode: 'CURRICULUM' | 'FILE'
  subjectId: string
  grade: string
  unitIds: string[]
  count: number
  level: Level
  types: QuestionType[]
  instructions?: string
  title?: string
  file?: File | null
}

// =====================================================================
// 채점 규칙 (서버와 같게: 객관식 번호 비교, 단답형은 공백·대소문자 무시, 숫자는 값으로 비교, '|'로 여러 정답)
// =====================================================================
function toNumber(s: string): number | null {
  const t = s.replace(/,/g, '')
  const frac = /^(-?\d+(?:\.\d+)?)\/(-?\d+(?:\.\d+)?)$/.exec(t)
  if (frac) {
    const d = Number(frac[2])
    return d === 0 ? null : Number(frac[1]) / d
  }
  return /^-?\d+(?:\.\d+)?$/.test(t) ? Number(t) : null
}
function normalize(s: string): string {
  return s
    .normalize('NFKC')
    .replace(/\s+/g, '')
    .toLowerCase()
}
/** 자동 채점: 서술형은 null(선생님 채점) */
export function autoGrade(type: QuestionType, answer: string, response: string | null): boolean | null {
  if (type === 'ESSAY') return null
  const given = normalize(response ?? '')
  if (!given) return false
  if (type === 'MULTIPLE_CHOICE') return given.replace(/[^\d]/g, '') === normalize(answer).replace(/[^\d]/g, '')
  return answer.split('|').some((alt) => {
    const want = normalize(alt)
    const a = toNumber(want)
    const b = toNumber(given)
    return a !== null && b !== null ? Math.abs(a - b) < 1e-9 : want === given
  })
}

// =====================================================================
// 예시 데이터 (npm run dev)
// =====================================================================
const MATH_UNITS: Record<string, string[]> = {
  초1: ['9까지의 수', '여러 가지 모양', '덧셈과 뺄셈', '비교하기', '50까지의 수'],
  초2: ['세 자리 수', '여러 가지 도형', '덧셈과 뺄셈', '길이 재기', '분류하기', '곱셈'],
  초3: ['덧셈과 뺄셈', '평면도형', '나눗셈', '곱셈', '길이와 시간', '분수와 소수'],
  초4: ['큰 수', '각도', '곱셈과 나눗셈', '평면도형의 이동', '막대그래프', '규칙 찾기'],
  초5: ['자연수의 혼합 계산', '약수와 배수', '규칙과 대응', '약분과 통분', '분수의 덧셈과 뺄셈', '다각형의 둘레와 넓이'],
  초6: ['분수의 나눗셈', '각기둥과 각뿔', '소수의 나눗셈', '비와 비율', '여러 가지 그래프', '직육면체의 부피와 겉넓이'],
  중1: ['소인수분해', '정수와 유리수', '문자와 식', '일차방정식', '좌표평면과 그래프', '기본 도형', '평면도형과 입체도형', '자료의 정리와 해석'],
  중2: ['유리수와 순환소수', '식의 계산', '일차부등식', '연립일차방정식', '일차함수와 그래프', '삼각형과 사각형의 성질', '도형의 닮음', '확률'],
  중3: ['제곱근과 실수', '다항식의 곱셈과 인수분해', '이차방정식', '이차함수', '삼각비', '원의 성질', '통계'],
  고1: ['다항식의 연산', '나머지정리와 인수분해', '복소수와 이차방정식', '이차방정식과 이차함수', '여러 가지 방정식과 부등식', '경우의 수', '도형의 방정식', '집합과 명제', '함수'],
  고2: ['지수와 로그', '지수함수와 로그함수', '삼각함수', '수열', '함수의 극한과 연속', '미분', '적분'],
  고3: ['순열과 조합', '확률', '통계', '수열의 극한', '여러 가지 미분법', '여러 가지 적분법'],
}
const GRADE_ORDER = Object.keys(MATH_UNITS)

interface MockWorksheet extends WorksheetDetail {}
interface MockAssignment {
  id: string
  worksheetId: string
  studentId: string
  answerMode: AnswerMode
  status: AssignmentStatus
  sentAt: string
  dueOn: string | null
  submittedAt: string | null
  gradedAt: string | null
  score: number | null
  autoGraded: boolean
  feedback: string | null
  answers: Record<string, { answerText: string | null; isCorrect: boolean | null; score: number | null }>
  fileIds: string[]
}

/** 예시 데이터 저장소 (포털 예시 API도 같이 쓴다) */
export const mock = reactive({
  curriculum: [] as CurriculumUnit[],
  worksheets: [] as MockWorksheet[],
  assignments: [] as MockAssignment[],
  files: {} as Record<string, FileRef & { blob: Blob }>,
  usedTokens: 184_000,
})
const mathSubject = db.subjects.find((s) => s.name === '수학')
if (mathSubject) {
  for (const [grade, titles] of Object.entries(MATH_UNITS)) {
    titles.forEach((title, i) => mock.curriculum.push({ id: nextId('cu'), subjectId: mathSubject.id, subjectName: mathSubject.name, grade, sortOrder: i + 1, title, description: null }))
  }
}

const subjectName = (id: string) => db.subjects.find((s) => s.id === id)?.name ?? '-'
const studentOf = (id: string) => db.students.find((s) => s.id === id)
const sortUnits = (a: CurriculumUnit, b: CurriculumUnit) =>
  a.subjectName.localeCompare(b.subjectName) || GRADE_ORDER.indexOf(a.grade) - GRADE_ORDER.indexOf(b.grade) || a.sortOrder - b.sortOrder

function rand(min: number, max: number) {
  return Math.floor(Math.random() * (max - min + 1)) + min
}
function fakeQuestion(type: QuestionType, unit: string, level: Exclude<Level, 'MIXED'>, i: number): Question {
  const a = rand(2, level === 'HARD' ? 40 : 12)
  const b = rand(2, level === 'HARD' ? 30 : 9)
  const c = rand(1, 9)
  const value = a * b - c
  if (type === 'MULTIPLE_CHOICE') {
    const options = [...new Set([value, value + 1, value - 2, value + b, value - a])].slice(0, 5)
    while (options.length < 5) options.push(value + options.length * 3)
    const shuffled = options.sort(() => Math.random() - 0.5)
    return {
      type,
      stem: `[${unit}] ${i}. 다음 식의 값으로 옳은 것은?\n\n${a} × ${b} − ${c}`,
      choices: shuffled.map(String),
      answer: String(shuffled.indexOf(value) + 1),
      explanation: `곱셈을 먼저 계산합니다. ${a} × ${b} = ${a * b}, ${a * b} − ${c} = ${value}`,
      level,
      points: 1,
    }
  }
  if (type === 'SHORT_ANSWER') {
    return {
      type,
      stem: `[${unit}] ${i}. 어떤 수에 ${b}를 곱하고 ${c}를 뺐더니 ${value}가 되었습니다. 어떤 수를 구하세요.`,
      choices: null,
      answer: String(a),
      explanation: `어떤 수를 □라 하면 □ × ${b} − ${c} = ${value} 이므로 □ × ${b} = ${value + c}, □ = ${a}`,
      level,
      points: 1,
    }
  }
  return {
    type,
    stem: `[${unit}] ${i}. ${a}명이 ${b}개씩 사탕을 가지고 있다가 모두 ${c}개를 먹었습니다. 남은 사탕은 몇 개인지 풀이 과정과 함께 쓰세요.`,
    choices: null,
    answer: `${a} × ${b} − ${c} = ${value}, 답: ${value}개`,
    explanation: '전체 개수를 곱셈으로 구한 뒤 먹은 개수를 뺍니다.',
    level,
    points: 2,
  }
}

function rowOf(w: MockWorksheet): WorksheetRow {
  const as = mock.assignments.filter((a) => a.worksheetId === w.id)
  return {
    id: w.id,
    title: w.title,
    subjectName: w.subjectName,
    grade: w.grade,
    level: w.level,
    source: w.source,
    questionCount: w.questions.length,
    totalPoints: w.questions.reduce((s, q) => s + q.points, 0),
    createdAt: w.createdAt,
    createdBy: w.createdBy,
    sentCount: as.length,
    submittedCount: as.filter((a) => a.status !== 'SENT').length,
    gradedCount: as.filter((a) => a.status === 'GRADED').length,
  }
}
function detailOf(w: MockWorksheet): WorksheetDetail {
  return { ...w, sentCount: mock.assignments.filter((a) => a.worksheetId === w.id).length }
}
export function mockAssignmentRow(a: MockAssignment): AssignmentRow {
  const w = mock.worksheets.find((x) => x.id === a.worksheetId)!
  const s = studentOf(a.studentId)
  return {
    id: a.id,
    worksheetId: w.id,
    worksheetTitle: w.title,
    studentId: a.studentId,
    studentName: s?.name ?? '-',
    grade: s?.grade ?? '',
    answerMode: a.answerMode,
    status: a.status,
    sentAt: a.sentAt,
    dueOn: a.dueOn,
    submittedAt: a.submittedAt,
    gradedAt: a.gradedAt,
    score: a.score,
    maxScore: w.questions.reduce((sum, q) => sum + q.points, 0),
    autoGraded: a.autoGraded,
  }
}
function assignmentDetailOf(a: MockAssignment): AssignmentDetail {
  const w = mock.worksheets.find((x) => x.id === a.worksheetId)!
  return {
    ...mockAssignmentRow(a),
    feedback: a.feedback,
    files: a.fileIds.map((id) => mock.files[id]).filter(Boolean).map(({ id, fileName, contentType, size }) => ({ id, fileName, contentType, size })),
    questions: w.questions.map((q) => ({
      id: q.id!,
      no: q.no!,
      type: q.type,
      stem: q.stem,
      choices: q.choices,
      answer: q.answer,
      explanation: q.explanation,
      points: q.points,
      response: a.status === 'SENT' ? null : (a.answers[q.id!] ?? { answerText: null, isCorrect: null, score: null }),
    })),
  }
}
function numberQuestions(questions: Question[]): Question[] {
  return questions.map((q, i) => ({ ...q, id: q.id ?? nextId('q'), no: i + 1, points: Math.max(0, Math.round(q.points || 1)) }))
}

// =====================================================================
// 교과과정
// =====================================================================
export function listCurriculum(subjectId?: string): Promise<CurriculumUnit[]> {
  if (REAL) return get(`/academy/curriculum${subjectId ? `?subjectId=${subjectId}` : ''}`)
  return respond(mock.curriculum.filter((u) => !subjectId || u.subjectId === subjectId).sort(sortUnits), 80)
}

export function createCurriculumUnit(input: { subjectId: string; grade: string; semester?: number | null; courseName?: string | null; title: string; description?: string | null }): Promise<string> {
  if (REAL) return post<string>('/academy/curriculum', input)
  const last = Math.max(0, ...mock.curriculum.filter((u) => u.subjectId === input.subjectId && u.grade === input.grade).map((u) => u.sortOrder))
  const id = nextId('cu')
  mock.curriculum.push({ id, subjectId: input.subjectId, subjectName: subjectName(input.subjectId), grade: input.grade, semester: input.semester ?? null, courseName: input.courseName ?? null, sortOrder: last + 1, title: input.title, description: input.description ?? null })
  return respond(id, 80)
}

export function updateCurriculumUnit(id: string, input: { grade: string; title: string; description?: string | null; sortOrder?: number }): Promise<void> {
  if (REAL) return put(`/academy/curriculum/${id}`, input)
  const u = mock.curriculum.find((x) => x.id === id)!
  Object.assign(u, { grade: input.grade, title: input.title, description: input.description ?? null, ...(input.sortOrder !== undefined ? { sortOrder: input.sortOrder } : {}) })
  return respond(undefined, 60)
}

export function deleteCurriculumUnit(id: string): Promise<void> {
  if (REAL) return del(`/academy/curriculum/${id}`)
  mock.curriculum = mock.curriculum.filter((u) => u.id !== id)
  return respond(undefined, 60)
}

// =====================================================================
// AI 상태·생성
// =====================================================================
/** 예시: 운영사 공용 키 이번 달 사용량 (STANDARD 요금제 기준) */
export function mockSharedUsage(): AiUsage {
  const included = 1_000_000
  return {
    month: new Date().toISOString().slice(0, 7),
    usedTokens: mock.usedTokens,
    includedTokens: included,
    overagePolicy: 'CHARGE',
    overageTokens: Math.max(0, mock.usedTokens - included),
    remainingTokens: Math.max(0, included - mock.usedTokens),
    blocked: false,
  }
}

export function getAiStatus(): Promise<AiStatus> {
  if (REAL) return get('/academy/worksheets/ai-status')
  const source = mockKeySource()
  if (!source) {
    return respond({ available: false, provider: null, providerLabel: null, model: null, supportsFiles: false, supportsImages: false, keySource: null, message: '학원 설정 > AI 연동에서 API 키를 등록하세요.', usage: null })
  }
  const own = source === 'TENANT' ? academyLlmMock.providers.find((p) => p.provider === academyLlmMock.active)! : null
  return respond({
    available: true,
    provider: own?.provider ?? 'CLAUDE',
    providerLabel: own?.label ?? 'Claude(Anthropic)',
    model: own?.model ?? 'claude-opus-5-5',
    supportsFiles: own?.supportsFiles ?? true,
    supportsImages: own?.supportsImages ?? true,
    keySource: source,
    message: null,
    usage: source === 'PLATFORM' ? mockSharedUsage() : null,
  })
}

export function generateWorksheet(input: GenerateInput): Promise<WorksheetDetail> {
  if (REAL) {
    return postForm<WorksheetDetail>('/academy/worksheets/generate', {
      mode: input.mode,
      subjectId: input.subjectId,
      grade: input.grade,
      unitIds: input.mode === 'CURRICULUM' ? input.unitIds : [],
      count: input.count,
      level: input.level,
      types: input.types,
      instructions: input.instructions?.trim() || null,
      title: input.title?.trim() || null,
      file: input.mode === 'FILE' ? (input.file ?? null) : null,
    })
  }
  const units = mock.curriculum.filter((u) => input.unitIds.includes(u.id))
  const unitTitles = input.mode === 'FILE' ? [input.file?.name ?? '첨부 자료'] : units.map((u) => u.title)
  const levels: Exclude<Level, 'MIXED'>[] = input.level === 'MIXED' ? ['EASY', 'MEDIUM', 'HARD'] : [input.level]
  const questions = numberQuestions(
    Array.from({ length: input.count }, (_, i) => fakeQuestion(input.types[i % input.types.length]!, unitTitles[i % unitTitles.length] ?? '단원', levels[i % levels.length]!, i + 1)),
  )
  const spent = 1200 + input.count * 380
  if (mockKeySource() === 'TENANT') {
    academyLlmMock.ownCalls++
    academyLlmMock.ownTokens += spent
  } else mock.usedTokens += spent
  const w: MockWorksheet = {
    id: nextId('ws'),
    title: input.title?.trim() || `${input.grade} ${subjectName(input.subjectId)} · ${unitTitles.slice(0, 2).join(', ')}${unitTitles.length > 2 ? ' 외' : ''} (${input.count}문항)`,
    subjectId: input.subjectId,
    subjectName: subjectName(input.subjectId),
    grade: input.grade,
    level: input.level,
    source: input.mode,
    sourceFileName: input.mode === 'FILE' ? (input.file?.name ?? null) : null,
    units: units.map((u) => ({ id: u.id, title: u.title })),
    instructions: input.instructions?.trim() || null,
    provider: 'CLAUDE',
    model: 'claude-opus-5-5',
    createdAt: new Date().toISOString(),
    createdBy: '김지훈',
    sentCount: 0,
    questions,
  }
  mock.worksheets.unshift(w)
  return respond(detailOf(w), 1600)
}

// =====================================================================
// 학습지
// =====================================================================
export function listWorksheets(): Promise<WorksheetRow[]> {
  if (REAL) return get('/academy/worksheets')
  return respond(mock.worksheets.map(rowOf))
}

export function getWorksheet(id: string): Promise<WorksheetDetail> {
  if (REAL) return get(`/academy/worksheets/${id}`)
  const w = mock.worksheets.find((x) => x.id === id)
  return w ? respond(detailOf(w)) : Promise.reject(new Error('학습지를 찾을 수 없습니다.'))
}

export function saveWorksheet(id: string, input: { title: string; questions: Question[] }): Promise<WorksheetDetail> {
  const questions = input.questions.map(({ type, stem, choices, answer, explanation, level, points }) => ({
    type,
    stem,
    choices: type === 'MULTIPLE_CHOICE' ? choices : null,
    answer,
    explanation: explanation || null,
    level,
    points,
  }))
  if (REAL) return put(`/academy/worksheets/${id}`, { title: input.title, questions })
  const w = mock.worksheets.find((x) => x.id === id)!
  if (mock.assignments.some((a) => a.worksheetId === id)) return Promise.reject(new Error('이미 보낸 학습지는 문항을 바꿀 수 없습니다. 복사해서 고치세요.'))
  w.title = input.title
  w.questions = numberQuestions(questions)
  return respond(detailOf(w), 120)
}

export function copyWorksheet(id: string): Promise<WorksheetDetail> {
  if (REAL) return post(`/academy/worksheets/${id}/copy`)
  const w = mock.worksheets.find((x) => x.id === id)!
  const copy: MockWorksheet = JSON.parse(JSON.stringify(w))
  copy.id = nextId('ws')
  copy.title = `${w.title} (복사)`
  copy.createdAt = new Date().toISOString()
  copy.questions = numberQuestions(copy.questions.map((q) => ({ ...q, id: undefined })))
  mock.worksheets.unshift(copy)
  return respond(detailOf(copy))
}

export function deleteWorksheet(id: string): Promise<void> {
  if (REAL) return del(`/academy/worksheets/${id}`)
  if (mock.assignments.some((a) => a.worksheetId === id && a.status !== 'SENT')) return Promise.reject(new Error('제출된 답안이 있는 학습지는 삭제할 수 없습니다.'))
  mock.assignments = mock.assignments.filter((a) => a.worksheetId !== id)
  mock.worksheets = mock.worksheets.filter((w) => w.id !== id)
  return respond(undefined)
}

export function sendWorksheet(id: string, input: { studentIds: string[]; answerMode: AnswerMode; dueOn: string | null }): Promise<{ sent: number; skipped: number }> {
  if (REAL) return post(`/academy/worksheets/${id}/send`, input)
  let sent = 0
  let skipped = 0
  for (const studentId of input.studentIds) {
    if (mock.assignments.some((a) => a.worksheetId === id && a.studentId === studentId)) {
      skipped++
      continue
    }
    mock.assignments.unshift({
      id: nextId('wa'),
      worksheetId: id,
      studentId,
      answerMode: input.answerMode,
      status: 'SENT',
      sentAt: new Date().toISOString(),
      dueOn: input.dueOn,
      submittedAt: null,
      gradedAt: null,
      score: null,
      autoGraded: false,
      feedback: null,
      answers: {},
      fileIds: [],
    })
    sent++
  }
  return respond({ sent, skipped }, 200)
}

export function listWorksheetAssignments(worksheetId: string): Promise<AssignmentRow[]> {
  if (REAL) return get(`/academy/worksheets/${worksheetId}/assignments`)
  return respond(mock.assignments.filter((a) => a.worksheetId === worksheetId).map(mockAssignmentRow))
}

// =====================================================================
// 제출·채점
// =====================================================================
export function listAssignments(filter: { status?: AssignmentStatus | null; worksheetId?: string | null } = {}): Promise<AssignmentRow[]> {
  if (REAL) {
    const q = new URLSearchParams()
    if (filter.status) q.set('status', filter.status)
    if (filter.worksheetId) q.set('worksheetId', filter.worksheetId)
    return get(`/academy/worksheet-assignments${q.size ? `?${q}` : ''}`)
  }
  return respond(
    mock.assignments
      .filter((a) => (!filter.status || a.status === filter.status) && (!filter.worksheetId || a.worksheetId === filter.worksheetId))
      .map(mockAssignmentRow)
      .sort((a, b) => (b.submittedAt ?? '').localeCompare(a.submittedAt ?? '') || b.sentAt.localeCompare(a.sentAt)),
  )
}

export function getAssignment(id: string): Promise<AssignmentDetail> {
  if (REAL) return get(`/academy/worksheet-assignments/${id}`)
  const a = mock.assignments.find((x) => x.id === id)
  return a ? respond(assignmentDetailOf(a)) : Promise.reject(new Error('제출 내역을 찾을 수 없습니다.'))
}

export function gradeAssignment(id: string, input: { scores: { questionId: string; score: number }[]; feedback: string | null }): Promise<AssignmentDetail> {
  if (REAL) return put(`/academy/worksheet-assignments/${id}/grade`, input)
  const a = mock.assignments.find((x) => x.id === id)!
  const w = mock.worksheets.find((x) => x.id === a.worksheetId)!
  for (const s of input.scores) {
    const q = w.questions.find((x) => x.id === s.questionId)!
    const prev = a.answers[s.questionId] ?? { answerText: null, isCorrect: null, score: null }
    a.answers[s.questionId] = { ...prev, score: s.score, isCorrect: prev.isCorrect ?? (s.score >= q.points ? true : s.score === 0 ? false : null) }
  }
  a.score = Object.values(a.answers).reduce((sum, r) => sum + (r.score ?? 0), 0)
  a.feedback = input.feedback
  a.status = 'GRADED'
  a.gradedAt = new Date().toISOString()
  return respond(assignmentDetailOf(a))
}

export function cancelAssignment(id: string): Promise<void> {
  if (REAL) return del(`/academy/worksheet-assignments/${id}`)
  const a = mock.assignments.find((x) => x.id === id)
  if (a && a.status !== 'SENT') return Promise.reject(new Error('이미 제출한 학습지는 취소할 수 없습니다.'))
  mock.assignments = mock.assignments.filter((x) => x.id !== id)
  return respond(undefined)
}

/** 제출 사진 등 첨부 파일 (인증 필요 → Blob) */
export function getWorksheetFile(fileId: string): Promise<Blob> {
  if (REAL) return getBlob(`/academy/worksheet-files/${fileId}`)
  const f = mock.files[fileId]
  return f ? Promise.resolve(f.blob) : Promise.reject(new Error('파일을 찾을 수 없습니다.'))
}
