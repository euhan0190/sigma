/**
 * 학년별 진도표 · 학생별 진도 · 단원평가 성적표 · 학원 일정 — 실제 백엔드 API
 * (com.sigma.learning.ProgressPlanController /academy/progress, com.sigma.lesson.AcademyEventController /academy/events,
 *  com.sigma.auth.PlatformAcademyController /platform/academies)
 */
import { del, get, post, put } from './client'

export type LessonKind = 'CONCEPT' | 'PRACTICE' | 'REVIEW' | 'PRINT' | 'TEST'
export const LESSON_KIND: Record<LessonKind, { label: string; tone: string }> = {
  CONCEPT: { label: '개념', tone: 'info' },
  PRACTICE: { label: '문제풀이', tone: 'neutral' },
  REVIEW: { label: '단원마무리', tone: 'warning' },
  PRINT: { label: '프린트', tone: 'neutral' },
  TEST: { label: '단원테스트', tone: 'critical' },
}

// ---------------------------------------------------------------- 진도표
export interface PlanSummary {
  subjectId: string
  subjectName: string
  grade: string
  semester: number | null
  courseName: string | null
  units: number
  lessons: number
}
export interface PlanLesson {
  id: string
  unitId: string
  sortOrder: number
  section: string | null
  content: string
  kind: LessonKind
}
export interface PlanUnit {
  id: string
  sortOrder: number
  title: string
  description: string | null
  courseName: string | null
  lessons: PlanLesson[]
}
export interface Plan {
  subjectId: string
  grade: string
  semester: number | null
  courseName: string | null
  units: PlanUnit[]
}
export interface ImportPlanInput {
  subjectId: string
  grade: string
  semester: number | null
  courseName?: string | null
  removeMissing: boolean
  units: { title: string; lessons: { section?: string | null; content: string; kind?: LessonKind | null }[] }[]
}
export interface ImportResult {
  unitsCreated: number
  unitsUpdated: number
  unitsRemoved: number
  lessonsCreated: number
  lessonsKept: number
  lessonsRemoved: number
}

const planQuery = (subjectId: string, grade: string, semester: number | null) =>
  `subjectId=${subjectId}&grade=${encodeURIComponent(grade)}${semester ? `&semester=${semester}` : ''}`

export const listPlans = (subjectId?: string) => get<PlanSummary[]>(`/academy/progress/plans${subjectId ? `?subjectId=${subjectId}` : ''}`)
export const getPlan = (subjectId: string, grade: string, semester: number | null) => get<Plan>(`/academy/progress/plan?${planQuery(subjectId, grade, semester)}`)
export const importPlan = (input: ImportPlanInput) => put<ImportResult>('/academy/progress/plan', input)
export const addLesson = (unitId: string, input: { section?: string | null; content: string; kind?: LessonKind | null }) =>
  post<string>(`/academy/progress/units/${unitId}/lessons`, input)
export const updateLesson = (id: string, input: { section?: string | null; content: string; kind?: LessonKind | null }) => put<void>(`/academy/progress/lessons/${id}`, input)
export const deleteLesson = (id: string) => del<void>(`/academy/progress/lessons/${id}`)
export const reorderLessons = (unitId: string, ids: string[]) => put<void>(`/academy/progress/units/${unitId}/lessons/order`, { ids })

// ---------------------------------------------------------------- 학생별 진도
export interface OverviewRow {
  studentId: string
  name: string
  grade: string | null
  status: string
  planGrade: string | null
  planSemester: number | null
  courseName: string | null
  done: number
  total: number
  lastContent: string | null
  lastUnit: string | null
  lastDoneOn: string | null
  averageScore: number | null
  retests: number
}
export interface StudentProgress {
  studentId: string
  name: string
  grade: string | null
  /** 진도 항목별 현재 상태 (status: 진행중·완료, doneOn: 마지막으로 공부한 날) */
  done: { lessonId: string; doneOn: string; note: string | null; status: 'IN_PROGRESS' | 'DONE'; workbookId: string | null }[]
  scores: { unitId: string; score: number | null; retest: boolean; testedOn: string | null; note: string | null }[]
}
export const progressOverview = (subjectId: string, includeInactive = false) =>
  get<OverviewRow[]>(`/academy/progress/overview?subjectId=${subjectId}&includeInactive=${includeInactive}`)
