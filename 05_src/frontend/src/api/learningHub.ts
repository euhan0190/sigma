/**
 * 학습 관리 흐름을 잇는 API: 제출·채점 통합 목록(과제 + AI 학습지), 학습 리포트 보호자 발송
 * (com.sigma.learning.LearningController /academy/learning-submissions, 문자 발송 /academy/message-sends)
 */
import { isReal, respond } from './client'
import { listAssignments as listWorksheetAssignments, listCurriculum } from './aiWorksheet'
import * as learningReal from './learningReal'
import * as messagingReal from './messagingReal'
import { db, nextId } from './mock/db'
import { planLabel, type StudyReport } from './progress'
import { dayjs } from '@/utils/format'

export type LearningSubmission = learningReal.LearningSubmission

export const SUBMISSION_KIND: Record<LearningSubmission['kind'], string> = { HOMEWORK: '과제', WORKSHEET: 'AI 학습지' }
/** 과제는 '확인', 학습지는 '채점'이라 부른다 */
export const SUBMISSION_STATUS: Record<LearningSubmission['status'], { label: string; tone: 'neutral' | 'info' | 'good' }> = {
  SENT: { label: '미제출', tone: 'neutral' },
  SUBMITTED: { label: '확인 대기', tone: 'info' },
  GRADED: { label: '확인 완료', tone: 'good' },
}

export async function listLearningSubmissions(): Promise<LearningSubmission[]> {
  if (isReal('learning')) return learningReal.listLearningSubmissions()
  // 예시 데이터에는 학생별 과제 제출 기록이 없어 학습지만 보여 준다
  const rows = await listWorksheetAssignments()
  return rows.map((r) => ({
    kind: 'WORKSHEET',
    id: r.id,
    studentId: r.studentId,
    studentName: r.studentName,
    grade: r.grade,
    title: r.worksheetTitle,
    className: null,
    status: r.status,
    rawStatus: r.status,
    dueOn: r.dueOn,
    submittedAt: r.submittedAt,
    score: r.score,
    maxScore: r.maxScore,
    feedback: null,
  }))
}

/** 학습 리포트를 보호자 문자로 보낼 내용 (90byte를 넘으면 LMS로 나간다). #{학원명}은 발송할 때 채운다 */
export function studyReportMessage(r: StudyReport): string {
  const lines = [`[#{학원명}] ${r.student.name} 학생 학습 리포트 (${dayjs(r.from).format('M/D')}~${dayjs(r.to).format('M/D')})`]
  lines.push(`· 학습한 날 ${r.summary.studyDays}일 · 출석 ${r.summary.attended}/${r.summary.lessons}회`)
  for (const p of r.plans.filter((x) => x.done + x.inProgress > 0).slice(0, 3)) {
    lines.push(`· ${planLabel(p)} 진도 ${p.total ? Math.round((p.done / p.total) * 100) : 0}% (${p.done}/${p.total})`)
  }
  const scored = r.plans.flatMap((p) => p.units.filter((u) => u.score != null || u.retest))
  if (scored.length) lines.push(`· 단원평가 ${scored.slice(0, 4).map((u) => `${u.title} ${u.score != null ? `${u.score}점` : '재시'}`).join(', ')}`)
  const recent = r.logs.slice(-3).map((l) => l.content)
  if (recent.length) lines.push(`· 최근 학습: ${recent.join(', ')}`)
  return lines.join('\n')
}

/** 학습 리포트를 그 학생 보호자에게 문자로 보낸다 */
export async function sendStudyReport(studentId: string, studentName: string, content: string): Promise<void> {
  if (isReal('messaging')) {
    await messagingReal.send({ channel: 'SMS', title: `${studentName} 학습 리포트`, content, variables: {}, recipients: { scope: 'STUDENTS', studentIds: [studentId] } })
    return
  }
  db.messageSends.unshift({
    id: nextId('msg'),
    channel: 'LMS',
    title: `${studentName} 학습 리포트`,
    content: content.replaceAll('#{학원명}', '학원'),
    isAd: false,
    targetLabel: `${studentName} 보호자`,
    total: 1,
    success: 1,
    fail: 0,
    points: 3,
    status: 'DONE',
    createdAt: new Date().toISOString(),
    scheduledAt: null,
    requestedBy: 'm-owner',
  })
  db.messagePoints -= 3
  return respond(undefined, 300)
}

/** 과제·시험에 연결할 진도표 대단원 선택지 (진도표별로 묶음) */
export async function curriculumUnitOptions(): Promise<{ type: 'group'; key: string; label: string; children: { label: string; value: string }[] }[]> {
  const units = await listCurriculum().catch(() => [])
  const groups = new Map<string, { type: 'group'; key: string; label: string; children: { label: string; value: string }[] }>()
  for (const u of units) {
    const label = `${u.subjectName} · ${planLabel({ grade: u.grade, semester: u.semester ?? null, courseName: u.courseName ?? null })}`
    if (!groups.has(label)) groups.set(label, { type: 'group', key: label, label, children: [] })
    groups.get(label)!.children.push({ label: u.title, value: u.id })
  }
  return [...groups.values()]
}
