/**
 * 학부모·학생 포털 — 받은 학습지 풀기·제출 (AI 학습지).
 * 백엔드: /api/v1/portal/children/{studentId}/worksheets/**
 */
import { get, getBlob, isReal, postForm, respond } from './client'
import { nextId } from './mock/db'
import { autoGrade, mock, mockAssignmentRow, type AnswerMode, type AssignmentStatus, type FileRef, type QuestionType } from './aiWorksheet'
import { mockKeySource } from './academyLlm'

const REAL = isReal('portal')

export interface PortalWorksheetRow {
  id: string
  title: string
  subjectName: string
  questionCount: number
  answerMode: AnswerMode
  status: AssignmentStatus
  sentAt: string
  dueOn: string | null
  submittedAt: string | null
  score: number | null
  maxScore: number
}

export interface PortalWorksheetQuestion {
  id: string
  no: number
  type: QuestionType
  stem: string
  choices: string[] | null
  points: number
  myAnswer: string | null
  isCorrect: boolean | null
  score: number | null
  correctAnswer: string | null
  explanation: string | null
}

export interface PortalWorksheet {
  id: string
  title: string
  subjectName: string
  answerMode: AnswerMode
  status: AssignmentStatus
  dueOn: string | null
  submittedAt: string | null
  score: number | null
  maxScore: number
  feedback: string | null
  files: FileRef[]
  questions: PortalWorksheetQuestion[]
}

function mockDetail(assignmentId: string): PortalWorksheet {
  const a = mock.assignments.find((x) => x.id === assignmentId)!
  const w = mock.worksheets.find((x) => x.id === a.worksheetId)!
  const done = a.status !== 'SENT'
  return {
    id: a.id,
    title: w.title,
    subjectName: w.subjectName,
    answerMode: a.answerMode,
    status: a.status,
    dueOn: a.dueOn,
    submittedAt: a.submittedAt,
    score: a.score,
    maxScore: w.questions.reduce((s, q) => s + q.points, 0),
    feedback: a.feedback,
    files: a.fileIds.map((id) => mock.files[id]!).map(({ id, fileName, contentType, size }) => ({ id, fileName, contentType, size })),
    questions: w.questions.map((q) => {
      const r = a.answers[q.id!]
      return {
        id: q.id!,
        no: q.no!,
        type: q.type,
        stem: q.stem,
        choices: q.choices,
        points: q.points,
        myAnswer: r?.answerText ?? null,
        isCorrect: done ? (r?.isCorrect ?? null) : null,
        score: done ? (r?.score ?? null) : null,
        correctAnswer: done ? q.answer : null,
        explanation: done ? q.explanation : null,
      }
    }),
  }
}

/** 학습지 메뉴를 보여 줄지: 학원 AI 키가 켜져 있을 때만 (꺼져 있으면 목록도 비어 있다) */
export function getPortalWorksheetFeature(studentId: string): Promise<{ enabled: boolean }> {
  if (REAL) return get(`/portal/children/${studentId}/worksheet-feature`)
  return respond({ enabled: !!mockKeySource() })
}

export function listPortalWorksheets(studentId: string): Promise<PortalWorksheetRow[]> {
  if (REAL) return get(`/portal/children/${studentId}/worksheets`)
  return respond(
    mock.assignments
      .filter((a) => a.studentId === studentId)
      .map((a) => {
        const r = mockAssignmentRow(a)
        const w = mock.worksheets.find((x) => x.id === a.worksheetId)!
        return { id: r.id, title: r.worksheetTitle, subjectName: w.subjectName, questionCount: w.questions.length, answerMode: r.answerMode, status: r.status, sentAt: r.sentAt, dueOn: r.dueOn, submittedAt: r.submittedAt, score: r.score, maxScore: r.maxScore }
      }),
  )
}

export function getPortalWorksheet(studentId: string, assignmentId: string): Promise<PortalWorksheet> {
  if (REAL) return get(`/portal/children/${studentId}/worksheets/${assignmentId}`)
  return mock.assignments.some((a) => a.id === assignmentId && a.studentId === studentId) ? respond(mockDetail(assignmentId)) : Promise.reject(new Error('학습지를 찾을 수 없습니다.'))
}

/** 답안 제출 (사진 0~5장). 객관식·단답형은 바로 채점된다 */
export function submitPortalWorksheet(studentId: string, assignmentId: string, answers: { questionId: string; answerText: string }[], files: File[]): Promise<PortalWorksheet> {
  if (REAL) return postForm(`/portal/children/${studentId}/worksheets/${assignmentId}/submit`, { answers: JSON.stringify(answers), files })
  const a = mock.assignments.find((x) => x.id === assignmentId)!
  if (a.status !== 'SENT') return Promise.reject(new Error('이미 제출했습니다.'))
  if (a.answerMode === 'IMAGE' && !files.length) return Promise.reject(new Error('풀이 사진을 1장 이상 첨부하세요.'))
  const w = mock.worksheets.find((x) => x.id === a.worksheetId)!
  let manual = a.answerMode === 'IMAGE'
  for (const q of w.questions) {
    const text = answers.find((x) => x.questionId === q.id)?.answerText ?? null
    const correct = a.answerMode === 'IMAGE' ? null : autoGrade(q.type, q.answer, text)
    if (correct === null) manual = true
    a.answers[q.id!] = { answerText: text, isCorrect: correct, score: correct === null ? null : correct ? q.points : 0 }
  }
  for (const f of files) {
    const id = nextId('wf')
    mock.files[id] = { id, fileName: f.name, contentType: f.type || 'image/jpeg', size: f.size, blob: f }
    a.fileIds.push(id)
  }
  a.submittedAt = new Date().toISOString()
  a.score = Object.values(a.answers).reduce((s, r) => s + (r.score ?? 0), 0)
  a.status = manual ? 'SUBMITTED' : 'GRADED'
  a.autoGraded = !manual
  if (!manual) a.gradedAt = a.submittedAt
  return respond(mockDetail(assignmentId), 400)
}

export function getPortalWorksheetFile(studentId: string, fileId: string): Promise<Blob> {
  if (REAL) return getBlob(`/portal/children/${studentId}/worksheet-files/${fileId}`)
  const f = mock.files[fileId]
  return f ? Promise.resolve(f.blob) : Promise.reject(new Error('파일을 찾을 수 없습니다.'))
}