export const studentProgress = (studentId: string, subjectId: string) => get<StudentProgress>(`/academy/progress/students/${studentId}?subjectId=${subjectId}`)
export const markLessons = (studentId: string, input: { lessonIds: string[]; done: boolean; doneOn?: string | null; note?: string | null }) =>
  put<void>(`/academy/progress/students/${studentId}/lessons`, input)

// ---------------------------------------------------------------- 단원평가 성적표
export interface ScoreSheet {
  subjectId: string
  grade: string
  units: { id: string; semester: number | null; sortOrder: number; title: string }[]
  students: { id: string; name: string; grade: string | null; status: string }[]
  scores: { studentId: string; unitId: string; score: number | null; retest: boolean; note: string | null }[]
  notes: { studentId: string; achievement: string | null; note: string | null }[]
}
export interface SaveScore {
  studentId: string
  unitId: string
  score: number | null
  retest: boolean
  testedOn?: string | null
  note?: string | null
}
export const getScoreSheet = (subjectId: string, grade: string) => get<ScoreSheet>(`/academy/progress/scores?subjectId=${subjectId}&grade=${encodeURIComponent(grade)}`)
export const saveScores = (rows: SaveScore[]) => put<void>('/academy/progress/scores', rows)
export const saveCourseNotes = (input: { subjectId: string; grade: string; notes: { studentId: string; achievement: string | null; note: string | null }[] }) =>
  put<void>('/academy/progress/notes', input)

// ---------------------------------------------------------------- 학원 일정
export type EventCategory = 'HOLIDAY' | 'CLOSED' | 'EXAM' | 'EVENT' | 'TASK' | 'ETC'
export const EVENT_CATEGORY: Record<EventCategory, { label: string; color: string }> = {
  HOLIDAY: { label: '공휴일', color: '#dc2626' },
  CLOSED: { label: '휴원·방학', color: '#9333ea' },
  EXAM: { label: '시험', color: '#ea580c' },
  EVENT: { label: '행사·특강', color: '#2563eb' },
  TASK: { label: '업무', color: '#0d9488' },
  ETC: { label: '기타', color: '#6b7280' },
}
export interface AcademyEvent {
  id: string
  startsOn: string
  endsOn: string
  title: string
  category: EventCategory
  target: string | null
  memo: string | null
}
export type SaveEvent = Omit<AcademyEvent, 'id' | 'endsOn'> & { endsOn?: string | null }
export const listEvents = (from: string, to: string) => get<AcademyEvent[]>(`/academy/events?from=${from}&to=${to}`)
export const createEvent = (input: SaveEvent) => post<string>('/academy/events', input)
export const bulkEvents = (events: SaveEvent[], skipDuplicates = true) => post<{ created: number; skipped: number }>('/academy/events/bulk', { events, skipDuplicates })
export const updateEvent = (id: string, input: SaveEvent) => put<void>(`/academy/events/${id}`, input)
export const deleteEvent = (id: string) => del<void>(`/academy/events/${id}`)

// ---------------------------------------------------------------- 운영 콘솔: 학원 직접 개설
export interface CreateAcademyInput {
  loginId: string
  password: string
  ownerName: string
  email?: string | null
  phone?: string | null
  academy: { name: string; businessNo?: string | null; academyRegNo?: string | null; address?: string | null }
}
export const createAcademy = (input: CreateAcademyInput) => post<{ tenantId: string; userId: string }>('/platform/academies', input)

// ---------------------------------------------------------------- 공용
/** '초등 3-1' · '중등 2-2' · '공통수학 1' 같은 진도표 시트 이름에서 학년·학기를 읽는다 */
export function parseSheetName(name: string): { grade: string; semester: number | null } | null {
  const n = name.replace(/\s+/g, '')
  const m = n.match(/^(초등?|중등?|고등?)(\d)[-_.](\d)$/)
  if (m) return { grade: `${m[1][0]}${m[2]}`, semester: Number(m[3]) }
  const c = n.match(/^공통수학(\d)$/)
  if (c) return { grade: '고1', semester: Number(c[1]) }
  const g = n.match(/^(초|중|고)(\d)(?:학년)?$/)
  if (g) return { grade: `${g[1]}${g[2]}`, semester: null }
  return null
}

