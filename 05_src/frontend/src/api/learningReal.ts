/**
 * 상담·학습·공지 — 실제 백엔드 API (com.sigma.consult, com.sigma.learning, com.sigma.notice).
 * 응답은 예시 데이터 함수(api/academy.ts, api/messaging.ts)와 같은 형태다. 설계: 03_design/04_screens/01_real-data-connection.md
 */
import { del, get, post, put } from './client'
import type { Lead, LeadStatus, Notice } from './types'

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

// ---------------------------------------------------------------- 상담·입학
export type LeadRow = Lead & { assignee: string }
export const listLeads = () => get<LeadRow[]>('/academy/leads')
export const createLead = (input: Omit<Lead, 'id' | 'createdAt' | 'status'>) =>
  post<string>('/academy/leads', { ...input, assigneeId: UUID.test(input.assigneeId ?? '') ? input.assigneeId : null })
export const moveLead = (id: string, status: LeadStatus) => put<void>(`/academy/leads/${id}/status`, { status })
/** 연락처 원문 (조회 기록이 감사 로그에 남는다) */
export const getLeadPhone = (id: string) => get<{ phone: string }>(`/academy/leads/${id}/pii`).then((r) => r.phone)
export const updateLead = (id: string, input: Omit<Lead, 'id' | 'createdAt' | 'status'>) =>
  put<void>(`/academy/leads/${id}`, { ...input, assigneeId: UUID.test(input.assigneeId ?? '') ? input.assigneeId : null })
export const listLeadNotes = (id: string) =>
  get<{ id: string; consultedAt: string; channel: 'VISIT' | 'PHONE' | 'MESSAGE' | 'ONLINE'; content: string; counselor: string }[]>(`/academy/leads/${id}/notes`)
export const addLeadNote = (id: string, channel: string, content: string) => post<void>(`/academy/leads/${id}/notes`, { channel, content })
export const deleteLead = (id: string) => del<void>(`/academy/leads/${id}`)
export const deleteConsultNote = (id: string) => del<void>(`/academy/consult-notes/${id}`)

// ---------------------------------------------------------------- 과제
export interface AssignmentRow {
  id: string
  /** 학생 선택 과제는 반 없이 낼 수 있다 */
  classGroupId: string | null
  title: string
  dueAt: string
  submitted: number
  total: number
  className: string
  teacher: string
  /** CLASS: 반 전체 / STUDENTS: 학생 선택 */
  target?: 'CLASS' | 'STUDENTS'
  /** 학생 선택 과제의 대상 학생 이름 */
  students?: string[]
  /** 연결한 진도표 대단원 */
  unitId?: string | null
  unitTitle?: string | null
}
export interface CreateAssignmentInput {
  classGroupId: string | null
  /** 비우면 반 전체 */
  studentIds?: string[]
  title: string
  dueAt: string
  /** 진도표 대단원 (선택) */
  unitId?: string | null
}
export type SubmissionStatus = 'NOT_SUBMITTED' | 'SUBMITTED' | 'COMPLETED' | 'INCOMPLETE'
export const listAssignments = () => get<AssignmentRow[]>('/academy/assignments')
export const createAssignment = (input: CreateAssignmentInput) => post<string>('/academy/assignments', input)
export const addAssignmentStudents = (id: string, studentIds: string[]) => post<void>(`/academy/assignments/${id}/students`, { studentIds })
export const removeAssignmentStudent = (id: string, studentId: string) => del<void>(`/academy/assignments/${id}/students/${studentId}`)
export const listSubmissions = (id: string) =>
  get<{ studentId: string; name: string; status: SubmissionStatus; submittedAt: string | null; feedback: string | null }[]>(`/academy/assignments/${id}/submissions`)
export const saveSubmissions = (id: string, changes: { studentId: string; status: SubmissionStatus; feedback?: string | null }[]) =>
  put<void>(`/academy/assignments/${id}/submissions`, changes)

// ---------------------------------------------------------------- 시험·성적
export interface ExamRow {
  id: string
  classGroupId: string
  name: string
  date: string
  maxScore: number
  className: string
  average: number
  max: number
  min: number
  taken: number
  rows: { studentId: string; name: string; score: number | null; rank: number | null }[]
  unitId?: string | null
  unitTitle?: string | null
}
export const listExams = () => get<ExamRow[]>('/academy/exams')
export const createExam = (input: { classGroupId: string; name: string; date: string; maxScore: number; unitId?: string | null }) => post<string>('/academy/exams', input)
export const saveExamScores = (id: string, scores: { studentId: string; score: number | null }[]) => put<void>(`/academy/exams/${id}/scores`, scores)

// ---------------------------------------------------------------- 제출·채점 통합 (과제 + AI 학습지)
export interface LearningSubmission {
  /** HOMEWORK: 일반 과제 (id = 과제 id) / WORKSHEET: AI 학습지 (id = 학습지 배정 id) */
  kind: 'HOMEWORK' | 'WORKSHEET'
  id: string
  studentId: string
  studentName: string
  grade: string | null
  title: string
  className: string | null
  /** SENT 미제출 / SUBMITTED 확인·채점 대기 / GRADED 확인·채점 끝 */
  status: 'SENT' | 'SUBMITTED' | 'GRADED'
  rawStatus: string
  dueOn: string | null
  submittedAt: string | null
  score: number | null
  maxScore: number | null
  feedback: string | null
}
export const listLearningSubmissions = () => get<LearningSubmission[]>('/academy/learning-submissions')

// ---------------------------------------------------------------- 공지
export type NoticeRow = Notice & { author: string; classNames: string[] }
export const listNotices = () => get<NoticeRow[]>('/academy/notices')
export const saveNotice = (input: Pick<Notice, 'title' | 'content' | 'target' | 'classGroupIds' | 'pinned'> & { id?: string }) => {
  const body = { title: input.title, content: input.content, target: input.target, classGroupIds: input.target === 'CLASS' ? input.classGroupIds : [], pinned: input.pinned }
  return input.id ? put<void>(`/academy/notices/${input.id}`, body) : post<string>('/academy/notices', body).then(() => undefined)
}
export const deleteNotice = (id: string) => del<void>(`/academy/notices/${id}`)