/** 진도표 표시 이름: 엑셀 시트 이름이 있으면 그것, 없으면 '초3 1학기' */
export function planLabel(p: { grade: string; semester: number | null; courseName?: string | null }) {
  return p.courseName || `${p.grade}${p.semester ? ` ${p.semester}학기` : ''}`
}

/** 학생 이름 뒤의 '(초3)' 같은 학년 표시를 뗀다 */
export const bareName = (s: string) => s.replace(/\s*\([^)]*\)\s*$/, '').trim()

// ---------------------------------------------------------------- 오늘 학습 · 문제집 · 학생 학습 리포트 (/academy/study)
export type StudyStatus = 'IN_PROGRESS' | 'DONE'
export const STUDY_STATUS: Record<StudyStatus, string> = { IN_PROGRESS: '진행중', DONE: '완료' }
export interface Workbook {
  id: string
  name: string
  sortOrder: number
  active: boolean
  uses: number
}
export interface StudyEntry {
  lessonId: string
  workbookId: string | null
  status: StudyStatus
  note: string | null
}
export const listWorkbooks = () => get<Workbook[]>('/academy/study/workbooks')
export const createWorkbook = (name: string) => post<string>('/academy/study/workbooks', { name })
export const updateWorkbook = (id: string, input: { name: string; active?: boolean; sortOrder?: number }) => put<void>(`/academy/study/workbooks/${id}`, input)
export const deleteWorkbook = (id: string) => del<void>(`/academy/study/workbooks/${id}`)
export const getStudyDay = (studentId: string, date: string) => get<StudyEntry[]>(`/academy/study/students/${studentId}/day?date=${date}`)
export const saveStudyDay = (studentId: string, input: { studiedOn: string; classLessonId?: string | null; entries: StudyEntry[] }) =>
  put<void>(`/academy/study/students/${studentId}/day`, input)

export interface StudyReport {
  student: { id: string; studentNo: string; name: string; grade: string | null; schoolName: string | null; classes: string | null }
  from: string
  to: string
  summary: { studyDays: number; entries: number; doneInPeriod: number; inProgressInPeriod: number; attended: number; absent: number; lessons: number }
  plans: {
    grade: string
    semester: number | null
    courseName: string | null
    total: number
    done: number
    inProgress: number
    lastStudiedOn: string | null
    units: { unitId: string; title: string; total: number; done: number; inProgress: number; score: number | null; retest: boolean }[]
  }[]
  logs: { studiedOn: string; course: string; unit: string; section: string | null; content: string; workbook: string | null; status: StudyStatus; note: string | null }[]
  workbooks: { name: string; count: number }[]
}
export const getStudyReport = (studentId: string, subjectId: string, from: string, to: string) =>
  get<StudyReport>(`/academy/study/report?studentId=${studentId}&subjectId=${subjectId}&from=${from}&to=${to}`)

// ---------------------------------------------------------------- 출결 등록 앱: 하원 전 오늘 학습 (/academy/study/kiosk)
export interface KioskStudy {
  student: { id: string; studentNo: string; name: string; grade: string | null }
  plans: { grade: string; semester: number | null; label: string }[]
  grade: string | null
  semester: number | null
  units: { id: string; title: string; lessons: { id: string; section: string | null; content: string; kind: LessonKind }[] }[]
  progress: { lessonId: string; status: StudyStatus; workbookId: string | null; doneOn: string }[]
  today: StudyEntry[]
  workbooks: { id: string; name: string }[]
}
export const getKioskStudy = (studentNo: string, grade?: string | null, semester?: number | null) =>
  get<KioskStudy>(`/academy/study/kiosk?studentNo=${encodeURIComponent(studentNo)}${grade ? `&grade=${encodeURIComponent(grade)}${semester ? `&semester=${semester}` : ''}` : ''}`)
export const saveKioskStudy = (studentNo: string, entries: StudyEntry[]) => put<void>('/academy/study/kiosk', { studentNo, entries })
